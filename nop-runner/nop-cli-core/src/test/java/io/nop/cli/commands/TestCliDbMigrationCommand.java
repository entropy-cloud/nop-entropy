/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.IResourceLock;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.concurrent.lock.IResourceLockState;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationLockConfig;
import io.nop.db.migration.core.MigrationQuerySpaceOrder;
import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COMPENSATION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 5 of the WI9 entry plan: the {@code db-migration} command shell.
 *
 * <p>Every test assembles the commands through a custom picocli {@link CommandLine.IFactory}
 * ({@code new CommandLine(new MainCommand(), factory)}); no test reads the global
 * {@code BeanContainer}. The delegation, exit-code and lock-provider tests use recording
 * doubles; the end-to-end test runs a real migration on H2 through the real engine and the
 * shared context factory.</p>
 */
class TestCliDbMigrationCommand {

    private static final String E2E_LOCATION = "/nop/cli/db-migration/e2e";
    private static final String E2E_VERSION = "1.0.0";
    private static final String E2E_TABLE = "cli_e2e_t";

    private HikariDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private ITransactionTemplate transactionTemplate;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        dataSource.setMaximumPoolSize(4);
        JdbcFactory factory = new JdbcFactory();
        transactionTemplate = factory.newTransactionTemplate(dataSource);
        jdbcTemplate = factory.newJdbcTemplate(transactionTemplate);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (dataSource != null) {
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            } catch (SQLException ignored) {
                // an empty database has nothing to drop
            }
            dataSource.close();
        }
    }

    // ------------------------------------------------------------------
    // registration and usage
    // ------------------------------------------------------------------

    @Test
    void testDbMigrationIsRegisteredWithExactlyTheFourImplementedSubcommands() {
        CliHarness harness = harness(new RecordingMigrationEngine(), recordingFactory());

        CommandLine dbMigration = harness.commandLine.getSubcommands().get("db-migration");
        assertNotNull(dbMigration, "db-migration must be a nop-cli subcommand");
        assertEquals(Set.of("migrate", "rollback", "repair", "upgrade-ledger"),
                dbMigration.getSubcommands().keySet(),
                "only the implemented commands are registered; plan/validate/info/baseline/fake/generate belong to later work items");
    }

    @Test
    void testUnregisteredSubcommandIsAUsageErrorWithZeroDatabaseEffect() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        int exitCode = harness.commandLine.execute("db-migration", "plan");

        assertEquals(2, exitCode, "an unimplemented command is a usage error, never a successful no-op");
        assertTrue(engine.calls.isEmpty(), "nothing reached the engine");
    }

    @Test
    void testMissingRequiredOptionIsAUsageError() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "rollback"),
                "rollback requires --version");
        assertTrue(engine.calls.isEmpty());
    }

    @Test
    void testRepairRequiresExactlyOneAction() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "repair", "--version", "1.0"),
                "no action is a usage error, never a default action");
        assertEquals(2, harness.commandLine.execute("db-migration", "repair", "--version", "1.0",
                        "--resume", "--compensate"),
                "two actions are a usage error");
        assertTrue(engine.calls.isEmpty());
    }

    @Test
    void testMissingSubcommandOfTheParentIsAUsageError() {
        CliHarness harness = harness(new RecordingMigrationEngine(), recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration"));
    }

    // ------------------------------------------------------------------
    // delegation: every subcommand calls exactly one facade method
    // ------------------------------------------------------------------

    @Test
    void testMigrateDelegatesToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        RecordingContextFactory contextFactory = recordingFactory();
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate"));

        assertEquals(List.of("migrate"), engine.calls);
        assertEquals(List.of("default"), contextFactory.created);
    }

    @Test
    void testRollbackDelegatesToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--version", "2.0"));

        assertEquals(List.of("rollback:2.0"), engine.calls);
    }

    @Test
    void testRepairDelegatesToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "repair", "--version", "1.0",
                "--resume", "--confirm", "--allow-destructive"));

        assertEquals(List.of("repair:[RESUME]:1.0"), engine.calls);
    }

    @Test
    void testUpgradeLedgerDelegatesToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "upgrade-ledger",
                "--dry-run", "--cleanup"));

        assertEquals(List.of("upgradeLedger:true:true"), engine.calls);
    }

    // ------------------------------------------------------------------
    // deterministic exit codes (M7)
    // ------------------------------------------------------------------

    @Test
    void testDirtyMigrationNeedsRepair() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        engine.migrateFailure = new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY);
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(3, harness.commandLine.execute("db-migration", "migrate"));
        assertTrue(harness.err().contains(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode()));
    }

    @Test
    void testCompensationFailureNeedsRepair() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        engine.repairFailure = new NopException(ERR_DB_MIGRATION_COMPENSATION_FAILED);
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(3, harness.commandLine.execute("db-migration", "repair",
                "--version", "1.0", "--compensate"));
    }

    @Test
    void testLockTimeoutIsAGenericFailure() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        engine.migrateFailure = new NopException(ERR_DB_MIGRATION_LOCK_TIMEOUT);
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate"));
    }

    @Test
    void testLedgerUpgradeIncompleteIsAGenericFailure() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        engine.upgradeFailure = new NopException(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE);
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "upgrade-ledger"));
    }

    @Test
    void testFailedMigrationResultIsAGenericFailure() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        MigrationResult failed = new MigrationResult();
        failed.setErrorMessage("boom");
        engine.migrateResult = failed;
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate"));
    }

    @Test
    void testDisabledMigrationPathFailsWithTheRequiredKey() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        RecordingContextFactory contextFactory = recordingFactory();
        contextFactory.getEntryConfig().setEnabled(false);
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate"),
                "the command never enables the migration path implicitly");
        assertTrue(harness.err().contains(MigrationEntryConfig.CONFIG_ENABLED), harness.err());
        assertTrue(engine.calls.isEmpty(), "nothing reached the engine");
    }

    // ------------------------------------------------------------------
    // --lock-provider: global configuration before the engine is resolved (D14)
    // ------------------------------------------------------------------

    @Test
    void testLockProviderOptionIsAppliedBeforeTheEngineIsResolved() {
        MigrationEntryConfig entryConfig = h2EntryConfig();
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        RecordingResourceLockManager lockManager = new RecordingResourceLockManager(new LocalResourceLockManager());
        List<String> events = new ArrayList<>();
        Map<String, Object> globalConfig = new HashMap<>();
        AtomicReference<MigrationEngine> engineRef = new AtomicReference<>();

        CliHarness harness = harness(null, contextFactory);
        harness.migrate.setConfigAssigner((key, value) -> {
            events.add("config:" + key + "=" + value);
            globalConfig.put(key, value);
            MigrationEngine engine = engineRef.get();
            if (engine != null && MigrationLockConfig.CONFIG_LOCK_PROVIDER.equals(key)) {
                // NopIoC's singleton @InjectValue reference observes the assignment
                engine.setLockProvider(String.valueOf(value));
            }
        });
        harness.migrate.setMigrationEngineSupplier(() -> {
            events.add("engine.get");
            MigrationEngine engine = engineRef.get();
            if (engine == null) {
                engine = new MigrationEngine();
                engine.setResourceLockManager(lockManager);
                engine.setLockProvider(String.valueOf(globalConfig.getOrDefault(
                        MigrationLockConfig.CONFIG_LOCK_PROVIDER, "auto")));
                engineRef.set(engine);
            }
            return engine;
        });

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--lock-provider", "resource-lock", "--installed-by", "cli-test"));
        assertEquals(List.of("config:" + MigrationLockConfig.CONFIG_LOCK_PROVIDER + "=resource-lock",
                "engine.get"), events, "the option is written before the engine is first resolved");
        assertEquals(List.of("db-migration/default"), lockManager.resourceIds,
                "the engine resolved the requested carrier");
        assertTrue(tableExists(E2E_TABLE));

        harness.resetErr();
        assertEquals(1, harness.commandLine.execute("db-migration", "migrate",
                        "--lock-provider", "guard-table"),
                "a frozen carrier rejects a different request");
        assertTrue(harness.err().contains(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode()), harness.err());

        harness.resetErr();
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--lock-provider", "resource-lock"), "the matching request is accepted");
    }

    // ------------------------------------------------------------------
    // end to end: new CommandLine(new MainCommand(), factory) on H2
    // ------------------------------------------------------------------

    @Test
    void testMigrateEndToEndOnH2ThroughTheMainCommand() {
        MigrationEntryConfig entryConfig = h2EntryConfig();
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertTrue(tableExists(E2E_TABLE), "the migration really executed on H2");

        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        assertNotNull(store.loadHistory(E2E_VERSION), "the ledger recorded the migration");
        assertEquals("SUCCEEDED", store.loadHistory(E2E_VERSION).getState());
    }

    // ------------------------------------------------------------------
    // command layer boundaries (no container, no second execution path)
    // ------------------------------------------------------------------

    @Test
    void testCommandLayerReadsNoGlobalContainerAndNoExecutionPath() throws Exception {
        Path dir = Path.of("src/main/java/io/nop/cli/commands");
        List<String> sources = List.of(
                "DbMigrationOptions.java", "DbMigrationExitCodes.java",
                "AbstractDbMigrationCommand.java", "CliDbMigrationCommand.java",
                "CliDbMigrationMigrateCommand.java", "CliDbMigrationRollbackCommand.java",
                "CliDbMigrationRepairCommand.java", "CliDbMigrationUpgradeLedgerCommand.java");
        for (String source : sources) {
            String text = Files.readString(dir.resolve(source), StandardCharsets.UTF_8);
            for (String forbidden : List.of("BeanContainer", "MigrationLedgerStore",
                    "MigrationStatementExecutor", "executeUpdate(", "getConnection(")) {
                assertFalse(text.contains(forbidden),
                        source + " must not use " + forbidden + " (the command goes through the facade)");
            }
        }

        // The assembly factory may know the container (it is a constructor parameter),
        // but it never reads the global singleton and never executes SQL.
        String factory = Files.readString(dir.resolve("NopDbMigrationCommandFactory.java"),
                StandardCharsets.UTF_8);
        for (String forbidden : List.of("BeanContainer.instance", "BeanContainer.getBean",
                "executeUpdate(", "getConnection(")) {
            assertFalse(factory.contains(forbidden), "the factory must not use " + forbidden);
        }
    }

    // ------------------------------------------------------------------
    // harness
    // ------------------------------------------------------------------

    private MigrationEntryConfig h2EntryConfig() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of(E2E_LOCATION));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        return entryConfig;
    }

    private boolean tableExists(String tableName) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            java.sql.ResultSet resultSet = statement.executeQuery(
                    "SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = '"
                            + tableName.toUpperCase() + "'");
            boolean exists = resultSet.next();
            resultSet.close();
            return exists;
        } catch (SQLException e) {
            return false;
        }
    }

    private RecordingContextFactory recordingFactory() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        return new RecordingContextFactory(entryConfig);
    }

    private CliHarness harness(IMigrationEngine engine, MigrationContextFactory contextFactory) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationMigrateCommand migrate = configure(new CliDbMigrationMigrateCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationRollbackCommand rollback = configure(new CliDbMigrationRollbackCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationRepairCommand repair = configure(new CliDbMigrationRepairCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationUpgradeLedgerCommand upgrade = configure(new CliDbMigrationUpgradeLedgerCommand(),
                engine, contextFactory, jdbcTemplate, out, err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);
        factory.instances.put(CliDbMigrationRollbackCommand.class, rollback);
        factory.instances.put(CliDbMigrationRepairCommand.class, repair);
        factory.instances.put(CliDbMigrationUpgradeLedgerCommand.class, upgrade);

        return new CliHarness(new CommandLine(new MainCommand(), factory),
                migrate, rollback, repair, upgrade, contextFactory, outBytes, errBytes);
    }

    private static <T extends AbstractDbMigrationCommand> T configure(T command, IMigrationEngine engine,
                                                                      MigrationContextFactory contextFactory,
                                                                      IJdbcTemplate jdbcTemplate,
                                                                      PrintStream out, PrintStream err) {
        command.setMigrationEngine(engine);
        command.setContextFactory(contextFactory);
        command.setJdbcTemplate(jdbcTemplate);
        command.setOut(out);
        command.setErr(err);
        return command;
    }

    static final class CliHarness {
        final CommandLine commandLine;
        final CliDbMigrationMigrateCommand migrate;
        final CliDbMigrationRollbackCommand rollback;
        final CliDbMigrationRepairCommand repair;
        final CliDbMigrationUpgradeLedgerCommand upgrade;
        final MigrationContextFactory contextFactory;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        CliHarness(CommandLine commandLine, CliDbMigrationMigrateCommand migrate,
                   CliDbMigrationRollbackCommand rollback, CliDbMigrationRepairCommand repair,
                   CliDbMigrationUpgradeLedgerCommand upgrade, MigrationContextFactory contextFactory,
                   ByteArrayOutputStream outBytes, ByteArrayOutputStream errBytes) {
            this.commandLine = commandLine;
            this.migrate = migrate;
            this.rollback = rollback;
            this.repair = repair;
            this.upgrade = upgrade;
            this.contextFactory = contextFactory;
            this.outBytes = outBytes;
            this.errBytes = errBytes;
        }

        String out() {
            return outBytes.toString(StandardCharsets.UTF_8);
        }

        String err() {
            return errBytes.toString(StandardCharsets.UTF_8);
        }

        void resetErr() {
            errBytes.reset();
        }
    }

    static final class MapFactory implements CommandLine.IFactory {
        final Map<Class<?>, Object> instances = new LinkedHashMap<>();

        @Override
        public <K> K create(Class<K> cls) throws Exception {
            Object instance = instances.get(cls);
            if (instance != null) {
                return cls.cast(instance);
            }
            return CommandLine.defaultFactory().create(cls);
        }
    }

    /** Records the querySpaces the command asked for without touching a database. */
    static final class RecordingContextFactory extends MigrationContextFactory {
        final List<String> created = new ArrayList<>();

        RecordingContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            String normalized = MigrationQuerySpaceOrder.normalize(querySpace);
            created.add(normalized);
            MigrationContext context = new MigrationContext();
            context.setQuerySpace(normalized);
            context.setJdbcTemplate(jdbcTemplate);
            return context;
        }
    }

    /** Test double of the facade: records the command and can fail with a given error. */
    static final class RecordingMigrationEngine implements IMigrationEngine {
        final List<String> calls = new ArrayList<>();
        MigrationResult migrateResult = new MigrationResult();
        MigrationResult rollbackResult = new MigrationResult();
        RuntimeException migrateFailure;
        RuntimeException rollbackFailure;
        RuntimeException repairFailure;
        RuntimeException upgradeFailure;

        @Override
        public MigrationResult migrate(MigrationContext context) {
            calls.add("migrate");
            if (migrateFailure != null) {
                throw migrateFailure;
            }
            return migrateResult;
        }

        @Override
        public MigrationResult rollback(String version, MigrationContext context) {
            calls.add("rollback:" + version);
            if (rollbackFailure != null) {
                throw rollbackFailure;
            }
            return rollbackResult;
        }

        @Override
        public MigrationRepairResult repair(MigrationRepairRequest request, MigrationContext context) {
            calls.add("repair:" + request.getActionTokens() + ":" + request.getVersion());
            if (repairFailure != null) {
                throw repairFailure;
            }
            return new MigrationRepairResult();
        }

        @Override
        public LedgerUpgradeResult upgradeLedger(LedgerUpgradeOptions options, MigrationContext context) {
            calls.add("upgradeLedger:" + options.isDryRun() + ":" + options.isCleanup());
            if (upgradeFailure != null) {
                throw upgradeFailure;
            }
            return new LedgerUpgradeResult();
        }
    }

    /** Delegating lock manager that records every requested resource id. */
    static final class RecordingResourceLockManager implements IResourceLockManager {
        private final IResourceLockManager delegate;
        final List<String> resourceIds = Collections.synchronizedList(new ArrayList<>());

        RecordingResourceLockManager(IResourceLockManager delegate) {
            this.delegate = delegate;
        }

        @Override
        public long getDefaultWaitTime() {
            return delegate.getDefaultWaitTime();
        }

        @Override
        public long getDefaultLeaseTime() {
            return delegate.getDefaultLeaseTime();
        }

        @Override
        public IResourceLock getLock(@Nonnull String resourceId, String holderId) {
            resourceIds.add(resourceId);
            return delegate.getLock(resourceId, holderId);
        }

        @Override
        public IResourceLockState getLockState(@Nonnull String resourceId) {
            return delegate.getLockState(resourceId);
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return delegate.forceUnlock(resourceId);
        }
    }
}
