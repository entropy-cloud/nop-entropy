/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CLI-level journey scenarios of plan Phase 7: the same cross-command sequences as the
 * module-level journey, but entered through {@code MainCommand} so the final
 * {@code validate} / {@code info} output is the one a user sees.
 *
 * <ul>
 *   <li>A: migrate -&gt; changed model -&gt; {@code validate --json} reports
 *       {@code CHECKSUM_MISMATCH} -&gt; {@code repair --align-checksum} -&gt; validate exits 0.</li>
 *   <li>C: {@code migrate --fake} -&gt; info shows {@code APPLIED+fake} -&gt; migrate no-op -&gt;
 *       changed model -&gt; validate reports the drift -&gt; {@code rollback --fake --confirm}
 *       -&gt; migrate really executes.</li>
 * </ul>
 */
class TestCliDbMigrationJourneyScenarios {

    private static final String LOCATION = "/nop/cli/db-migration/e2e";
    private static final String VERSION = "1.0.0";
    private static final String TABLE = "cli_journey_t";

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

    @Test
    void testScenarioADiagnoseRepairThroughTheMainCommand() {
        MutableContextFactory contextFactory = contextFactory(original());
        Harness harness = harness(contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertTrue(tableExists(TABLE));
        assertEquals(LedgerStates.SUCCEEDED, store().loadHistory(VERSION).getState());

        // the file changed: the resolved model of the same version differs
        contextFactory.migrations = changed();
        harness.resetOut();
        assertEquals(1, harness.commandLine.execute("db-migration", "validate", "--json"),
                harness.err());
        Map<String, Object> drift = JsonTool.parseMap(harness.out().trim());
        assertEquals(1, drift.get("errorCount"));
        Map<?, ?> problem = (Map<?, ?>) ((List<?>) drift.get("problems")).get(0);
        assertEquals("CHECKSUM_MISMATCH", problem.get("code"));
        assertTrue(((List<?>) problem.get("repairActions")).contains("ALIGN_CHECKSUM"),
                "the JSON problem exposes the action the repair command accepts");

        harness.resetOut();
        assertEquals(0, harness.commandLine.execute("db-migration", "repair",
                "--align-checksum", "--version", VERSION, "--confirm"), harness.err());

        harness.resetOut();
        assertEquals(0, harness.commandLine.execute("db-migration", "validate"), harness.err());
        assertTrue(harness.out().contains("errors=0 warnings=0"), harness.out());
    }

    @Test
    void testScenarioCFakeLifecycleThroughTheMainCommand() {
        MutableContextFactory contextFactory = contextFactory(original());
        Harness harness = harness(contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--fake", "--version", VERSION, "--installed-by", "cli-test"), harness.err());
        assertFalse(tableExists(TABLE), "fake executes no SQL");
        NopDbMigrationHistory fakeRow = store().loadHistory(VERSION);
        assertNotNull(fakeRow);
        assertEquals(LedgerStates.SUCCEEDED, fakeRow.getState());
        assertEquals(Boolean.TRUE, fakeRow.getFake());

        harness.resetOut();
        assertEquals(0, harness.commandLine.execute("db-migration", "info"), harness.err());
        assertTrue(harness.out().contains("APPLIED"), harness.out());
        assertTrue(harness.out().contains("fake"), harness.out());

        harness.resetOut();
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertFalse(tableExists(TABLE), "a fake row is applied: migrate does not rerun it");

        contextFactory.migrations = changed();
        harness.resetOut();
        assertEquals(1, harness.commandLine.execute("db-migration", "validate"), harness.err());
        assertTrue(harness.out().contains("CHECKSUM_MISMATCH"), harness.out());

        harness.resetOut();
        assertEquals(0, harness.commandLine.execute("db-migration", "rollback",
                "--fake", "--version", VERSION, "--confirm"), harness.err());
        assertEquals(LedgerStates.PENDING, store().loadHistory(VERSION).getState());
        assertNull(store().loadHistory(VERSION).getFake());
        assertFalse(tableExists(TABLE), "cancelling a fake executes no inverse either");

        harness.resetOut();
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                "--installed-by", "cli-test"), harness.err());
        assertTrue(tableExists(TABLE), "the next migrate really executes");
        assertEquals(LedgerStates.SUCCEEDED, store().loadHistory(VERSION).getState());
        assertNull(store().loadHistory(VERSION).getFake());
    }

    // ------------------------------------------------------------------
    // models and harness
    // ------------------------------------------------------------------

    private List<DbMigrationModel> original() {
        return List.of(model(false));
    }

    private List<DbMigrationModel> changed() {
        return List.of(model(true));
    }

    private DbMigrationModel model(boolean changed) {
        CreateTableChange change = new CreateTableChange();
        change.setId("create-" + TABLE);
        change.setType("createTable");
        change.setName(TABLE);
        ColumnDefinition id = new ColumnDefinition();
        id.setName("id");
        id.setType(StdSqlType.INTEGER);
        id.setPrimaryKey(true);
        id.setNullable(false);
        List<ColumnDefinition> columns = new ArrayList<>(List.of(id));
        if (changed) {
            ColumnDefinition extra = new ColumnDefinition();
            extra.setName("extra_column");
            extra.setType(StdSqlType.VARCHAR);
            extra.setSize(50);
            columns.add(extra);
        }
        change.setColumns(columns);
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(VERSION);
        migration.setDescription(changed ? "changed content" : "original content");
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }

    private MutableContextFactory contextFactory(List<DbMigrationModel> migrations) {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of(LOCATION));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        MutableContextFactory contextFactory = new MutableContextFactory(entryConfig);
        contextFactory.migrations = migrations;
        return contextFactory;
    }

    private Harness harness(MutableContextFactory contextFactory) {
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationMigrateCommand migrate = configure(new CliDbMigrationMigrateCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationValidateCommand validate = configure(new CliDbMigrationValidateCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationInfoCommand info = configure(new CliDbMigrationInfoCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationRollbackCommand rollback = configure(new CliDbMigrationRollbackCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationRepairCommand repair = configure(new CliDbMigrationRepairCommand(),
                engine, contextFactory, out, err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);
        factory.instances.put(CliDbMigrationValidateCommand.class, validate);
        factory.instances.put(CliDbMigrationInfoCommand.class, info);
        factory.instances.put(CliDbMigrationRollbackCommand.class, rollback);
        factory.instances.put(CliDbMigrationRepairCommand.class, repair);
        return new Harness(new CommandLine(new MainCommand(), factory), outBytes, errBytes);
    }

    private <T extends AbstractDbMigrationCommand> T configure(T command, MigrationEngine engine,
                                                               MigrationContextFactory contextFactory,
                                                               PrintStream out, PrintStream err) {
        command.setMigrationEngine(engine);
        command.setContextFactory(contextFactory);
        command.setJdbcTemplate(jdbcTemplate);
        command.setOut(out);
        command.setErr(err);
        return command;
    }

    private MigrationLedgerStore store() {
        return new MigrationLedgerStore(jdbcTemplate, "default");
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

    /** Carries the resolved model list so a scenario can express "the file changed". */
    static final class MutableContextFactory extends MigrationContextFactory {
        List<DbMigrationModel> migrations = List.of();

        MutableContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            MigrationContext context = super.create(querySpace, jdbcTemplate);
            context.setMigrations(new ArrayList<>(migrations));
            return context;
        }
    }

    static final class Harness {
        final CommandLine commandLine;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        Harness(CommandLine commandLine, ByteArrayOutputStream outBytes,
                ByteArrayOutputStream errBytes) {
            this.commandLine = commandLine;
            this.outBytes = outBytes;
            this.errBytes = errBytes;
        }

        String out() {
            return outBytes.toString(StandardCharsets.UTF_8);
        }

        String err() {
            return errBytes.toString(StandardCharsets.UTF_8);
        }

        void resetOut() {
            outBytes.reset();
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
}
