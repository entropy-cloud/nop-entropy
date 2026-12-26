/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.UpdateColumnModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_KEYWORD;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATEMENT_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code --sql} statement preview (plan D3/D9): the ordered preview model, the exact
 * text format, the no-rewrite rule, the explicit markers of non-previewable items, and the
 * on-demand rendering of {@code plan --sql} (only executable entries, per-migration render
 * failure isolation, same renderer factory as execution).
 */
class TestMigrationSqlPreview extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationContext context;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        context = context();
    }

    // ------------------------------------------------------------------
    // the exact text format
    // ------------------------------------------------------------------

    @Test
    void testHeaderContainsDialectAndQuerySpace() {
        context.setSqlPreview(true);

        String text = engine.plan(context).toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertEquals("-- db-migration plan: querySpace=default dialect=h2", firstLine(text));
        assertTrue(text.contains("-- summary: execute=0 applied=0 failed=0 running=0 missing=0 "
                + "outOfOrder=0 baseline=0 ignored=0 none=0 blocked=0 attention=0 changes=0 "
                + "statements=0 rendered=true"), text);
    }

    @Test
    void testEscapeHatchBlockIsTheExactFormat() {
        DbMigrationModel migration = migration("V1.0.0__escape", "escape hatch");
        migration.setChangeset(changes(sql("c-sql", "SELECT 1", false)));

        String text = planSql(migration);

        String expected = "-- db-migration plan: querySpace=default dialect=h2\n"
                + "-- version V1.0.0__escape (VERSIONED) description=escape hatch\n"
                + "-- change c-sql (sql) order=0 replayClass=MANUAL atomicity=MULTI_STATEMENT "
                + "reversibility=IMPOSSIBLE\n"
                + "-- guard: NONE\n"
                + "-- inverse: IMPOSSIBLE: the sql change declares no inverse\n"
                + "-- risk: UNSAFE_SQL,MULTI_STATEMENT,MANUAL\n"
                + "-- escape-hatch: source=SQL unsafe=true multiStatement=false\n"
                + "SELECT 1\n"
                + "\n"
                + "-- summary: execute=1 applied=0 failed=0 running=0 missing=0 outOfOrder=0 "
                + "baseline=0 ignored=0 none=0 blocked=0 attention=0 changes=1 statements=1 "
                + "rendered=true\n";
        assertEquals(expected, text);
    }

    @Test
    void testEveryStatementKindHasAFormattingAssertion() {
        DbMigrationModel migration = migration("V1.0.0__kinds", "all kinds");
        migration.setChangeset(changes(
                createTable("c-create", "t_user"),
                insertData("c-insert", "t_user"),
                sql("c-sql", "SELECT 1", false)));

        MigrationPlanResult result = planSqlResult(migration);

        // DDL
        MigrationPreviewStatement ddl = statementOf(result, "c-create", 0);
        assertEquals(MigrationStatementKind.DDL, ddl.getKind());
        assertEquals(DdlKind.CREATE_TABLE, ddl.getDdlKind());
        assertTrue(ddl.isExecutable());
        // DML
        MigrationPreviewStatement dml = statementOf(result, "c-insert", 0);
        assertEquals(MigrationStatementKind.DML, dml.getKind());
        assertEquals(List.of(), dml.getParams(),
                "the live insert handler renders literals; parameter binding is covered below");
        assertFalse(dml.isUnsafeLegacyWhere());
        // ESCAPE_HATCH
        MigrationPreviewStatement escape = statementOf(result, "c-sql", 0);
        assertEquals(MigrationStatementKind.ESCAPE_HATCH, escape.getKind());
        assertEquals(EscapeHatchSource.SQL, escape.getSource());
        assertTrue(escape.isUnsafe());
        // WI18 Phase 6: EqlStatement has a real producer (EqlHandler + EqlCompiler) and the
        // preview-level executability semantics are flipped: an EQL statement is executable.
        MigrationPreviewStatement eql = MigrationPreviewStatement.of(
                new EqlStatement("update t set a = ?", List.of(1)), "V9.0.0__eql", 0);
        assertEquals(MigrationStatementKind.EQL, eql.getKind());
        assertTrue(eql.isExecutable(), "the EQL statement is executable through the ORM runtime");
        assertNull(eql.getNote(), "the retired EQL not-executable marker is gone");
        assertTrue(eql.isPreviewable(), "the EQL SQL is still shown");

        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);
        // the EQL statement is constructed (not part of `result`); its SQL formatting
        // is asserted by testEqlStatementIsRenderedButMarkedNotExecutable
        for (MigrationPreviewStatement statement : List.of(ddl, dml, escape)) {
            assertTrue(text.contains(statement.getSql())
                            || !statement.isPreviewable(),
                    "every kind's SQL is printed verbatim: " + statement);
        }
        assertTrue(text.contains("-- change c-create (createTable) order=0"), text);
        assertTrue(text.contains("-- change c-insert (insertData) order=1"), text);
        assertTrue(text.contains("-- change c-sql (sql) order=2"), text);
        // the metadata lines are present and the blocks are printed in execution order
        int create = text.indexOf("-- change c-create");
        int insert = text.indexOf("-- change c-insert");
        int sql = text.indexOf("-- change c-sql");
        assertTrue(create < insert && insert < sql, "changes are printed in execution order");
        int guard = text.indexOf("-- guard: EXISTS", create);
        assertTrue(guard > create && guard < insert,
                "a DDL change declares its guard before its change: " + text);
    }

    @Test
    void testEqlStatementIsRenderedAndExecutable() {
        MigrationChangePlan eqlChange = new MigrationChangePlan("c-eql", "eql", 0,
                ReplayClass.NON_REPLAYABLE, Atomicity.SINGLE_STATEMENT, Reversibility.IMPOSSIBLE,
                MigrationGuardPlan.none(), null, List.of(MigrationRiskFlag.NONE),
                true, null, List.of(MigrationPreviewStatement.of(
                new EqlStatement("update t set a = ?", List.of(1)), "V1.0.0__eql", 0)));
        MigrationPlanEntry entry = entry("V1.0.0__eql", "eql migration", List.of(eqlChange));
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(entry),
                MigrationPlanSummary.of(List.of(entry), MigrationOutOfOrderPolicy.DEFAULT, true),
                null, List.of());

        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(text.contains("update t set a = ?\n-- params: [1]\n"), text);
        assertFalse(text.contains("EQL execution is not available"),
                "the retired EQL not-executable marker never renders");
    }

    // ------------------------------------------------------------------
    // no rewrite, parameters, determinism
    // ------------------------------------------------------------------

    @Test
    void testSqlTextIsNotRewritten() {
        DbMigrationModel migration = migration("V1.0.0__verbatim", "verbatim");
        migration.setChangeset(changes(sql("c-sql", "SELECT 1", false)));

        MigrationPlanResult result = planSqlResult(migration);
        MigrationPreviewStatement statement = statementOf(result, "c-sql", 0);
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(text.contains("\nSELECT 1\n"), "no terminator is added: " + text);
        assertEquals("SELECT 1", statement.getSql());
        assertFalse(text.contains("SELECT 1;"), "no semicolon is added: " + text);

        // a payload that already ends with a semicolon keeps it unchanged
        DbMigrationModel terminated = migration("V1.0.0__terminated", "terminated");
        terminated.setChangeset(changes(sql("c-terminated", "SELECT 2;", false)));
        String terminatedText = planSqlResult(terminated).toSqlText(MigrationSqlPreview.MODE_PLAN);
        assertTrue(terminatedText.contains("\nSELECT 2;\n"), terminatedText);
    }

    @Test
    void testParametersAreTheOrderedJsonArrayAndEmptyParamsOmitTheLine() {
        // no live handler emits bound parameters yet (the insert handler inlines literals),
        // so the parameter line is pinned on constructed DDL/DML statements
        MigrationPreviewStatement dml = MigrationPreviewStatement.of(
                new io.nop.db.migration.api.DmlStatement("INSERT INTO t (a, b) VALUES (?, ?)",
                        List.of("x", 1), "c-param", false), "V1.0.0__params", 0);
        MigrationChangePlan change = new MigrationChangePlan("c-param", "insertData", 0,
                ReplayClass.NON_REPLAYABLE, Atomicity.SINGLE_STATEMENT, Reversibility.CONDITIONAL,
                MigrationGuardPlan.none(), null, List.of(MigrationRiskFlag.NON_REPLAYABLE),
                true, null, List.of(dml));
        MigrationPlanEntry entry = entry("V1.0.0__params", "params", List.of(change));
        MigrationPlanResult result = new MigrationPlanResult(QS, "h2", List.of(entry),
                MigrationPlanSummary.of(List.of(entry), MigrationOutOfOrderPolicy.DEFAULT, true),
                null, List.of());

        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        String paramsLine = lineStartingWith(text, "-- params: ");
        assertNotNull(paramsLine, text);
        assertEquals("-- params: [\"x\",1]", paramsLine,
                "the parameter array is JSON and keeps the statement order");
        assertEquals(io.nop.core.lang.json.JsonTool.parse(paramsLine.substring("-- params: ".length())),
                List.of("x", 1), "the parameter line is JSON parseable");

        DbMigrationModel ddlOnly = migration("V1.0.1__ddl", "ddl");
        ddlOnly.setChangeset(changes(createTable("c-create", "t_ddl")));
        String ddlText = planSqlResult(ddlOnly).toSqlText(MigrationSqlPreview.MODE_PLAN);
        assertNull(lineStartingWith(ddlText, "-- params: "),
                "an empty parameter list prints no parameter line: " + ddlText);
    }

    @Test
    void testPreviewIsDeterministic() {
        DbMigrationModel migration = migration("V1.0.0__det", "deterministic");
        migration.setChangeset(changes(createTable("c-create", "t_det"),
                insertData("c-insert", "t_det"), sql("c-sql", "SELECT 1", false)));

        String first = planSql(migration);
        String second = planSql(migration);

        assertEquals(first, second, "the SQL text and the parameter order are byte equal");
    }

    @Test
    void testLegacyWhereIsMarkedInThePreview() {
        DbMigrationModel migration = migration("V1.0.0__legacy", "legacy where");
        UpdateDataChange change = new UpdateDataChange();
        change.setId("c-update");
        change.setType("updateData");
        change.setTableName("t_user");
        UpdateColumnModel column = new UpdateColumnModel();
        column.setName("name");
        column.setValue("admin");
        change.setColumns(new ArrayList<>(List.of(column)));
        change.setWhere("id = 1");
        migration.setChangeset(changes(change));
        context = context(migration);
        context.setParseMode(MigrationParseMode.LEGACY);
        context.setSqlPreview(true);

        MigrationPlanResult result = engine.plan(context);
        MigrationChangePlan planned = result.getEntry("V1.0.0__legacy").getChanges().get(0);
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(planned.isPreviewable());
        assertTrue(planned.getStatements().get(0).isUnsafeLegacyWhere(),
                "the statement keeps the legacy predicate marker");
        assertTrue(text.contains("-- risk: LEGACY_WHERE"), text);
        assertTrue(text.contains("UPDATE "), text);
    }

    // ------------------------------------------------------------------
    // escape hatch shapes
    // ------------------------------------------------------------------

    @Test
    void testMultiStatementEscapeHatchIsPreservedAndEveryStatementChecked() {
        DbMigrationModel migration = migration("V1.0.0__multi", "multi");
        migration.setChangeset(changes(sql("c-multi", "SELECT 1; SELECT 2", true)));

        MigrationPlanResult result = planSqlResult(migration);
        MigrationPreviewStatement statement = statementOf(result, "c-multi", 0);
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(statement.isMultiStatement());
        assertEquals("SELECT 1; SELECT 2", statement.getSql(), "the preview never splits the payload");
        assertTrue(text.contains("-- escape-hatch: source=SQL unsafe=true multiStatement=true\n"
                + "SELECT 1; SELECT 2\n"), text);
        assertFalse(text.contains("\nSELECT 2\n"), "the payload is not split into two blocks: " + text);

        // every statement the execution side would run is checked by D13
        DbMigrationModel rejected = migration("V1.0.1__multi_bad", "multi bad");
        rejected.setChangeset(changes(sql("c-multi-bad", "SELECT 1; COMMIT", true)));
        MigrationPlanResult rejectedResult = planSqlResult(rejected);
        assertTrue(rejectedResult.hasPreviewProblems());
        assertEquals(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT.getErrorCode(),
                rejectedResult.getPreviewProblems().get(0).getErrorCode());
        assertTrue(rejectedResult.toSqlText(MigrationSqlPreview.MODE_PLAN)
                .contains("-- NOT PREVIEWABLE: render failed:"), "the failure is explicit");
    }

    @Test
    void testForbiddenEscapeHatchStaysATypedRejection() {
        // the forbid policy is the default: the preview must not widen it
        DbMigrationModel migration = migration("V1.0.0__forbidden", "forbidden");
        migration.setChangeset(changes(sql("c-forbidden", "SELECT 1", false)));
        context = context(migration);
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.FORBID);
        context.setSqlPreview(true);

        MigrationPlanResult result = engine.plan(context);

        assertTrue(result.hasPreviewProblems());
        assertEquals(ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN.getErrorCode(),
                result.getPreviewProblems().get(0).getErrorCode());
        assertTrue(result.toSqlText(MigrationSqlPreview.MODE_PLAN)
                .contains("-- NOT PREVIEWABLE: render failed:"), result.toSqlText(MigrationSqlPreview.MODE_PLAN));
    }

    @Test
    void testCustomChangeIsExplicitlyNotPreviewable() {
        DbMigrationModel migration = migration("V1.0.0__custom", "custom");
        io.nop.db.migration.model.CustomChange custom = new io.nop.db.migration.model.CustomChange();
        custom.setId("c-custom");
        custom.setType("customChange");
        migration.setChangeset(changes(custom));

        MigrationPlanResult result = planSqlResult(migration);
        MigrationChangePlan change = result.getEntry("V1.0.0__custom").getChanges().get(0);

        assertFalse(change.isPreviewable());
        assertNotNull(change.getNote());
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);
        assertTrue(text.contains("-- change c-custom (customChange) order=0"), text);
        assertTrue(text.contains("-- NOT PREVIEWABLE: customChange runs XPL: no SQL preview\n"), text);
        assertFalse(result.hasPreviewProblems(), "a declared non-previewable change is not a failure");
    }

    @Test
    void testExecutionOnlyProbeIsExplicitlyNotPreviewable() {
        engine.registerExecutor("probeType", (change, ctx, dialect) -> {
        });
        DbMigrationModel migration = migration("V1.0.0__probe", "probe");
        CustomChange probe = new CustomChange();
        probe.setId("c-probe");
        probe.setType("probeType");
        migration.setChangeset(changes(probe));

        MigrationPlanResult result = planSqlResult(migration);
        MigrationChangePlan change = result.getEntry("V1.0.0__probe").getChanges().get(0);
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertFalse(change.isPreviewable());
        assertTrue(text.contains("-- change c-probe (probeType) order=0"), text);
        assertTrue(text.contains("-- NOT PREVIEWABLE: execution-only probe: no statement model\n"), text);
    }

    // ------------------------------------------------------------------
    // plan --sql selection and summaries
    // ------------------------------------------------------------------

    @Test
    void testPlanSqlRendersOnlyExecutableEntries() {
        bootstrapLedger();
        DbMigrationModel applied = migration("V1.0.0__applied", "applied");
        seedApplied("V1.0.0__applied", applied);
        DbMigrationModel pending = migration("V2.0.0__pending", "pending");
        DbMigrationModel outOfOrder = migration("V0.5.0__out_of_order", "ooo");
        context = context(applied, pending, outOfOrder);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        context.setSqlPreview(true);

        String text = engine.plan(context).toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(text.contains("-- skipped(out-of-order): version=V0.5.0__out_of_order "
                + "reason=OUT_OF_ORDER_IGNORE"), text);
        assertFalse(text.contains("-- version V1.0.0__applied"), "applied entries are summarised: " + text);
        assertTrue(text.contains("-- version V2.0.0__pending (VERSIONED) description=pending"), text);
        assertTrue(text.contains("-- summary: execute="), text);
        assertEquals(1, countOccurrences(text, "-- version "), text);
    }

    @Test
    void testBlockedExecutableEntryIsExplicit() {
        bootstrapLedger();
        DbMigrationModel applied = migration("V2.0.0__applied", "applied");
        seedApplied("V2.0.0__applied", applied);
        DbMigrationModel lower = migration("V1.0.0__lower", "lower");
        context = context(lower, applied);
        context.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.FAIL);
        context.setSqlPreview(true);

        String text = engine.plan(context).toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(text.contains("-- blocked: version=V1.0.0__lower reason=OUT_OF_ORDER_FAIL"), text);
        assertFalse(text.contains("-- version V1.0.0__lower"), "a blocked entry renders no SQL: " + text);
    }

    @Test
    void testLedgerSchemaMismatchRendersNoSql() {
        bootstrapLedger();
        executeSql("ALTER TABLE nop_db_migration_history ADD COLUMN extra_col VARCHAR(10)");
        DbMigrationModel pending = migration("V1.0.0__pending", "pending");
        context = context(pending);
        context.setSqlPreview(true);

        MigrationPlanResult result = engine.plan(context);
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertFalse(result.getValidation().getProblems(
                MigrationProblemCode.LEDGER_SCHEMA_MISMATCH).isEmpty());
        assertFalse(text.contains("-- version V1.0.0__pending"), text);
        assertFalse(text.contains("CREATE TABLE"), "a mismatched ledger renders no SQL: " + text);
    }

    @Test
    void testRenderFailureStopsOneMigrationAndOthersContinue() {
        DbMigrationModel broken = migration("V1.0.0__broken", "broken");
        broken.setChangeset(changes(
                eql("c-eql"),
                createTable("c-after-eql", "t_after_eql")));
        DbMigrationModel healthy = migration("V2.0.0__healthy", "healthy");
        healthy.setChangeset(changes(createTable("c-healthy", "t_healthy")));
        context = context(broken, healthy);
        context.setSqlPreview(true);

        MigrationPlanResult result = engine.plan(context);
        String text = result.toSqlText(MigrationSqlPreview.MODE_PLAN);

        assertTrue(result.hasPreviewProblems(), "the render failure is recorded");
        assertEquals("V1.0.0__broken", result.getPreviewProblems().get(0).getVersion());
        assertTrue(text.contains("-- NOT PREVIEWABLE: render failed:"), text);
        assertTrue(text.contains("-- NOT PREVIEWABLE: not rendered: an earlier change of this "
                + "migration failed"), "the rest of the migration is explicitly stopped: " + text);
        assertFalse(text.contains("t_after_eql"), "no SQL of the stopped migration: " + text);
        assertTrue(text.contains("-- version V2.0.0__healthy"), "the other migration continues: " + text);
        assertTrue(text.contains("CREATE TABLE"), text);
    }

    @Test
    void testSummaryCountsStatementsAndRendered() {
        DbMigrationModel migration = migration("V1.0.0__summary", "summary");
        migration.setChangeset(changes(createTable("c-create", "t_summary"),
                sql("c-sql", "SELECT 1", false)));

        MigrationPlanResult result = planSqlResult(migration);

        assertTrue(result.getSummary().isRendered());
        assertEquals(2, result.getSummary().getStatements());
        assertEquals(2, result.getSummary().getChanges());
    }

    // ------------------------------------------------------------------
    // statement sequence equals the renderer output
    // ------------------------------------------------------------------

    @Test
    void testPlanSqlStatementsEqualRendererOutput() {
        DbMigrationModel migration = migration("V1.0.0__equal", "equal");
        migration.setChangeset(changes(createTable("c-create", "t_equal"),
                insertData("c-insert", "t_equal"), sql("c-sql", "SELECT 1", false)));
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);

        MigrationPlanResult result = planSqlResult(migration);

        List<MigrationPreviewStatement> planned = new ArrayList<>();
        for (MigrationChangePlan change : result.getEntry("V1.0.0__equal").getChanges()) {
            planned.addAll(change.getStatements());
        }
        List<MigrationStatement> rendered = new ArrayList<>();
        List<Integer> orders = new ArrayList<>();
        for (int i = 0; i < migration.getChangeset().size(); i++) {
            List<MigrationStatement> statements = renderer.render(
                    migration.getChangeset().get(i), "V1.0.0__equal", i);
            for (int j = 0; j < statements.size(); j++) {
                orders.add(i);
            }
            rendered.addAll(statements);
        }
        assertEquals(rendered.size(), planned.size());
        for (int i = 0; i < rendered.size(); i++) {
            MigrationStatement statement = rendered.get(i);
            MigrationPreviewStatement preview = planned.get(i);
            assertEquals(statement.getKind(), preview.getKind(), "kind at " + i);
            assertEquals(statementSql(statement), preview.getSql(), "sql at " + i);
            assertEquals(statementParams(statement), preview.getParams(), "params at " + i);
            assertEquals(orders.get(i), preview.getChangeOrder(), "order at " + i);
        }
    }

    @Test
    void testExecutionSeamCapturesTheSameRendererOutput() {
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
        List<MigrationStatement> statements = new ArrayList<>();
        statements.addAll(renderer.render(createTable("c-create", "t_seam2",
                "id", "name"), "V1.0.0__seam", 0));
        statements.addAll(renderer.render(insertData("c-insert", "t_seam2"), "V1.0.0__seam", 1));
        statements.addAll(renderer.render(sql("c-sql", "INSERT INTO t_seam2 (id, name) VALUES (2, 'b')", false),
                "V1.0.0__seam", 2));
        List<String> executed = new ArrayList<>();
        context.setJdbcTemplate(recordingJdbcTemplate(executed));

        new io.nop.db.migration.executor.MigrationStatementExecutor().executeAll(statements, context);

        List<String> rendered = new ArrayList<>();
        for (MigrationStatement statement : statements) {
            rendered.add(statementSql(statement));
        }
        assertEquals(rendered, executed,
                "the execution seam executes exactly the rendered statements (A9)");
    }

    @Test
    void testPlanSqlUsesTheSameRendererFactoryAsExecution() {
        RecordingEngine recordingEngine = new RecordingEngine();
        DbMigrationModel migration = migration("V1.0.0__factory", "factory");
        migration.setChangeset(changes(createTable("c-V1.0.0__factory", "t_factory")));
        MigrationContext planContext = context(migration);
        planContext.setSqlPreview(true);

        recordingEngine.plan(planContext);

        assertFalse(recordingEngine.renderers.isEmpty(),
                "plan --sql obtains its renderer from the command factory");
        assertTrue(recordingEngine.renderers.get(recordingEngine.renderers.size() - 1)
                .renderedChangeIds.contains("c-V1.0.0__factory"), "the factory renderer did the render");

        recordingEngine.renderers.clear();
        recordingEngine.migrate(context(migration));

        assertFalse(recordingEngine.renderers.isEmpty(),
                "the execution path obtains its renderer from the same factory");
        boolean executed = false;
        for (RecordingRenderer renderer : recordingEngine.renderers) {
            executed |= renderer.renderedChangeIds.contains("c-V1.0.0__factory");
        }
        assertTrue(executed, "the execution renderer is a factory instance too");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext ctx = new MigrationContext();
        ctx.setJdbcTemplate(jdbcTemplate);
        ctx.setDialect(dialect);
        ctx.setQuerySpace(QS);
        ctx.setInstalledBy("test-user");
        ctx.setMigrationPaths(new ArrayList<>());
        ctx.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        ctx.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return ctx;
    }

    private String planSql(DbMigrationModel... migrations) {
        return planSqlResult(migrations).toSqlText(MigrationSqlPreview.MODE_PLAN);
    }

    private MigrationPlanResult planSqlResult(DbMigrationModel... migrations) {
        context = context(migrations);
        context.setSqlPreview(true);
        return engine.plan(context);
    }

    private static MigrationPreviewStatement statementOf(MigrationPlanResult result, String changeId,
                                                         int index) {
        for (MigrationPlanEntry entry : result.getEntries()) {
            for (MigrationChangePlan change : entry.getChanges()) {
                if (changeId.equals(change.getChangeId())) {
                    return change.getStatements().get(index);
                }
            }
        }
        throw new AssertionError("no statement for change " + changeId);
    }

    private static String statementSql(MigrationStatement statement) {
        switch (statement.getKind()) {
            case DDL:
                return ((io.nop.db.migration.api.DdlStatement) statement).getSql();
            case DML:
                return ((io.nop.db.migration.api.DmlStatement) statement).getSql();
            case EQL:
                return ((EqlStatement) statement).getSql();
            case ESCAPE_HATCH:
                return ((io.nop.db.migration.api.EscapeHatchStatement) statement).getPayload();
            default:
                throw new IllegalStateException();
        }
    }

    private static List<Object> statementParams(MigrationStatement statement) {
        switch (statement.getKind()) {
            case DDL:
                return ((io.nop.db.migration.api.DdlStatement) statement).getParams();
            case DML:
                return ((io.nop.db.migration.api.DmlStatement) statement).getParams();
            case EQL:
                return ((EqlStatement) statement).getParams();
            case ESCAPE_HATCH:
            default:
                return List.of();
        }
    }

    private static MigrationPlanEntry entry(String version, String description,
                                            List<MigrationChangePlan> changes) {
        return new MigrationPlanEntry(version, MigrationInfoEntry.Type.VERSIONED,
                MigrationInfoState.PENDING, null, false, List.of(), MigrationPlanAction.EXECUTE,
                MigrationPlanReason.PENDING, true, true, false, description, null, null,
                null, null, null, null, List.of(), List.of(), changes);
    }

    private DbMigrationModel migration(String version, String description) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription(description);
        return migration;
    }

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
    }

    private static CreateTableChange createTable(String id, String table, String... columnNames) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(table);
        List<String> names = columnNames.length == 0 ? List.of("id") : List.of(columnNames);
        List<ColumnDefinition> columns = new ArrayList<>();
        for (String name : names) {
            ColumnDefinition column = new ColumnDefinition();
            column.setName(name);
            column.setType(StdSqlType.VARCHAR);
            column.setSize(36);
            column.setPrimaryKey("id".equals(name));
            column.setNullable(false);
            columns.add(column);
        }
        change.setColumns(columns);
        return change;
    }

    private static InsertDataChange insertData(String id, String table) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(table);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValue("admin");
        InsertColumnModel name = new InsertColumnModel();
        name.setName("name");
        name.setValue("管理员");
        change.setColumns(new ArrayList<>(List.of(column, name)));
        return change;
    }

    private static SqlChange sql(String id, String body, boolean split) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setSplitStatements(split);
        return change;
    }

    private static io.nop.db.migration.model.EqlChange eql(String id) {
        io.nop.db.migration.model.EqlChange change = new io.nop.db.migration.model.EqlChange();
        change.setId(id);
        change.setType("eql");
        change.setBody("update t set a = 1");
        return change;
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private void seedApplied(String version, DbMigrationModel migration) {
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, QS);
        io.nop.db.migration.entity.NopDbMigrationHistory row =
                store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(io.nop.db.migration.ledger.LedgerStates.SUCCEEDED);
        row.setAttempt(0);
        row.setAttemptKind(io.nop.db.migration.ledger.LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType("VERSIONED");
        row.setChecksum(io.nop.db.migration.ledger.MigrationChecksumAlgorithms.checksum(
                io.nop.db.migration.ledger.MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(io.nop.db.migration.ledger.MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(java.time.LocalDateTime.now());
        row.setCreateTime(java.time.LocalDateTime.now());
        row.setUpdateTime(java.time.LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    private io.nop.dao.jdbc.IJdbcTemplate recordingJdbcTemplate(List<String> executed) {
        return (io.nop.dao.jdbc.IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
                io.nop.dao.jdbc.IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{io.nop.dao.jdbc.IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate") && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        executed.add(((SQL) args[0]).getText());
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static String firstLine(String text) {
        int end = text.indexOf('\n');
        return end < 0 ? text : text.substring(0, end);
    }

    private static String lineStartingWith(String text, String prefix) {
        for (String line : text.split("\n")) {
            if (line.startsWith(prefix)) {
                return line;
            }
        }
        return null;
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    /** Engine whose renderer factory is recorded: there is no second renderer construction. */
    static final class RecordingEngine extends MigrationEngine {
        final List<RecordingRenderer> renderers = new ArrayList<>();

        @Override
        protected IMigrationRenderer newRenderer(MigrationContext context, IDialect dialect) {
            RecordingRenderer renderer = new RecordingRenderer(
                    super.newRenderer(context, dialect));
            renderers.add(renderer);
            return renderer;
        }
    }

    static final class RecordingRenderer implements IMigrationRenderer {
        final IMigrationRenderer delegate;
        final List<String> renderedChangeIds = new ArrayList<>();

        RecordingRenderer(IMigrationRenderer delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<MigrationStatement> render(DbChangeModel change, String version,
                                              int changeOrder) {
            renderedChangeIds.add(change == null ? null : change.getId());
            return delegate.render(change, version, changeOrder);
        }
    }
}
