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
import io.nop.commons.type.StdSqlType;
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
import io.nop.db.migration.core.MigrationJson;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.MigrationRecord;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationValidationResult;
import io.nop.db.migration.core.RollbackPlan;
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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code --json} surface of {@code db-migration plan / migrate / rollback} (plan
 * Phase 4, D6/D11/M5/M6/m7): one JSON document line per querySpace, the failure document
 * for a thrown failure and for a result-type failure, the {@code mode} token (never a
 * {@code dryRun} boolean), and the wiring check - the printed line is the result model's
 * {@code toJsonMap} stringified by {@link JsonTool}, not a CLI-side second format.
 */
class TestCliDbMigrationJsonCommand {

    private static final ZoneId ZONE = ZoneId.systemDefault();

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
    // end to end: MainCommand -> real engine -> script-parseable documents
    // ------------------------------------------------------------------

    @Test
    void testPlanAndDryRunJsonEndToEndMatchTheTextEntries() {
        Harness harness = e2eHarness(List.of(model("V1.0.0__create"), model("V2.0.0__create2")));

        assertEquals(0, harness.commandLine.execute("db-migration", "plan", "--json"),
                harness.err() + "\nOUT:\n" + harness.out());
        Map<String, Object> doc = singleDoc(harness.out());
        assertEquals("plan", doc.get("command"));
        assertEquals("plan", doc.get("mode"));
        assertEquals(Boolean.TRUE, doc.get("success"));
        assertEquals(0, ((Number) doc.get("exitCode")).intValue());
        assertNotNull(doc.get("timeZone"), "M11: the zone source is recorded");
        assertFalse(doc.containsKey("dryRun"));
        List<?> entries = (List<?>) doc.get("entries");
        assertEquals(List.of("V1.0.0__create", "V2.0.0__create2"), versions(entries));

        // the JSON entries are the same model the text form prints
        assertEquals(0, harness.commandLine.execute("db-migration", "plan"), harness.err());
        String text = harness.out();
        for (Object entry : entries) {
            assertTrue(text.contains(((Map<?, ?>) entry).get("version").toString()),
                    "text and JSON come from the same result model");
        }

        // migrate --dry-run --json: same shape, mode only
        assertEquals(0, harness.commandLine
                .execute("db-migration", "migrate", "--dry-run", "--json"), harness.err());
        Map<String, Object> dryRun = singleDoc(harness.out());
        assertEquals("migrate", dryRun.get("command"));
        assertEquals("dry-run", dryRun.get("mode"));
        assertEquals(versions(entries), versions((List<?>) dryRun.get("entries")),
                "the dry-run document carries the same entry set");

        // rollback --dry-run --json on an applied ledger returns the inverse plan (M5)
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate"), harness.err());
        // the drop-table inverse is destructive: annotated, exit 1 without the permission (M5)
        assertEquals(1, harness.commandLine
                .execute("db-migration", "rollback", "--last", "--dry-run", "--json"), harness.err());
        Map<String, Object> rollback = singleDoc(harness.out());
        assertEquals("rollback", rollback.get("command"));
        assertEquals("rollback-dry-run", rollback.get("mode"));
        assertEquals(Boolean.FALSE, rollback.get("success"));
        assertEquals(Boolean.FALSE, rollback.get("executable"));
        List<?> rollbackEntries = (List<?>) rollback.get("entries");
        assertFalse(rollbackEntries.isEmpty(), "the applied version has an inverse entry");
        assertEquals("V2.0.0__create2", ((Map<?, ?>) rollbackEntries.get(0)).get("version"));

        // with the explicit permission the same plan is executable (M5)
        assertEquals(0, harness.commandLine.execute("db-migration", "rollback", "--last",
                "--dry-run", "--json", "--allow-destructive-rollback"), harness.err());
        Map<String, Object> allowed = singleDoc(harness.out());
        assertEquals(Boolean.TRUE, allowed.get("executable"));
        assertEquals(Boolean.TRUE, allowed.get("success"));
    }

    @Test
    void testRealMigrateJsonReportsRecordsOfTheExecution() {
        Harness harness = e2eHarness(List.of(model("V1.0.0__create")));

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate", "--json"),
                harness.err());
        Map<String, Object> doc = singleDoc(harness.out());
        assertEquals("migrate", doc.get("command"));
        assertEquals("apply", doc.get("mode"));
        assertEquals(Boolean.TRUE, doc.get("success"));
        assertEquals(1, ((Number) doc.get("executedCount")).intValue());
        List<?> records = (List<?>) doc.get("records");
        Map<?, ?> record = (Map<?, ?>) records.get(0);
        assertEquals("V1.0.0__create", record.get("version"));
        assertEquals("SUCCEEDED", record.get("state"));
        assertNotNull(record.get("installedOn"),
                "the installedOn is filled from the history row (Date -> UTC)");
        assertTrue(record.get("installedOn").toString().endsWith("Z"), "ISO-8601 UTC");
    }

    // ------------------------------------------------------------------
    // wiring: the printed line IS the model's toJsonMap, stringified
    // ------------------------------------------------------------------

    @Test
    void testPrintedJsonIsTheResultModelSerializationNotACliFormat() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        MigrationValidationResult validation = new MigrationValidationResult("default",
                List.of(), io.nop.db.migration.core.MigrationOutOfOrderPolicy.DEFAULT);
        MigrationPlanResult planResult = new MigrationPlanResult("default", "h2", List.of(),
                io.nop.db.migration.core.MigrationPlanSummary.of(List.of(),
                        io.nop.db.migration.core.MigrationOutOfOrderPolicy.DEFAULT, false),
                validation, List.of()).withBaselineVersion("V0.9.0");
        engine.planResult = planResult;
        Harness harness = harness(engine);

        assertEquals(0, harness.commandLine.execute("db-migration", "plan", "--json"),
                harness.err());

        assertEquals(List.of("plan"), engine.calls);
        assertEquals(JsonTool.stringify(
                        planResult.toJsonMap("plan", "plan", 0, ZONE)) + "\n",
                harness.out(),
                "the CLI prints the result model's toJsonMap, not its own format");
    }

    // ------------------------------------------------------------------
    // failure documents (M6): thrown failure and result-type failure
    // ------------------------------------------------------------------

    @Test
    void testThrownNopExceptionFailureProducesTheFailureDocument() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.planFailure = new NopException(
                io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                .param("querySpace", "default");
        Harness harness = harness(engine);

        assertEquals(1, harness.commandLine.execute("db-migration", "plan", "--json"),
                harness.err());

        Map<String, Object> doc = singleDoc(harness.out());
        assertEquals(Boolean.FALSE, doc.get("success"));
        assertEquals("plan", doc.get("command"));
        assertEquals("plan", doc.get("mode"));
        assertEquals("nop.err.db-migration.ledger-schema-mismatch", doc.get("errorCode"));
        assertEquals(1, ((Number) doc.get("exitCode")).intValue());
        assertEquals(1, ((Number) doc.get("schemaVersion")).intValue());
        // the human readable line stays on stderr, stdout has only the document
        assertTrue(harness.err().contains("nop.err.db-migration.ledger-schema-mismatch"));
    }

    @Test
    void testThrownRuntimeExceptionFailureHasTheSameShapeAsTheTypedOne() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.migrateFailure = new IllegalStateException("boom");
        Harness harness = harness(engine);

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate", "--json"),
                harness.err());

        Map<String, Object> doc = singleDoc(harness.out());
        assertEquals(Boolean.FALSE, doc.get("success"));
        assertEquals("migrate", doc.get("command"));
        assertEquals("apply", doc.get("mode"));
        assertEquals("IllegalStateException", doc.get("errorCode"));
        assertEquals(1, ((Number) doc.get("exitCode")).intValue());
        assertShapeEquals(thrownShape(), doc);
    }

    @Test
    void testResultTypeFailureProducesTheSameFailureShapeWithAnErrorCode() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        MigrationResult failed = new MigrationResult();
        failed.setErrorMessage("unit failed");
        MigrationRecord record = new MigrationRecord();
        record.setVersion("V1.0.0__boom");
        record.setSuccess(false);
        record.setErrorCode("ERR_DB_MIGRATION_UNIT_FAILED");
        failed.addRecord(record);
        engine.migrateResult = failed;
        Harness harness = harness(engine);

        assertEquals(1, harness.commandLine.execute("db-migration", "migrate", "--json"),
                harness.err());

        Map<String, Object> doc = singleDoc(harness.out());
        assertEquals(Boolean.FALSE, doc.get("success"));
        assertEquals("migrate", doc.get("command"));
        assertEquals("apply", doc.get("mode"));
        assertEquals("ERR_DB_MIGRATION_UNIT_FAILED", doc.get("errorCode"),
                "M6: the result-type failure carries a non-empty errorCode");
        assertEquals(1, ((Number) doc.get("exitCode")).intValue());
        assertShapeEquals(thrownShape(), doc);
    }

    private List<String> thrownShape() {
        return List.of("schemaVersion", "querySpace", "command", "mode", "success",
                "errorCode", "errorMessage", "exitCode");
    }

    private void assertShapeEquals(List<String> expected, Map<String, Object> doc) {
        assertEquals(expected, new ArrayList<>(doc.keySet()),
                "both failure sources share the same document shape");
    }

    // ------------------------------------------------------------------
    // rollback real result and fake cancellation reuse the result document
    // ------------------------------------------------------------------

    @Test
    void testRollbackRealJsonAndValidateInfoStayUnchanged() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        MigrationResult rollbackResult = new MigrationResult();
        MigrationRecord record = new MigrationRecord("V1.0.0__a", "a", "chk", 3, "tester");
        rollbackResult.addRecord(record);
        engine.rollbackResult = rollbackResult;
        Harness harness = harness(engine);

        assertEquals(0, harness.commandLine
                .execute("db-migration", "rollback", "--last", "--json"), harness.err());
        Map<String, Object> doc = singleDoc(harness.out());
        assertEquals("rollback", doc.get("command"));
        assertEquals("rollback", doc.get("mode"));
        assertEquals(Boolean.TRUE, doc.get("success"));
        assertEquals(1, ((List<?>) doc.get("records")).size());

        // validate/info keep their delivered shapes (no schemaVersion, no mode, no timeZone)
        assertEquals(0, harness.commandLine.execute("db-migration", "validate", "--json"),
                harness.err());
        Map<String, Object> validate = singleDoc(harness.out());
        assertFalse(validate.containsKey("schemaVersion"),
                "the WI13 validate shape is unchanged");
        assertFalse(validate.containsKey("mode"));
        int beforeInfo = harness.outBytes.size();
        assertEquals(0, harness.commandLine.execute("db-migration", "info", "--json"),
                harness.err());
        String infoOut = harness.out().substring(beforeInfo);
        assertTrue(infoOut.trim().startsWith("["), "info stays a JSON array: " + infoOut);
        assertFalse(infoOut.contains("schemaVersion"),
                "the WI13 info row shape is unchanged");
    }

    // ------------------------------------------------------------------
    // several querySpaces: one document per querySpace, in execution order
    // ------------------------------------------------------------------

    @Test
    void testMultiQuerySpacePrintsOneDocumentPerQuerySpaceInOrder() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setQuerySpaces(List.of("b", "a"));
        E2eContextFactory contextFactory = new E2eContextFactory(entryConfig);
        // the document carries the context's querySpace: the result is built per call
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine() {
                    @Override
                    public MigrationPlanResult plan(MigrationContext context) {
                        calls.add("plan");
                        return new MigrationPlanResult(context.getQuerySpace(), "h2", List.of(),
                                io.nop.db.migration.core.MigrationPlanSummary.of(List.of(),
                                        io.nop.db.migration.core.MigrationOutOfOrderPolicy.DEFAULT,
                                        false),
                                null, List.of());
                    }
                };
        Harness harness = harness(engine, contextFactory);

        assertEquals(0, harness.commandLine.execute("db-migration", "plan", "--json"),
                harness.err());

        String[] lines = harness.out().trim().split("\n");
        assertEquals(2, lines.length, "exactly one document per querySpace");
        List<String> order = new ArrayList<>();
        for (String line : lines) {
            Map<String, Object> doc = (Map<String, Object>) JsonTool.parse(line);
            order.add((String) doc.get("querySpace"));
        }
        assertEquals(contextFactory.querySpaces(), order,
                "the document order follows the querySpace execution order");
    }

    // ------------------------------------------------------------------
    // harness
    // ------------------------------------------------------------------

    private Harness harness(IMigrationEngine engine) {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        return harness(engine, new TestCliDbMigrationCommand.RecordingContextFactory(entryConfig));
    }

    private Harness harness(IMigrationEngine engine, MigrationContextFactory contextFactory) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationPlanCommand plan = configure(new CliDbMigrationPlanCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationMigrateCommand migrate = configure(new CliDbMigrationMigrateCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationRollbackCommand rollback = configure(new CliDbMigrationRollbackCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationValidateCommand validate = configure(new CliDbMigrationValidateCommand(),
                engine, contextFactory, out, err);
        CliDbMigrationInfoCommand info = configure(new CliDbMigrationInfoCommand(),
                engine, contextFactory, out, err);

        TestCliDbMigrationMigrateDryRunCommand.MapFactory factory =
                new TestCliDbMigrationMigrateDryRunCommand.MapFactory();
        factory.instances.put(CliDbMigrationPlanCommand.class, plan);
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);
        factory.instances.put(CliDbMigrationRollbackCommand.class, rollback);
        factory.instances.put(CliDbMigrationValidateCommand.class, validate);
        factory.instances.put(CliDbMigrationInfoCommand.class, info);

        return new Harness(new CommandLine(new MainCommand(), factory), outBytes, errBytes);
    }

    private Harness e2eHarness(List<DbMigrationModel> migrations) {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of("/nop/cli/db-migration/e2e"));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        E2eContextFactory contextFactory = new E2eContextFactory(entryConfig);
        contextFactory.migrations = migrations;
        return harness(new MigrationEngine(), contextFactory);
    }

    private <T extends AbstractDbMigrationCommand> T configure(T command,
                                                                      IMigrationEngine engine,
                                                                      MigrationContextFactory contextFactory,
                                                                      PrintStream out, PrintStream err) {
        command.setMigrationEngine(engine);
        command.setContextFactory(contextFactory);
        command.setJdbcTemplate(jdbcTemplate);
        command.setOut(out);
        command.setErr(err);
        return command;
    }

    private Map<String, Object> singleDoc(String out) {
        String[] lines = out.trim().split("\n");
        String json = lines[lines.length - 1];
        assertTrue(json.startsWith("{"), "stdout must carry a JSON document line: " + out);
        return (Map<String, Object>) JsonTool.parse(json);
    }

    private List<String> versions(List<?> entries) {
        List<String> versions = new ArrayList<>();
        for (Object entry : entries) {
            versions.add(((Map<?, ?>) entry).get("version").toString());
        }
        return versions;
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
    }

    static class E2eContextFactory extends MigrationContextFactory {
        List<DbMigrationModel> migrations;

        E2eContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            if (migrations == null) {
                // a bare context: the recording engines never touch a real datasource
                MigrationContext bare = new MigrationContext();
                bare.setQuerySpace(querySpace);
                bare.setJdbcTemplate(jdbcTemplate);
                return bare;
            }
            MigrationContext context = super.create(querySpace, jdbcTemplate);
            context.setMigrations(new ArrayList<>(migrations));
            return context;
        }
    }

    private DbMigrationModel model(String version) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName("t_" + version.toLowerCase().replace('v', 'v').replace('.', '_'));
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }
}
