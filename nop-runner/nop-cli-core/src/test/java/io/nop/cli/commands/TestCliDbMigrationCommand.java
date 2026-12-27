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
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationInfoResult;
import io.nop.db.migration.core.MigrationLockConfig;
import io.nop.db.migration.core.MigrationQuerySpaceOrder;
import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.MigrationOutOfOrderPolicy;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.MigrationValidationResult;
import io.nop.db.migration.core.RollbackPlan;
import io.nop.db.migration.core.RollbackSelection;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.entity.NopDbMigrationHistory;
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
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void testDbMigrationIsRegisteredWithExactlyTheImplementedSubcommands() {
        CliHarness harness = harness(new RecordingMigrationEngine(), recordingFactory());

        CommandLine dbMigration = harness.commandLine.getSubcommands().get("db-migration");
        assertNotNull(dbMigration, "db-migration must be a nop-cli subcommand");
        assertEquals(Set.of("migrate", "plan", "validate", "info", "baseline", "rollback",
                        "repair", "upgrade-ledger", "generate"),
                dbMigration.getSubcommands().keySet(),
                "all implemented commands are registered (generate since plan 2681 Phase 3)");
    }

    @Test
    void testUnregisteredSubcommandIsAUsageErrorWithZeroDatabaseEffect() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        // generate is registered since plan 2681 Phase 3; without its required
        // --from-orm/--to-orm it is still a usage error, never a successful no-op
        int exitCode = harness.commandLine.execute("db-migration", "generate");

        assertEquals(2, exitCode, "a usage error, never a successful no-op");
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

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate", "--allow-existing"));

        assertEquals(List.of("migrate"), engine.calls);
        assertEquals(List.of("default"), contextFactory.created);
        assertTrue(engine.lastMigrateContext.isAllowExisting(),
                "--allow-existing is a context option, not a second configuration");
    }

    @Test
    void testMigrateFakeRequiresAnExplicitVersion() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "migrate", "--fake"),
                "fake never uses an implicit target");
        assertEquals(2, harness.commandLine.execute("db-migration", "migrate", "--version", "1.0"),
                "--version is only valid with --fake");
        assertEquals(2, harness.commandLine.execute("db-migration", "migrate",
                        "--fake", "--version", "1.0", "--dry-run"),
                "fake and dry-run are mutually exclusive (plan D11/m6)");
        assertTrue(engine.calls.isEmpty());
    }

    @Test
    void testMigrateDryRunDelegatesToTheLockPreciseEntry() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        RecordingContextFactory contextFactory = recordingFactory();
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate", "--dry-run", "--sql"));

        assertEquals(List.of("migrateDryRun"), engine.calls);
        assertTrue(engine.lastMigrateContext.isDryRun());
        assertTrue(engine.lastMigrateContext.isSqlPreview(), "--sql switches the render on");
    }

    @Test
    void testMigrateSqlWithoutDryRunIsAUsageError() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "migrate", "--sql"),
                "--sql is only valid together with --dry-run (plan D11)");
        assertTrue(engine.calls.isEmpty());
    }

    @Test
    void testMigrateFakeDelegatesToTheContextOption() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        RecordingContextFactory contextFactory = recordingFactory();
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--fake", "--version", "2.0"));

        assertEquals(List.of("migrate"), engine.calls);
        assertTrue(engine.lastMigrateContext.isFake());
        assertEquals("2.0", engine.lastMigrateContext.getFakeVersion());
    }

    @Test
    void testRollbackFakeDelegatesToTheVersionEntry() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "rollback",
                "--fake", "--version", "2.0", "--confirm"));

        assertEquals(List.of("rollback:2.0"), engine.calls,
                "the fake variant goes through the version-addressed entry, not the selector");
        assertTrue(engine.lastRollbackContext.isFake());
        assertTrue(engine.lastRollbackContext.isFakeConfirmed());
    }

    @Test
    void testRollbackFakeRejectsOtherOptions() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "rollback",
                "--fake", "--last"));
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback",
                "--fake", "--version", "2.0", "--dry-run"));
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback",
                "--fake", "--version", "2.0", "--allow-destructive-rollback"));
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback",
                "--confirm", "--last"), "--confirm is only meaningful with --fake");
        assertTrue(engine.calls.isEmpty(), "a usage error never reaches the engine");
    }

    @Test
    void testFakeExitCodesFollowTheDeterministicTable() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());
        engine.migrateFailure = new NopException(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE);

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate",
                "--fake", "--version", "2.0"));

        engine.rollbackFailure = new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY);
        assertEquals(3, harness.commandLine.execute("db-migration", "rollback",
                "--fake", "--version", "2.0", "--confirm"),
                "a residue of the fake variant keeps the repair-required exit code");
    }

    @Test
    void testBaselineDelegatesToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "baseline",
                "--version", "2.0", "--confirm"));

        assertEquals(List.of("baseline:2.0:true"), engine.calls);
    }

    @Test
    void testBaselineRequiresTheVersionOption() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "baseline"),
                "--version is required: there is no implicit baseline");
        assertTrue(engine.calls.isEmpty());
    }

    @Test
    void testRollbackDelegatesToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--version", "2.0"));

        assertEquals(List.of("rollback:2.0"), engine.calls);
    }

    @Test
    void testRollbackSelectorsDelegateToTheFacade() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--to", "1.0"));
        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--count", "2"));
        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--last"));

        assertEquals(List.of("rollback-to:1.0", "rollback-count:2", "rollback-last"), engine.calls,
                "every selector is passed to the engine as a selection, never re-implemented in the CLI");
    }

    @Test
    void testRollbackParameterShapeIsAUsageError() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "rollback"),
                "no selector is a usage error");
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback",
                        "--to", "1.0", "--last"),
                "two selectors are a usage error");
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback",
                        "--version", "1.0", "--count", "1"),
                "--version is mutually exclusive with the other selectors");
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback", "--count", "0"),
                "a count below 1 is a usage error");
        assertEquals(2, harness.commandLine.execute("db-migration", "rollback", "--count", "not-a-number"),
                "a non-numeric count is a picocli conversion error");
        assertTrue(engine.calls.isEmpty(), "a usage error never reaches the engine");
    }

    @Test
    void testRollbackDryRunUsesTheReadOnlyPreview() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--last", "--dry-run"));

        assertEquals(List.of("plan-last"), engine.calls,
                "the dry-run goes through the read-only preview, not the writing command");
        assertTrue(harness.out().contains("dry-run=true"), harness.out());
    }

    @Test
    void testRollbackDryRunWithBlockingFindingsFails() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        engine.dryRunPlan = new RollbackPlan(List.of(), List.of("version 1.0 is DIRTY"));
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "rollback", "--last", "--dry-run"));
        assertTrue(engine.calls.contains("plan-last"));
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
    void testBaselineResidueNeedsRepair() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        engine.baselineFailure = new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY);
        CliHarness harness = harness(engine, recordingFactory());

        assertEquals(3, harness.commandLine.execute("db-migration", "baseline",
                        "--version", "1.0"),
                "any residue (RUNNING / ROLLING_BACK / DIRTY) is the exit-code-3 outcome");
        assertTrue(harness.err().contains(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode()));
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

        // the rollback goes through the same CLI -> engine -> ledger chain: --last selects the
        // applied version and the generated LOSSY inverse needs the explicit permission
        assertEquals(0, harness.commandLine.execute("db-migration", "rollback",
                "--last", "--allow-destructive-rollback"), harness.err());
        assertFalse(tableExists(E2E_TABLE), "the inverse really executed on H2");
        assertEquals("ROLLED_BACK", store.loadHistory(E2E_VERSION).getState(),
                "the rollback run was recorded in the ledger");
    }

    @Test
    void testMigratePrecheckBlocksPendingOutOfOrderThroughTheMainCommand() {
        MigrationEntryConfig entryConfig = h2EntryConfig("/nop/cli/db-migration/precheck");
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());
        CliHarness harness = harness(engine, contextFactory);

        // an applied high version makes the pending low version out of order; the row is
        // seeded through the ledger store because the scenario starts from an existing ledger
        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(null);
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion("2.0.0");
        row.setState(LedgerStates.SUCCEEDED);
        row.setAttempt(1);
        row.setAttemptKind("APPLY");
        row.setApplyAttempt(1);
        row.setDescription("applied high version");
        row.setType("VERSIONED");
        row.setChecksum("drifted");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("cli-test");
        row.setInstalledOn(java.time.LocalDateTime.now());
        row.setCreateTime(java.time.LocalDateTime.now());
        row.setUpdateTime(java.time.LocalDateTime.now());
        store.insertHistoryIfAbsent(row);

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertFalse(tableExists("cli_precheck_low_t"), "a blocking precheck executes nothing");
        assertNull(store.loadHistory("1.0.0"), "a blocking precheck writes no seed row");
        assertTrue(harness.err().contains("nop.err.db-migration.validation-failed"), harness.err());
        assertTrue(harness.err().contains("OUT_OF_ORDER"), harness.err());
    }

    // ------------------------------------------------------------------
    // --out-of-order: declared only on validate / migrate, three policies
    // ------------------------------------------------------------------

    @Test
    void testOutOfOrderOptionIsDeclaredOnlyOnValidateAndMigrate() {
        CliHarness harness = harness(new RecordingMigrationEngine(), recordingFactory());
        CommandLine dbMigration = harness.commandLine.getSubcommands().get("db-migration");

        for (String name : List.of("validate", "migrate")) {
            assertTrue(optionNames(dbMigration.getSubcommands().get(name)).contains("--out-of-order"),
                    name + " declares --out-of-order");
        }
        for (String name : List.of("info", "baseline", "rollback", "repair", "upgrade-ledger")) {
            assertFalse(optionNames(dbMigration.getSubcommands().get(name)).contains("--out-of-order"),
                    name + " must not declare --out-of-order: it is not a global mixin option");
        }
    }

    @Test
    void testOutOfOrderOptionOverridesTheEntryConfiguration() {
        RecordingMigrationEngine engine = new RecordingMigrationEngine();
        RecordingContextFactory contextFactory = recordingFactory();
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(MigrationOutOfOrderPolicy.FAIL,
                contextFactory.getEntryConfig().getOutOfOrderPolicy(), "fail is the default");

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--out-of-order", "execute"));
        assertEquals(MigrationOutOfOrderPolicy.EXECUTE,
                contextFactory.getEntryConfig().getOutOfOrderPolicy(),
                "the CLI option overrides the configured value");

        assertEquals(0, harness.commandLine.execute("db-migration", "validate",
                "--out-of-order", "ignore"));
        assertEquals(MigrationOutOfOrderPolicy.IGNORE,
                contextFactory.getEntryConfig().getOutOfOrderPolicy());
        assertEquals(List.of("migrate", "validate"), engine.calls);
    }

    @Test
    void testUnknownOutOfOrderValueIsATypedFailure() {
        MigrationEntryConfig entryConfig = h2EntryConfig();
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());
        CliHarness harness = harness(engine, contextFactory);

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate",
                "--out-of-order", "sometimes"), "an unknown value never falls back to the default");
        assertTrue(harness.err().contains(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode()),
                harness.err());
    }

    @Test
    void testMigrateOutOfOrderFailThroughTheMainCommand() {
        CliHarness harness = outOfOrderHarness();

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate",
                "--out-of-order", "fail", "--installed-by", "cli-test"), harness.err());
        assertFalse(tableExists("cli_precheck_low_t"), "fail executes nothing");
        assertNull(new MigrationLedgerStore(jdbcTemplate, "default").loadHistory("1.0.0"),
                "fail writes no seed row");
        assertTrue(harness.err().contains("OUT_OF_ORDER"), harness.err());
    }

    @Test
    void testMigrateOutOfOrderIgnoreThroughTheMainCommand() {
        CliHarness harness = outOfOrderHarness();

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--out-of-order", "ignore", "--installed-by", "cli-test"), harness.err());
        assertFalse(tableExists("cli_precheck_low_t"), "ignore skips the migration");
        assertNull(new MigrationLedgerStore(jdbcTemplate, "default").loadHistory("1.0.0"),
                "ignore writes no ledger row");
        assertTrue(harness.out().contains("policy=ignore"), harness.out());
        assertTrue(harness.out().contains("skipped=[1.0.0]"), harness.out());
    }

    @Test
    void testMigrateOutOfOrderExecuteThroughTheMainCommand() {
        CliHarness harness = outOfOrderHarness();

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--out-of-order", "execute", "--installed-by", "cli-test"), harness.err());
        assertTrue(tableExists("cli_precheck_low_t"), "execute runs the out-of-order migration");
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        assertEquals("SUCCEEDED", store.loadHistory("1.0.0").getState());
        assertTrue(store.loadHistory("1.0.0").getInstalledOn()
                        .isAfter(store.loadHistory("2.0.0").getInstalledOn()),
                "the ledger timestamp records the real execution order");
        assertTrue(harness.out().contains("executed=[1.0.0]"), harness.out());
    }

    @Test
    void testBaselineTakesOverAnExistingSchemaThroughTheMainCommand() {
        MigrationEntryConfig entryConfig = h2EntryConfig();
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());
        CliHarness harness = harness(engine, contextFactory);

        // the table already exists but the ledger does not: migrate must reject the takeover
        jdbcTemplate.executeUpdate(io.nop.core.lang.sql.SQL.begin()
                .append("CREATE TABLE cli_e2e_t (id INTEGER PRIMARY KEY, name VARCHAR(100))").end());

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertTrue(harness.err().contains(
                "nop.err.db-migration.existing-schema-without-ledger"), harness.err());

        harness.resetErr();
        assertEquals(0, harness.commandLine.execute("db-migration", "baseline",
                "--version", "1.0.0", "--installed-by", "cli-test"), harness.err());
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        NopDbMigrationHistory baseline = store.loadHistory("1.0.0");
        assertNotNull(baseline);
        assertEquals("MARKED_RAN", baseline.getState());
        assertEquals(Boolean.TRUE, baseline.getBaseline());

        // the taken-over migration is never executed again: a createTable would collide
        harness.resetErr();
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertEquals("MARKED_RAN", store.loadHistory("1.0.0").getState(),
                "the baseline row is unchanged by the second migrate");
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
                "CliDbMigrationMigrateCommand.java", "CliDbMigrationValidateCommand.java",
                "CliDbMigrationInfoCommand.java",
                "CliDbMigrationBaselineCommand.java",
                "CliDbMigrationRollbackCommand.java",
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
        return h2EntryConfig(E2E_LOCATION);
    }

    private MigrationEntryConfig h2EntryConfig(String location) {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of(location));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        return entryConfig;
    }

    /**
     * A real engine over the precheck fixture with the high version already applied: the
     * pending low version is out of order under every policy.
     */
    private CliHarness outOfOrderHarness() {
        MigrationEntryConfig entryConfig = h2EntryConfig("/nop/cli/db-migration/precheck");
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());
        CliHarness harness = harness(engine, contextFactory);

        new MigrationHistoryManager(jdbcTemplate, "default")
                .ensureHistoryTableExists(jdbcTemplate.getDialectForQuerySpace("default"));
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion("2.0.0");
        row.setState(LedgerStates.SUCCEEDED);
        row.setAttempt(1);
        row.setAttemptKind("APPLY");
        row.setApplyAttempt(1);
        row.setDescription("applied high version");
        row.setType("VERSIONED");
        // no stored checksum: the per-migration defence compares only a stored value, so
        // the applied high version does not throw after the precheck in the ignore/execute
        // paths (the precheck drift diagnostic is covered by the nop-db-migration tests)
        row.setChecksum(null);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("cli-test");
        row.setInstalledOn(java.time.LocalDateTime.now().minusHours(1));
        row.setCreateTime(java.time.LocalDateTime.now());
        row.setUpdateTime(java.time.LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        return harness;
    }

    private static List<String> optionNames(CommandLine commandLine) {
        List<String> names = new ArrayList<>();
        for (CommandLine.Model.OptionSpec option : commandLine.getCommandSpec().options()) {
            Collections.addAll(names, option.names());
        }
        return names;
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
        CliDbMigrationValidateCommand validate = configure(new CliDbMigrationValidateCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationBaselineCommand baseline = configure(new CliDbMigrationBaselineCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationRollbackCommand rollback = configure(new CliDbMigrationRollbackCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationRepairCommand repair = configure(new CliDbMigrationRepairCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationUpgradeLedgerCommand upgrade = configure(new CliDbMigrationUpgradeLedgerCommand(),
                engine, contextFactory, jdbcTemplate, out, err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);
        factory.instances.put(CliDbMigrationValidateCommand.class, validate);
        factory.instances.put(CliDbMigrationBaselineCommand.class, baseline);
        factory.instances.put(CliDbMigrationRollbackCommand.class, rollback);
        factory.instances.put(CliDbMigrationRepairCommand.class, repair);
        factory.instances.put(CliDbMigrationUpgradeLedgerCommand.class, upgrade);

        return new CliHarness(new CommandLine(new MainCommand(), factory),
                migrate, validate, baseline, rollback, repair, upgrade, contextFactory, outBytes, errBytes);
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
        final CliDbMigrationValidateCommand validate;
        final CliDbMigrationBaselineCommand baseline;
        final CliDbMigrationRollbackCommand rollback;
        final CliDbMigrationRepairCommand repair;
        final CliDbMigrationUpgradeLedgerCommand upgrade;
        final MigrationContextFactory contextFactory;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        CliHarness(CommandLine commandLine, CliDbMigrationMigrateCommand migrate,
                   CliDbMigrationValidateCommand validate,
                   CliDbMigrationBaselineCommand baseline,
                   CliDbMigrationRollbackCommand rollback, CliDbMigrationRepairCommand repair,
                   CliDbMigrationUpgradeLedgerCommand upgrade, MigrationContextFactory contextFactory,
                   ByteArrayOutputStream outBytes, ByteArrayOutputStream errBytes) {
            this.commandLine = commandLine;
            this.migrate = migrate;
            this.validate = validate;
            this.baseline = baseline;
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
    static class RecordingMigrationEngine implements IMigrationEngine {
        final List<String> calls = new ArrayList<>();
        MigrationContext lastMigrateContext;
        MigrationContext lastRollbackContext;
        MigrationResult migrateResult = new MigrationResult();
        MigrationResult rollbackResult = new MigrationResult();
        RollbackPlan dryRunPlan = new RollbackPlan(List.of(), List.of());
        MigrationValidationResult validateResult =
                new MigrationValidationResult("default", List.of(), MigrationOutOfOrderPolicy.DEFAULT);
        MigrationInfoResult infoResult = new MigrationInfoResult("default", List.of());
        io.nop.db.migration.core.MigrationPlanResult planResult =
                new io.nop.db.migration.core.MigrationPlanResult("default", List.of(), null,
                        validateResult);
        io.nop.db.migration.core.MigrationPlanResult dryRunResult =
                new io.nop.db.migration.core.MigrationPlanResult("default", List.of(), null,
                        validateResult);
        RuntimeException migrateFailure;
        RuntimeException validateFailure;
        RuntimeException infoFailure;
        RuntimeException planFailure;
        RuntimeException rollbackFailure;
        RuntimeException repairFailure;
        RuntimeException baselineFailure;
        RuntimeException upgradeFailure;

        @Override
        public MigrationResult migrate(MigrationContext context) {
            calls.add("migrate");
            lastMigrateContext = context;
            if (migrateFailure != null) {
                throw migrateFailure;
            }
            return migrateResult;
        }

        @Override
        public MigrationPlanResult migrateDryRun(MigrationContext context) {
            calls.add("migrateDryRun");
            lastMigrateContext = context;
            if (migrateFailure != null) {
                throw migrateFailure;
            }
            return dryRunResult;
        }

        @Override
        public MigrationValidationResult validate(MigrationContext context) {
            calls.add("validate");
            if (validateFailure != null) {
                throw validateFailure;
            }
            return validateResult;
        }

        @Override
        public MigrationInfoResult info(MigrationContext context) {
            calls.add("info");
            if (infoFailure != null) {
                throw infoFailure;
            }
            return infoResult;
        }

        @Override
        public io.nop.db.migration.core.MigrationPlanResult plan(MigrationContext context) {
            calls.add("plan");
            if (planFailure != null) {
                throw planFailure;
            }
            return planResult;
        }

        @Override
        public MigrationResult baseline(String version, boolean confirm, MigrationContext context) {
            calls.add("baseline:" + version + ":" + confirm);
            if (baselineFailure != null) {
                throw baselineFailure;
            }
            return migrateResult;
        }

        @Override
        public MigrationResult rollback(String version, MigrationContext context) {
            calls.add("rollback:" + version);
            lastRollbackContext = context;
            if (rollbackFailure != null) {
                throw rollbackFailure;
            }
            return rollbackResult;
        }

        @Override
        public MigrationResult rollback(RollbackSelection selection, MigrationContext context) {
            calls.add(token("rollback", selection));
            if (rollbackFailure != null) {
                throw rollbackFailure;
            }
            return rollbackResult;
        }

        @Override
        public RollbackPlan planRollback(RollbackSelection selection, MigrationContext context) {
            calls.add(token("plan", selection));
            if (rollbackFailure != null) {
                throw rollbackFailure;
            }
            return dryRunPlan;
        }

        private static String token(String prefix, RollbackSelection selection) {
            switch (selection.getKind()) {
                case VERSION:
                    return prefix + ":" + selection.getVersion();
                case TO:
                    return prefix + "-to:" + selection.getVersion();
                case COUNT:
                    return prefix + "-count:" + selection.getCount();
                case LAST:
                default:
                    return prefix + "-last";
            }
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
