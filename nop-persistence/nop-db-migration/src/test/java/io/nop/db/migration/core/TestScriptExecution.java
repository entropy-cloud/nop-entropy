/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.sql.SQL;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.ScriptChange;
import io.nop.xlang.api.XLang;
import io.nop.xlang.api.XLangCompileTool;
import io.nop.xlang.ast.definition.ImportClassDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI23 Phase 2: the engine execution seam of the {@code <script>} change.
 *
 * <p>Forward execution joins the change transaction and is ledgered exactly once
 * (the APPLY row is written by the engine around {@code executeChange}); the
 * dry-run strategies skip/execute land with {@code isDryRun} injection and no
 * ledger write; the compensate body is the generated inverse of the
 * declared-reversible script class and rides the existing reverse-order rollback
 * machinery with the ledger guard against double compensation; a compensating
 * failure leaves the design 04 §139 ROLLBACK-evidence shape (DIRTY) for the
 * repair entry.</p>
 */
class TestScriptExecution extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String SENTINEL = "SENTINEL_SCRIPT_zq71x";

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
    // forward execution + ledger exactly-once
    // ------------------------------------------------------------------

    @Test
    void testForwardScriptExecutionAppliesEffectAndLedgersExactlyOnce() {
        DbMigrationModel migration = migration("1.0.0",
                changes(script("sc-eff", scriptSql("CREATE TABLE script_eff_t (id INT)"))));

        engine.migrate(context(migration));

        assertTrue(tableExists("script_eff_t"), "the script body executed");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        List<NopDbMigrationChange> rows = store.loadChanges("1.0.0", 1);
        assertEquals(1, rows.size(), "exactly one APPLY row for the script change");
        assertEquals("sc-eff", rows.get(0).getChangeId());
        assertEquals("script", rows.get(0).getChangeType());
        assertEquals(LedgerRunKind.APPLY.name(), rows.get(0).getRunKind());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(0).getState());
    }

    @Test
    void testInjectedScriptContextVariables() {
        ScriptChange change = script("sc-inj", "context.getLabels().add("
                + "'ctx:' + isDryRun + ':' + version + ':' + changeId + ':' + querySpace)");
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = context(migration);

        engine.migrate(context);

        assertEquals(List.of("ctx:false:1.0.0:sc-inj:default"), context.getLabels(),
                "isDryRun=false and the D3 variables are injected");
    }

    // ------------------------------------------------------------------
    // dry-run strategies
    // ------------------------------------------------------------------

    @Test
    void testDryRunSkipDoesNotExecuteAndIsReported() {
        ScriptChange change = script("sc-skip", "context.getLabels().add('SHOULD-NOT-RUN')");
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = context(migration);

        MigrationPlanResult plan = engine.migrateDryRun(context);

        assertFalse(context.getLabels().contains("SHOULD-NOT-RUN"),
                "dryRun=skip executes nothing under the dry run");
        MigrationPlanEntry entry = entryOf(plan, "1.0.0");
        assertNotNull(entry);
        assertEquals("script skips in dry-run (dryRun=skip)",
                entry.getChanges().get(0).getNote(),
                "the plan reports the skip explicitly");
        assertNull(store.loadHistory("1.0.0"), "the dry run writes no history row");
        assertTrue(store.loadChanges("1.0.0", 0).isEmpty(), "the dry run writes no change row");
    }

    @Test
    void testDryRunExecuteRunsBodyWithIsDryRunTrueAndWritesNothing() {
        ScriptChange change = script("sc-dry", "context.getLabels().add('dry:' + isDryRun)");
        change.setDryRun(ScriptDryRun.EXECUTE);
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = context(migration);

        engine.migrateDryRun(context);

        assertEquals(List.of("dry:true"), context.getLabels(),
                "dryRun=execute runs the body with isDryRun=true (D8 carve-out)");
        assertNull(store.loadHistory("1.0.0"), "the dry run writes no ledger row");
        assertTrue(store.loadChanges("1.0.0", 0).isEmpty());
    }

    // ------------------------------------------------------------------
    // M4(a): the compensate body never executes under a dry run
    // ------------------------------------------------------------------

    @Test
    void testDryRunNeverExecutesTheCompensateBody() {
        ScriptChange change = script("sc-m4a", "context.getLabels().add('body-run')");
        change.setDryRun(ScriptDryRun.EXECUTE);
        change.setCompensate(compileXpl("context.getLabels().add('COMPENSATED-IN-DRY-RUN')"));
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = context(migration);

        engine.migrateDryRun(context);

        assertTrue(context.getLabels().contains("body-run"));
        assertFalse(context.getLabels().contains("COMPENSATED-IN-DRY-RUN"),
                "M4(a): the compensate body never executes under a dry run");
    }

    // ------------------------------------------------------------------
    // compensate rollback (declared-reversible class, reverse order)
    // ------------------------------------------------------------------

    @Test
    void testCompensateRollbackReversesTheEffectThroughTheLedgerGuard() {
        ScriptChange change = script("sc-rev", scriptSql("CREATE TABLE script_rev_t (id INT)"));
        change.setCompensate(compileXpl(scriptSql("DROP TABLE script_rev_t")));
        DbMigrationModel migration = migration("1.0.0", changes(change));

        engine.migrate(context(migration));
        assertTrue(tableExists("script_rev_t"));

        engine.rollback("1.0.0", context(migration));

        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("script_rev_t"), "the compensate body dropped the table");
        List<NopDbMigrationChange> inverseRows = store.loadChangesByApplyAttempt("1.0.0", 1,
                LedgerRunKind.ROLLBACK.name());
        assertEquals(1, inverseRows.size());
        assertEquals("inv:sc-rev", inverseRows.get(0).getChangeId());
        assertEquals("script", inverseRows.get(0).getChangeType());
        assertEquals(LedgerStates.SUCCEEDED, inverseRows.get(0).getState());
        List<NopDbMigrationChange> applyRows = store.loadChanges("1.0.0", 1);
        assertEquals(LedgerStates.COMPENSATED, applyRows.get(0).getState(),
                "the forward row is marked compensated, never overwritten");
    }

    @Test
    void testScriptWithoutCompensateIsRollbackImpossibleWithTypedEvidence() {
        DbMigrationModel migration = migration("1.0.0",
                changes(script("sc-irr", scriptSql("CREATE TABLE script_irr_t (id INT)"))));

        engine.migrate(context(migration));
        NopException error = assertThrows(NopException.class,
                () -> engine.rollback("1.0.0", context(migration)));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getMessage()).contains("compensate"),
                "the evidence face names the missing compensate: " + error.getMessage());
        assertTrue(tableExists("script_irr_t"), "nothing executed for an impossible rollback");
    }

    // ------------------------------------------------------------------
    // M4(b): a compensating failure leaves the design 04 §139 evidence shape
    // ------------------------------------------------------------------

    @Test
    void testCompensateFailureLeavesRollbackEvidenceDirtyForRepair() {
        ScriptChange change = script("sc-fail", scriptSql("CREATE TABLE script_fail_t (id INT)"));
        change.setCompensate(compileXpl(scriptSql("DROP TABLE no_such_table_for_compensate")));
        DbMigrationModel migration = migration("1.0.0", changes(change));

        engine.migrate(context(migration));
        MigrationResult result = engine.rollback("1.0.0", context(migration));

        assertFalse(result.isSuccess());
        // design 04:139: rollback evidence exists (ROLLBACK change rows) but the history
        // terminal state was not written -> DIRTY, adjudicated by the repair entry
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        List<NopDbMigrationChange> inverseRows = store.loadChangesByApplyAttempt("1.0.0", 1,
                LedgerRunKind.ROLLBACK.name());
        assertEquals(1, inverseRows.size());
        assertEquals(LedgerStates.FAILED, inverseRows.get(0).getState());
        List<NopDbMigrationChange> applyRows = store.loadChanges("1.0.0", 1);
        assertEquals(LedgerStates.COMPENSATION_FAILED, applyRows.get(0).getState(),
                "a failed compensation never writes compensated_by_attempt");
    }

    // ------------------------------------------------------------------
    // D6: dual compensate definition is a typed planner rejection
    // ------------------------------------------------------------------

    @Test
    void testDualCompensateDefinitionIsTypedRejected() {
        ScriptChange change = script("sc-dual", scriptSql("CREATE TABLE script_dual_t (id INT)"));
        change.setCompensate(compileXpl(scriptSql("DROP TABLE script_dual_t")));
        ScriptChange reverse = script("sc-dual-reverse", scriptSql("DROP TABLE script_dual_t"));
        DbMigrationModel migration = migration("1.0.0", changes(change), changes(reverse));

        NopException error = assertThrows(NopException.class,
                () -> engine.migrateDryRun(context(migration)));
        assertEquals(ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE.getErrorCode(), error.getErrorCode());
        assertEquals("sc-dual", error.getParam("changeId"));
    }

    // ------------------------------------------------------------------
    // WI20 sentinel discipline for the script channel
    // ------------------------------------------------------------------

    @Test
    void testScriptFailureSentinelNeverEntersTheLogs() {
        ScriptChange change = script("sc-sentinel",
                scriptSql("SELECT * FROM " + SENTINEL));
        DbMigrationModel migration = migration("1.0.0", changes(change));

        List<ILoggingEvent> sink = new ArrayList<>();
        Exception failure = capture(sink, () -> engine.migrate(context(migration)));

        assertNotNull(failure, "the failing script must surface its failure");
        assertTrue(store.loadChanges("1.0.0", 1).stream()
                        .noneMatch(row -> LedgerStates.SUCCEEDED.equals(row.getState())),
                "a failing script is never ledgered as succeeded");
        for (ILoggingEvent event : sink) {
            assertFalse(String.valueOf(event.getFormattedMessage()).contains(SENTINEL),
                    "the sentinel must never reach the logs");
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private Exception capture(List<ILoggingEvent> sink, Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger("io.nop.db.migration");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            return null;
        } catch (Exception e) {
            return e;
        } finally {
            logger.detachAppender(appender);
            sink.addAll(appender.list);
        }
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
        return migration(version, changes, null);
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes,
                                       List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("script " + version);
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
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

    private static String scriptSql(String sql) {
        return "sdk.getJdbcTemplate().executeUpdate(SQL.begin().name('script-test').sql('"
                + sql + "').end())";
    }

    private static MigrationPlanEntry entryOf(MigrationPlanResult plan, String version) {
        for (MigrationPlanEntry entry : plan.getEntries()) {
            if (version.equals(entry.getVersion())) {
                return entry;
            }
        }
        return null;
    }

    private static IEvalAction compileXpl(String source) {
        // mirrors the migration parser: XPL bodies compile with unregistered scope
        // variables allowed; the SQL import mirrors an <c:script> import declaration
        XLangCompileTool tool = XLang.newCompileTool().allowUnregisteredScopeVar(true);
        IClassModel sqlClass = ReflectionManager.instance().loadClassModel(SQL.class.getName());
        tool.getScope().addImportedClass("SQL", new ImportClassDefinition(sqlClass));
        return tool.compileFullExpr(SourceLocation.fromPath("script-exec-test.xpl"), source);
    }
}
