/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.ScriptChange;
import io.nop.xlang.api.XLang;
import io.nop.xlang.api.XLangCompileTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI23 Phase 3 (D5): the {@code <script>} change is plan-reportable. The plan
 * JSON carries id / kind(=script escape hatch) / dry-run strategy / body full
 * text; the EscapeHatchStatement not-previewable semantics fails for script and
 * stays for the {@code customChange} (sql escape hatch) channel. The audit log
 * and ledger sentinel discipline is unchanged (covered by
 * {@code TestScriptExecution#testScriptFailureSentinelNeverEntersTheLogs}).
 */
class TestScriptPlanPreview extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String BODY_MARKER = "PREVIEW_BODY_MARKER_k38xz";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    // ------------------------------------------------------------------
    // plan command: the script entry is reportable with sourceLocation + strategy
    // ------------------------------------------------------------------

    @Test
    void testPlanReportsScriptEntryWithSourceLocationAndDryRunStrategy() {
        ScriptChange change = script("sc-plan", "context.getLabels().add('" + BODY_MARKER + "')");
        DbMigrationModel migration = migration("1.0.0", changes(change));

        MigrationContext context = context(migration);
        context.setSqlPreview(true);
        MigrationPlanResult plan = engine.plan(context);

        MigrationChangePlan changePlan = plan.getEntry("1.0.0").getChanges().get(0);
        assertTrue(changePlan.isPreviewable(),
                "D5: the script change is plan-reportable (not-previewable fails for script)");
        assertEquals("script", changePlan.getChangeType());

        assertEquals(1, changePlan.getStatements().size(), "the script statement is reported");
        MigrationPreviewStatement statement = changePlan.getStatements().get(0);
        assertEquals(EscapeHatchSource.SCRIPT, statement.getSource(), "kind = script channel");
        assertEquals("sc-plan", statement.getChangeId(), "the plan JSON carries the change id");
        // decision C: the plan reports the compiled body's source location,
        // never a NOT PREVIEWABLE marker
        assertNotNull(statement.getSourceLocation(), "the sourceLocation is reported");
        assertTrue(statement.getSourceLocation().contains("script-preview-test.xpl"),
                "the sourceLocation points at the script origin: " + statement.getSourceLocation());
        assertTrue(statement.getNote().contains("skips in dry-run"),
                "the dry-run strategy is reported: " + statement.getNote());

        // the fixed JSON shape of the change plan carries the same content
        Map<String, Object> changeJson = changePlan.toJsonMap();
        List<?> jsonStatements = (List<?>) changeJson.get("statements");
        assertEquals(1, jsonStatements.size());
        assertEquals(Boolean.TRUE, changeJson.get("previewable"));
        assertEquals(statement.getSourceLocation(),
                ((Map<?, ?>) jsonStatements.get(0)).get("sourceLocation"),
                "the sourceLocation is in the plan JSON");
    }

    // ------------------------------------------------------------------
    // dry-run skip: reported, never a NOT PREVIEWABLE marker
    // ------------------------------------------------------------------

    @Test
    void testDryRunSkipReportsTheScriptEntryWithBodyAndZeroWrites() {
        ScriptChange change = script("sc-skip", "context.getLabels().add('" + BODY_MARKER + "-SKIP')");
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = context(migration);
        context.setSqlPreview(true);

        MigrationPlanResult plan = engine.migrateDryRun(context);

        assertFalse(context.getLabels().contains(BODY_MARKER + "-SKIP"),
                "dryRun=skip executes nothing");
        MigrationChangePlan changePlan = plan.getEntry("1.0.0").getChanges().get(0);
        assertTrue(changePlan.isPreviewable(),
                "the skip is reported as a previewable script entry, not a NOT PREVIEWABLE marker");
        assertEquals("script skips in dry-run (dryRun=skip)", changePlan.getNote());
        assertEquals(1, changePlan.getStatements().size());
        assertNotNull(changePlan.getStatements().get(0).getSourceLocation(),
                "the sourceLocation is reported for the skipped script too");
        assertNull(store.loadHistory("1.0.0"), "the dry run writes no history row");
        assertTrue(store.loadChanges("1.0.0", 0).isEmpty());
    }

    // ------------------------------------------------------------------
    // dry-run execute: reported with isDryRun=true note, zero ledger writes
    // ------------------------------------------------------------------

    @Test
    void testDryRunExecuteReportsTheScriptEntryAndWritesNothing() {
        ScriptChange change = script("sc-exec", "context.getLabels().add('dry:' + isDryRun)");
        change.setDryRun(ScriptDryRun.EXECUTE);
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = context(migration);
        context.setSqlPreview(true);

        MigrationPlanResult plan = engine.migrateDryRun(context);

        assertEquals(List.of("dry:true"), context.getLabels(),
                "dryRun=execute runs the body with isDryRun=true");
        MigrationChangePlan changePlan = plan.getEntry("1.0.0").getChanges().get(0);
        assertTrue(changePlan.isPreviewable());
        assertEquals(1, changePlan.getStatements().size());
        MigrationPreviewStatement statement = changePlan.getStatements().get(0);
        assertTrue(statement.getNote().contains("executes in dry-run"),
                "the execute carve-out is visible in the plan: " + statement.getNote());
        assertNull(store.loadHistory("1.0.0"), "the dry run writes no ledger row");
        assertTrue(store.loadChanges("1.0.0", 0).isEmpty());
    }

    // ------------------------------------------------------------------
    // negative: customChange keeps the not-previewable semantics
    // ------------------------------------------------------------------

    @Test
    void testCustomChangeStaysNotPreviewableWhileScriptIsReportable() {
        io.nop.db.migration.model.CustomChange custom = new io.nop.db.migration.model.CustomChange();
        custom.setId("c-custom");
        custom.setType("customChange");
        ScriptChange change = script("sc-plan-neg", "context.getLabels().add('" + BODY_MARKER + "')");
        DbMigrationModel migration = migration("1.0.0", changes(custom, change));

        MigrationContext context = context(migration);
        context.setSqlPreview(true);
        MigrationPlanResult plan = engine.plan(context);

        List<MigrationChangePlan> changes = plan.getEntry("1.0.0").getChanges();
        MigrationChangePlan customPlan = changes.get(0);
        assertFalse(customPlan.isPreviewable(),
                "D5: the not-previewable semantics stays for the customChange (sql escape hatch) channel");
        assertEquals("customChange runs XPL: no SQL preview", customPlan.getNote());
        assertTrue(customPlan.getStatements().isEmpty(),
                "a customChange never renders statements into the plan");

        MigrationChangePlan scriptPlan = changes.get(1);
        assertTrue(scriptPlan.isPreviewable(), "the script channel of the same plan is reportable");
        assertEquals(1, scriptPlan.getStatements().size());
    }

    // ------------------------------------------------------------------
    // statement level: the script statement carries the compiled source
    // location; customChange carries none
    // ------------------------------------------------------------------

    @Test
    void testStatementLevelPreviewabilitySplit() {
        ScriptChange change = script("sc-stmt", "context.getLabels().add('" + BODY_MARKER + "')");
        MigrationStatement scriptStatement = render(change, "sc-stmt").getStatements().get(0);
        assertEquals(MigrationStatementKind.ESCAPE_HATCH, scriptStatement.getKind());
        EscapeHatchStatement escape = (EscapeHatchStatement) scriptStatement;
        // decision C: expression bodies keep no source text; the plan reports
        // the compiled body's sourceLocation instead
        assertNull(escape.getPayload(),
                "an expression-form script body keeps no source text in the payload");
        io.nop.api.core.util.ISourceLocationGetter located =
                (io.nop.api.core.util.ISourceLocationGetter) change.getBody();
        assertNotNull(located.getLocation(), "the compiled body is a located executable");

        io.nop.db.migration.model.CustomChange custom = new io.nop.db.migration.model.CustomChange();
        custom.setId("c-custom");
        custom.setType("customChange");
        MigrationStatement customStatement = render(custom, "c-custom").getStatements().get(0);
        EscapeHatchStatement customEscape = (EscapeHatchStatement) customStatement;
        assertNull(customEscape.getPayload(),
                "the customChange statement carries no text (not previewable)");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private RenderOutcome render(DbChangeModel change, String changeId) {
        MigrationContext context = context();
        MigrationRenderContext renderContext =
                new MigrationRenderContext(context, dialect, "1.0.0", changeId, 0, "", null);
        IMigrationChangeHandler handler = engine.getHandlerRegistry().get(change.getType());
        return handler.render(change, renderContext);
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        context.setAllowExisting(true);
        return context;
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("script preview " + version);
        migration.setChangeset(new ArrayList<>(changes));
        return migration;
    }

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
    }

    private static ScriptChange script(String id, String body) {
        ScriptChange change = new ScriptChange();
        change.setId(id);
        change.setType(ChangeTypes.SCRIPT);
        change.setBody(compileXpl(body));
        return change;
    }

    private static IEvalAction compileXpl(String source) {
        // mirrors the migration parser's expression-body path: XPL bodies compile
        // with unregistered scope variables allowed
        XLangCompileTool tool = XLang.newCompileTool().allowUnregisteredScopeVar(true);
        return tool.compileFullExpr(io.nop.api.core.util.SourceLocation
                .fromPath("script-preview-test.xpl"), source);
    }
}
