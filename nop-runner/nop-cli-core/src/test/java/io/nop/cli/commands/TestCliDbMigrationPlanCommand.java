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
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationOutOfOrderPolicy;
import io.nop.db.migration.core.MigrationPlanEntry;
import io.nop.db.migration.core.MigrationPlanReason;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.MigrationPlanSummary;
import io.nop.db.migration.core.MigrationInfoEntry;
import io.nop.db.migration.core.MigrationInfoState;
import io.nop.db.migration.core.MigrationProblemCode;
import io.nop.db.migration.core.MigrationProblem;
import io.nop.db.migration.core.MigrationValidationResult;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code db-migration plan} CLI surface (plan D1, Phase 1): the command delegates to the
 * facade exactly once per querySpace, maps the validation result to the validate exit-code
 * table and prints the classified lines plus the summary. The end-to-end case goes from
 * {@code MainCommand} through the real engine to a mixed H2 ledger.
 *
 * <p>{@code --sql} is registered by Phase 2 and its preview is printed verbatim; {@code --json}
 * is a later phase, so using it now is a usage error, never a silent no-op.</p>
 */
class TestCliDbMigrationPlanCommand {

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
    // delegation, output shapes and exit codes
    // ------------------------------------------------------------------

    @Test
    void testPlanDelegatesToTheFacade() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        PlanHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "plan"));

        assertEquals(List.of("plan"), engine.calls,
                "the CLI calls the facade, it never derives a plan itself");
    }

    @Test
    void testTextOutputIsThePlanLinesAndTheSummary() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.planResult = planResult(List.of(entry("V1.0.0__create_user", MigrationInfoState.PENDING,
                io.nop.db.migration.core.MigrationPlanAction.EXECUTE,
                MigrationPlanReason.PENDING, true, true)));
        PlanHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "plan"));

        String out = harness.out();
        assertTrue(out.contains("querySpace=default plan"), out);
        assertTrue(out.contains("V1.0.0__create_user"), out);
        assertTrue(out.contains("action=EXECUTE"), out);
        assertTrue(out.contains("reason=PENDING"), out);
        assertTrue(out.contains("executable=true"), out);
        assertTrue(out.contains("summary: execute=1"), out);
    }

    @Test
    void testExitCodeFollowsTheValidateMapping() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.planResult = planResult(List.of(), validation(MigrationProblemCode.DIRTY_MIGRATION));
        assertEquals(3, harness(engine, recordingFactory()).commandLine
                        .execute("db-migration", "plan"),
                "a pure DIRTY_MIGRATION outcome needs a human repair");

        TestCliDbMigrationCommand.RecordingMigrationEngine failed =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        failed.planResult = planResult(List.of(), validation(MigrationProblemCode.FAILED_MIGRATION));
        assertEquals(1, harness(failed, recordingFactory()).commandLine
                .execute("db-migration", "plan"));

        TestCliDbMigrationCommand.RecordingMigrationEngine clean =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        clean.planResult = planResult(List.of(), validation(null));
        assertEquals(0, harness(clean, recordingFactory()).commandLine
                .execute("db-migration", "plan"));
    }

    @Test
    void testReadFailureExitsOne() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.planFailure = new NopException(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE);
        PlanHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "plan"));
        assertTrue(harness.err().contains(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode()),
                harness.err());
    }

    @Test
    void testUnregisteredOptionsAreUsageErrors() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        PlanHarness harness = harness(engine, recordingFactory());

        // --json is wired since plan Phase 4; an option that stays unregistered (the
        // not-yet-existing --target family) must remain a usage error, never a silent no-op
        assertEquals(2, harness.commandLine.execute("db-migration", "plan", "--target", "V"),
                "an unknown option is a usage error");
        assertTrue(engine.calls.isEmpty(), "a usage error never reaches the engine");
    }

    @Test
    void testSqlOptionIsPassedToTheEngineAndPrintedVerbatim() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.planResult = planResultWithSql();
        PlanHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "plan", "--sql"), harness.err());

        assertEquals(List.of("plan"), engine.calls);
        String out = harness.out();
        assertTrue(out.contains("-- db-migration plan: querySpace=default dialect=h2"), out);
        assertTrue(out.contains("CREATE TABLE t_sql (id INT)"), out);
    }

    // ------------------------------------------------------------------
    // end to end: MainCommand -> engine -> mixed ledger -> classified lines
    // ------------------------------------------------------------------

    @Test
    void testPlanEndToEndOnAMixedLedger() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of("/nop/cli/db-migration/e2e"));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        PlanContextFactory contextFactory = new PlanContextFactory(entryConfig);
        DbMigrationModel ignored = model("V3.0.0__ignored");
        ignored.setIgnore(true);
        contextFactory.migrations = List.of(
                model("V1.0.0__applied"), model("V2.0.0__pending"), model("V5.0.0__highest"),
                ignored);
        MigrationEngine engine = new MigrationEngine();
        PlanHarness harness = harness(engine, contextFactory);

        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(null);
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        seed(store, "V0.75.0__baseline", LedgerStates.MARKED_RAN, Boolean.TRUE);
        seed(store, "V1.0.0__applied", LedgerStates.SUCCEEDED, null);
        seed(store, "V2.0.0__pending", LedgerStates.PENDING, null);

        assertEquals(0, harness.commandLine.execute("db-migration", "plan"), harness.err());

        String out = harness.out();
        assertEquals("action=BASELINE", actionOf(out, "V0.75.0__baseline"));
        assertEquals("action=APPLIED", actionOf(out, "V1.0.0__applied"));
        assertEquals("action=EXECUTE", actionOf(out, "V2.0.0__pending"));
        assertEquals("action=IGNORED", actionOf(out, "V3.0.0__ignored"));
        assertEquals("action=EXECUTE", actionOf(out, "V5.0.0__highest"));
        assertTrue(out.contains("summary: execute=2 applied=1 failed=0 running=0 missing=0 "
                        + "outOfOrder=0 baseline=1 ignored=1 none=0"),
                out);
    }

    @Test
    void testPlanSqlEndToEndOnAMixedLedger() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of("/nop/cli/db-migration/e2e"));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        entryConfig.setSqlEscapeHatch("allow");
        PlanContextFactory contextFactory = new PlanContextFactory(entryConfig);
        DbMigrationModel applied = model("V1.0.0__applied");
        DbMigrationModel mixed = mixedModel("V2.0.0__pending");
        DbMigrationModel highest = model("V5.0.0__highest");
        contextFactory.migrations = List.of(applied, mixed, highest);
        PlanHarness harness = harness(new MigrationEngine(), contextFactory);

        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(null);
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        seed(store, "V1.0.0__applied", LedgerStates.SUCCEEDED, null);

        assertEquals(0, harness.commandLine.execute("db-migration", "plan", "--sql"), harness.err());

        String out = harness.out();
        assertTrue(out.contains("-- db-migration plan: querySpace=default dialect=h2"), out);
        assertTrue(out.contains("-- version V2.0.0__pending (VERSIONED) description=mixed"), out);
        assertTrue(out.contains("-- change c-create (createTable) order=0"), out);
        assertTrue(out.contains("-- change c-insert (insertData) order=1"), out);
        assertTrue(out.contains("-- change c-sql (sql) order=2"), out);
        assertTrue(out.contains("CREATE TABLE"), out);
        assertTrue(out.contains("INSERT INTO"), out);
        assertTrue(out.contains("SELECT 1"), out);
        assertTrue(out.indexOf("-- version V2.0.0__pending")
                        < out.indexOf("-- change c-create")
                        && out.indexOf("-- change c-create") < out.indexOf("-- change c-insert")
                        && out.indexOf("-- change c-insert") < out.indexOf("-- change c-sql"),
                "the statements are printed in execution order: " + out);
        assertTrue(out.indexOf("-- version V2.0.0__pending") < out.indexOf("-- version V5.0.0__highest"),
                "the migrations are printed in version order: " + out);
        assertFalse(out.contains("-- version V1.0.0__applied"),
                "an applied migration is summarised, not rendered: " + out);
    }

    private static String actionOf(String output, String version) {
        for (String line : output.split("\n")) {
            if (line.contains(version)) {
                for (String token : line.split(" ")) {
                    if (token.startsWith("action=")) {
                        return token;
                    }
                }
            }
        }
        throw new AssertionError("no action for " + version + " in:\n" + output);
    }

    // ------------------------------------------------------------------
    // result construction
    // ------------------------------------------------------------------

    private static MigrationPlanEntry entry(String version, MigrationInfoState state,
                                            io.nop.db.migration.core.MigrationPlanAction action,
                                            MigrationPlanReason reason, boolean selected,
                                            boolean executable) {
        return new MigrationPlanEntry(version, MigrationInfoEntry.Type.VERSIONED, state, null,
                false, List.of(), action, reason, selected, executable, false,
                "migration " + version, null, null, null, null, null, null,
                List.of(), List.of(), List.of());
    }

    private static MigrationPlanResult planResult(List<MigrationPlanEntry> entries) {
        return planResult(entries, validation(null));
    }

    private static MigrationPlanResult planResult(List<MigrationPlanEntry> entries,
                                                  MigrationValidationResult validation) {
        return new MigrationPlanResult("default", entries,
                MigrationPlanSummary.of(entries, validation.getOutOfOrderPolicy()), validation);
    }

    private static MigrationPlanResult planResultWithSql() {
        io.nop.db.migration.api.DdlStatement ddl = new io.nop.db.migration.api.DdlStatement(
                "c-create", "V1.0.0__create", 0, io.nop.db.migration.api.DdlKind.CREATE_TABLE,
                null, "CREATE TABLE t_sql (id INT)", List.of());
        io.nop.db.migration.core.MigrationChangePlan change =
                new io.nop.db.migration.core.MigrationChangePlan("c-create", "createTable", 0,
                        io.nop.db.migration.api.ReplayClass.GUARDED,
                        io.nop.db.migration.api.Atomicity.SINGLE_STATEMENT,
                        io.nop.db.migration.api.Reversibility.EXACT,
                        io.nop.db.migration.core.MigrationGuardPlan.none(), null,
                        List.of(io.nop.db.migration.core.MigrationRiskFlag.NONE), true, null,
                        List.of(io.nop.db.migration.core.MigrationPreviewStatement.of(ddl,
                                "V1.0.0__create", 0)));
        MigrationPlanEntry entry = new MigrationPlanEntry("V1.0.0__create",
                MigrationInfoEntry.Type.VERSIONED, MigrationInfoState.PENDING, null, false,
                List.of(), io.nop.db.migration.core.MigrationPlanAction.EXECUTE,
                MigrationPlanReason.PENDING, true, true, false, "create",
                null, null, null, null, null, null, List.of(), List.of(), List.of(change));
        MigrationPlanResult textResult = planResult(List.of(entry));
        return new MigrationPlanResult("default", "h2", textResult.getEntries(),
                textResult.getSummary(), textResult.getValidation(), List.of());
    }

    private static MigrationValidationResult validation(MigrationProblemCode code) {
        List<MigrationProblem> problems = new ArrayList<>();
        if (code != null) {
            problems.add(new MigrationProblem(code, MigrationProblem.Severity.ERROR, null,
                    code.getMessage(), "constructed", MigrationProblem.Source.LEDGER, List.of()));
        }
        return new MigrationValidationResult("default", problems, MigrationOutOfOrderPolicy.DEFAULT);
    }

    // ------------------------------------------------------------------
    // harness
    // ------------------------------------------------------------------

    private MigrationContextFactory recordingFactory() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        return new RecordingContextFactory(entryConfig);
    }

    private PlanHarness harness(IMigrationEngine engine, MigrationContextFactory contextFactory) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationPlanCommand plan = new CliDbMigrationPlanCommand();
        plan.setMigrationEngine(engine);
        plan.setContextFactory(contextFactory);
        plan.setJdbcTemplate(jdbcTemplate);
        plan.setOut(out);
        plan.setErr(err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationPlanCommand.class, plan);

        return new PlanHarness(new CommandLine(new MainCommand(), factory), outBytes, errBytes);
    }

    static final class PlanHarness {
        final CommandLine commandLine;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        PlanHarness(CommandLine commandLine, ByteArrayOutputStream outBytes,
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

    static class PlanContextFactory extends MigrationContextFactory {
        List<DbMigrationModel> migrations;

        PlanContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            MigrationContext context = super.create(querySpace, jdbcTemplate);
            if (migrations != null) {
                context.setMigrations(new ArrayList<>(migrations));
            }
            return context;
        }
    }

    static final class RecordingContextFactory extends PlanContextFactory {
        final List<String> created = new ArrayList<>();

        RecordingContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            created.add(querySpace);
            MigrationContext context = new MigrationContext();
            context.setQuerySpace(querySpace);
            context.setJdbcTemplate(jdbcTemplate);
            return context;
        }
    }

    private void seed(MigrationLedgerStore store, String version, String state, Boolean baseline) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType("VERSIONED");
        row.setBaseline(baseline);
        row.setInstalledBy("cli-test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    private DbMigrationModel model(String version) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName("t_" + version.replaceAll("[^A-Za-z0-9]", "_"));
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

    private DbMigrationModel mixedModel(String version) {
        CreateTableChange create = new CreateTableChange();
        create.setId("c-create");
        create.setType("createTable");
        create.setName("t_e2e");
        ColumnDefinition id = new ColumnDefinition();
        id.setName("id");
        id.setType(StdSqlType.INTEGER);
        id.setPrimaryKey(true);
        id.setNullable(false);
        create.setColumns(new ArrayList<>(List.of(id)));

        io.nop.db.migration.model.InsertColumnModel column =
                new io.nop.db.migration.model.InsertColumnModel();
        column.setName("id");
        column.setValue("1");
        io.nop.db.migration.model.InsertDataChange insert =
                new io.nop.db.migration.model.InsertDataChange();
        insert.setId("c-insert");
        insert.setType("insertData");
        insert.setTableName("t_e2e");
        insert.setColumns(new ArrayList<>(List.of(column)));

        io.nop.db.migration.model.SqlChange sql = new io.nop.db.migration.model.SqlChange();
        sql.setId("c-sql");
        sql.setType("sql");
        sql.setBody("SELECT 1");
        sql.setSplitStatements(false);

        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("mixed");
        migration.setChangeset(new ArrayList<>(List.of(create, insert, sql)));
        return migration;
    }
}
