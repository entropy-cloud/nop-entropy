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
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationOutOfOrderPolicy;
import io.nop.db.migration.core.MigrationProblem;
import io.nop.db.migration.core.MigrationProblemCode;
import io.nop.db.migration.core.MigrationQuerySpaceOrder;
import io.nop.db.migration.core.MigrationValidationResult;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.commons.type.StdSqlType;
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

import static io.nop.db.migration.core.MigrationProblemCode.CHECKSUM_MISMATCH;
import static io.nop.db.migration.core.MigrationProblemCode.DIRTY_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.FAILED_MIGRATION;
import static io.nop.db.migration.core.MigrationProblemCode.ROLLBACK_IMPOSSIBLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code db-migration validate} CLI surface (plan D2/D10): the command delegates to the
 * facade exactly once per querySpace, maps the result to the documented exit codes and prints
 * either the line form or the JSON form. The end-to-end case goes from {@code MainCommand}
 * through the real engine to the H2 ledger and back into the JSON output.
 */
class TestCliDbMigrationValidateCommand {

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
    // delegation, exit codes and output shapes
    // ------------------------------------------------------------------

    @Test
    void testValidateDelegatesToTheFacade() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "validate"));

        assertEquals(List.of("validate"), engine.calls, "the CLI calls the facade, it never judges itself");
        assertEquals(List.of("default"), harness.factory.created);
    }

    @Test
    void testCleanResultExitsZeroAndPrintsTheSummary() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "validate"));
        assertTrue(harness.out().contains("errors=0 warnings=0"), harness.out());
    }

    @Test
    void testWarnOnlyResultExitsZero() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.validateResult = result(problem(ROLLBACK_IMPOSSIBLE, "1.0.0"));
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "validate"),
                "a warning never changes the exit code");
        assertTrue(harness.out().contains("[WARN] ROLLBACK_IMPOSSIBLE"), harness.out());
    }

    @Test
    void testDirtyOnlyResultExitsThree() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.validateResult = result(problem(DIRTY_MIGRATION, "1.0.0"));
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(3, harness.commandLine.execute("db-migration", "validate"),
                "exit code 3 means a human repair is required");
    }

    @Test
    void testFailedResultExitsOne() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.validateResult = result(problem(FAILED_MIGRATION, "1.0.0"));
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "validate"),
                "only DIRTY_MIGRATION maps to 3; a FAILED row is a generic failure");
    }

    @Test
    void testMixedResultWithDirtyExitsOne() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.validateResult = result(problem(DIRTY_MIGRATION, "1.0.0"),
                problem(CHECKSUM_MISMATCH, "2.0.0"));
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "validate"),
                "3 is reserved for a dirty-only outcome");
    }

    @Test
    void testJsonOutputIsTheStructuredModel() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.validateResult = result(problem(CHECKSUM_MISMATCH, "1.0.0"));
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "validate", "--json"));

        Map<String, Object> json = JsonTool.parseMap(harness.out().trim());
        assertEquals("default", json.get("querySpace"));
        assertEquals(1, json.get("errorCount"));
        assertEquals("fail", json.get("outOfOrderPolicy"));
        List<?> problems = (List<?>) json.get("problems");
        assertEquals(1, problems.size());
        assertEquals("CHECKSUM_MISMATCH", ((Map<?, ?>) problems.get(0)).get("code"));
    }

    @Test
    void testUnknownOptionIsAUsageError() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        ValidateHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "validate", "--no-such-option"));
        assertTrue(engine.calls.isEmpty(), "a usage error never reaches the engine");
    }

    @Test
    void testExitCodeMappingIsTheDocumentedTable() {
        assertEquals(0, CliDbMigrationValidateCommand.exitCodeOf(result()));
        assertEquals(0, CliDbMigrationValidateCommand.exitCodeOf(
                result(problem(ROLLBACK_IMPOSSIBLE, "1.0.0"))));
        assertEquals(3, CliDbMigrationValidateCommand.exitCodeOf(
                result(problem(DIRTY_MIGRATION, "1.0.0"))));
        assertEquals(1, CliDbMigrationValidateCommand.exitCodeOf(
                result(problem(FAILED_MIGRATION, "1.0.0"))));
        assertEquals(1, CliDbMigrationValidateCommand.exitCodeOf(
                result(problem(DIRTY_MIGRATION, "1.0.0"), problem(FAILED_MIGRATION, "2.0.0"))));
    }

    // ------------------------------------------------------------------
    // end to end: MainCommand -> engine -> ledger -> JSON
    // ------------------------------------------------------------------

    @Test
    void testValidateEndToEndReportsAChecksumMismatchAsJson() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of(E2E_LOCATION));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        ModelProvidingContextFactory contextFactory = new ModelProvidingContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());
        ValidateHarness harness = harness(engine, contextFactory);

        // build the database from the real file
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate"), harness.err());
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        assertNotNull(store.loadHistory(E2E_VERSION));
        assertTrue(tableExists(E2E_TABLE), "the migration really executed on H2");

        // the file changed: the same version now parses to different content
        contextFactory.migrations = List.of(changedMigration());
        harness.resetOut();
        assertEquals(1, harness.commandLine.execute("db-migration", "validate", "--json"),
                "a checksum mismatch is an ERROR, so the exit code is 1");

        Map<String, Object> json = JsonTool.parseMap(harness.out().trim());
        List<?> problems = (List<?>) json.get("problems");
        assertEquals(1, problems.size(), harness.out());
        Map<?, ?> problem = (Map<?, ?>) problems.get(0);
        assertEquals("CHECKSUM_MISMATCH", problem.get("code"));
        assertEquals("ERROR", problem.get("severity"));
        assertEquals(E2E_VERSION, problem.get("version"));
        assertEquals("LEDGER", problem.get("source"));
    }

    private DbMigrationModel changedMigration() {
        CreateTableChange change = new CreateTableChange();
        change.setId("changed-change");
        change.setType("createTable");
        change.setName(E2E_TABLE);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        ColumnDefinition extra = new ColumnDefinition();
        extra.setName("changed_column");
        extra.setType(StdSqlType.VARCHAR);
        extra.setSize(20);
        change.setColumns(new ArrayList<>(List.of(column, extra)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(E2E_VERSION);
        migration.setDescription("changed content for the same version");
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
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

    // ------------------------------------------------------------------
    // harness
    // ------------------------------------------------------------------

    private static MigrationProblem problem(MigrationProblemCode code, String version) {
        return new MigrationProblem(code, code.severityFor(MigrationOutOfOrderPolicy.DEFAULT),
                version, code.getMessage(), "constructed detail", code.getSource(), List.of());
    }

    private static MigrationValidationResult result(MigrationProblem... problems) {
        return new MigrationValidationResult("default", List.of(problems),
                MigrationOutOfOrderPolicy.DEFAULT);
    }

    private RecordingContextFactory recordingFactory() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        return new RecordingContextFactory(entryConfig);
    }

    private ValidateHarness harness(IMigrationEngine engine, MigrationContextFactory contextFactory) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationValidateCommand validate = new CliDbMigrationValidateCommand();
        validate.setMigrationEngine(engine);
        validate.setContextFactory(contextFactory);
        validate.setJdbcTemplate(jdbcTemplate);
        validate.setOut(out);
        validate.setErr(err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationValidateCommand.class, validate);
        // the migrate leg of the end-to-end case goes through the real command
        CliDbMigrationMigrateCommand migrate = new CliDbMigrationMigrateCommand();
        migrate.setMigrationEngine(engine);
        migrate.setContextFactory(contextFactory);
        migrate.setJdbcTemplate(jdbcTemplate);
        migrate.setOut(out);
        migrate.setErr(err);
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);

        return new ValidateHarness(new CommandLine(new MainCommand(), factory),
                (RecordingContextFactory) (contextFactory instanceof RecordingContextFactory
                        ? contextFactory : null),
                contextFactory, outBytes, errBytes);
    }

    static final class ValidateHarness {
        final CommandLine commandLine;
        final RecordingContextFactory factory;
        final MigrationContextFactory contextFactory;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        ValidateHarness(CommandLine commandLine, RecordingContextFactory factory,
                        MigrationContextFactory contextFactory, ByteArrayOutputStream outBytes,
                        ByteArrayOutputStream errBytes) {
            this.commandLine = commandLine;
            this.factory = factory;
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

    /** Records the querySpaces without touching a database (the migrate CLI test double). */
    static class RecordingContextFactory extends MigrationContextFactory {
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

    /**
     * The production-like test factory: when {@link #migrations} is set the context carries
     * that resolved set instead of scanning the location. It is how the "the file changed"
     * step is expressed without rewriting a VFS fixture.
     */
    static final class ModelProvidingContextFactory extends RecordingContextFactory {
        List<DbMigrationModel> migrations;

        ModelProvidingContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            MigrationContext context = super.create(querySpace, jdbcTemplate);
            context.setMigrationPaths(getEntryConfig().getLocations());
            if (migrations != null) {
                context.setMigrations(new ArrayList<>(migrations));
            }
            return context;
        }
    }
}
