/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.commons.type.StdSqlType;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE;
 import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code migrate --dry-run} (plan Phase 3, D4/D5/D7/D12): the lock-precise preview. These
 * tests pin the control-flow mirror of {@code migrateOne}, the equivalence-domain
 * classifier, the read-only residue classification, the structure / upgrade gate, the
 * takeover probe, the engine-level {@code --fake}×{@code --dry-run} rejection, the whole
 * command lock and the zero-write guarantee (content fingerprint + table set + recording
 * JDBC seam; the lock carrier's own bookkeeping is the only permitted write, plan D7).
 */
class TestMigrationDryRun extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    /** Engine subclass that records the before-image seam calls (zero-call proof, D7). */
    static final class ProbeEngine extends MigrationEngine {
        final List<String> beforeImageCalls = new ArrayList<>();
        final List<List<MigrationStatement>> renderedDuringRealRun = new ArrayList<>();
        boolean inExecution;

        @Override
        protected void captureBeforeImage(MigrationCommandSession session, MigrationLedgerStore store,
                                          NopDbMigrationChange changeRow,
                                          io.nop.db.migration.model.DbChangeModel change,
                                          String version, int changeOrder, MigrationContext context) {
            beforeImageCalls.add(version + ":" + changeOrder);
            super.captureBeforeImage(session, store, changeRow, change, version, changeOrder, context);
        }

        @Override
        protected IMigrationRenderer newRenderer(MigrationContext context,
                                                 io.nop.dao.dialect.IDialect dialect) {
            IMigrationRenderer target = super.newRenderer(context, dialect);
            // the recording renderer captures exactly what the execution seam consumes (A9):
            // every statement the real migrate executes passes through here once
            return (change, version, changeOrder) -> {
                List<MigrationStatement> statements = target.render(change, version, changeOrder);
                if (inExecution) {
                    renderedDuringRealRun.add(statements);
                }
                return statements;
            };
        }

        @Override
        protected void executeChange(io.nop.db.migration.model.DbChangeModel change,
                                     MigrationContext context, IMigrationRenderer renderer,
                                     String version, int changeOrder) {
            inExecution = true;
            try {
                super.executeChange(change, context, renderer, version, changeOrder);
            } finally {
                inExecution = false;
            }
        }
    }

    private ProbeEngine probeEngine;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        probeEngine = new ProbeEngine();
    }

    // ------------------------------------------------------------------
    // in-domain statement equivalence (D12 test 1): P == E
    // ------------------------------------------------------------------

    @Test
    void testInDomainStatementsEqualTheRealExecution() throws Exception {
        bootstrapLedger();
        DbMigrationModel v1 = createTableMigration("V1.0.0__create", "t_eq");
        DbMigrationModel v2 = insertMigration("V2.0.0__insert", "t_eq");

        // P: the dry-run preview on one database
        MigrationContext dryContext = context(v1, v2);
        dryContext.setSqlPreview(true);
        MigrationPlanResult preview = probeEngine.migrateDryRun(dryContext);

        // E: the real execution on an identical initial database
        setUp();
        probeEngine.renderedDuringRealRun.clear();
        bootstrapLedger();
        MigrationContext runContext = context(v1, v2);
        probeEngine.migrate(runContext);

        List<MigrationPreviewStatement> expected = new ArrayList<>();
        for (MigrationPlanEntry entry : preview.getEntries()) {
            for (MigrationChangePlan change : entry.getChanges()) {
                expected.addAll(change.getStatements());
            }
        }
        assertEquals(2, expected.size(), "one CREATE and one INSERT");
        assertEquals(2, probeEngine.renderedDuringRealRun.size());
        List<MigrationStatement> executed = new ArrayList<>();
        for (List<MigrationStatement> statements : probeEngine.renderedDuringRealRun) {
            executed.addAll(statements);
        }
        assertEquals(executed.size(), expected.size());
        for (int i = 0; i < executed.size(); i++) {
            MigrationStatement statement = executed.get(i);
            MigrationPreviewStatement previewStatement = expected.get(i);
            assertEquals(statement.getKind(), previewStatement.getKind(), "kind at " + i);
            assertEquals(sqlOf(statement), previewStatement.getSql(), "sql at " + i);
            assertEquals(paramsOf(statement), previewStatement.getParams(), "params at " + i);
            assertEquals(i == 0 ? "V1.0.0__create" : "V2.0.0__insert",
                    previewStatement.getVersion(), "the version identity travels with the statement");
        }
        // every in-domain entry claims the equivalence
        for (MigrationPlanEntry entry : preview.getEntries()) {
            assertEquals(MigrationEquivalenceDomain.IN, entry.getEquivalenceDomain(),
                    entry.getVersion() + " is in-domain");
            assertNull(entry.getEquivalenceReason());
        }
    }

    // ------------------------------------------------------------------
    // out-of-domain fixtures (D12 test 2): every exclusion category
    // ------------------------------------------------------------------

    @Test
    void testGuardOnEarlierCreatedTableIsOutWithTheRightReason() {
        // the "looks mild but OUT" fixture: the second migration's guard probes a table the
        // first migration of the same run creates - the real run skips the change (guard
        // SATISFIED), the dry-run renders it
        bootstrapLedger();
        DbMigrationModel v1 = createTableMigration("V1.0.0__create", "t_guard");
        DbMigrationModel v2 = createTableMigration("V2.0.0__create_again", "t_guard");

        MigrationContext context = context(v1, v2);
        context.setSqlPreview(true);
        MigrationPlanResult result = engine.migrateDryRun(context);

        MigrationPlanEntry second = result.getEntry("V2.0.0__create_again");
        assertEquals(MigrationEquivalenceDomain.OUT, second.getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.GUARD_DEPENDS_ON_EARLIER_OBJECT,
                second.getEquivalenceReason());
        assertEquals(1, result.getEntry("V1.0.0__create").getChanges().get(0).getStatements().size(),
                "the first migration still renders its own statements");
    }

    @Test
    void testGuardOnRenamedTableIsOutAsAlteredObject() {
        executeSql("CREATE TABLE t_old (id INTEGER NOT NULL PRIMARY KEY)");
        bootstrapLedger();
        seed("V1.0.0__rename", LedgerStates.PENDING, null, null);
        seed("V2.0.0__drop", LedgerStates.PENDING, null, null);
        DbMigrationModel v1 = renameMigration("V1.0.0__rename", "t_old", "t_new");
        // the guard of this migration probes the table the rename removes
        DbMigrationModel v2 = createTableMigration("V2.0.0__drop", "t_old");

        MigrationContext context = context(v1, v2);
        MigrationPlanResult result = engine.migrateDryRun(context);

        MigrationPlanEntry second = result.getEntry("V2.0.0__drop");
        assertEquals(MigrationEquivalenceDomain.OUT, second.getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.ALTERED_OBJECT, second.getEquivalenceReason());
    }

    @Test
    void testChangeSetAppliedPreconditionIsOutAsLedgerDependent() {
        bootstrapLedger();
        DbMigrationModel v1 = createTableMigration("V1.0.0__first", "t_led");
        DbMigrationModel v2 = createTableMigration("V2.0.0__second", "t_led2");
        ChangeSetAppliedPrecondition precondition = new ChangeSetAppliedPrecondition();
        precondition.setId("p-csa");
        precondition.setType("changeSetApplied");
        precondition.setVersion("V1.0.0__first");
        precondition.setOnFail(PreconditionOnFail.CONTINUE);
        v2.setPreconditions(new ArrayList<>(List.of((DbPreconditionModel) precondition)));

        MigrationContext context = context(v1, v2);
        MigrationPlanResult result = engine.migrateDryRun(context);

        MigrationPlanEntry second = result.getEntry("V2.0.0__second");
        assertEquals(MigrationEquivalenceDomain.OUT, second.getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.LEDGER_DEPENDENT_PRECONDITION,
                second.getEquivalenceReason());
    }

    @Test
    void testWouldSeedMigrationWithPreconditionIsOutAsStateDependent() {
        bootstrapLedger();
        DbMigrationModel v1 = createTableMigration("V1.0.0__state", "t_state");
        TableExistsPrecondition precondition = tableExists("p-state", "t_state",
                PreconditionOnFail.CONTINUE);
        v1.setPreconditions(new ArrayList<>(List.of(precondition)));

        MigrationContext context = context(v1);
        MigrationPlanResult result = engine.migrateDryRun(context);

        MigrationPlanEntry entry = result.getEntry("V1.0.0__state");
        assertEquals(MigrationEquivalenceDomain.OUT, entry.getEquivalenceDomain());
        assertEquals(MigrationEquivalenceReason.STATE_DEPENDENT, entry.getEquivalenceReason());
    }

    // ------------------------------------------------------------------
    // control-flow mirror (M10)
    // ------------------------------------------------------------------

    @Test
    void testHaltStopsTheWholeRoundRegardlessOfFailFast() throws Exception {
        bootstrapLedger();
        DbMigrationModel v1 = createTableMigration("V1.0.0__halt", "t_halt");
        v1.setPreconditions(new ArrayList<>(List.of(
                tableExists("p-halt", "t_missing", PreconditionOnFail.HALT))));
        DbMigrationModel v2 = insertMigration("V2.0.0__after", "t_halt");

        for (boolean failFast : new boolean[]{true, false}) {
            setUp();
            bootstrapLedger();
            MigrationContext context = context(v1, v2);
            context.setSqlPreview(true);
            context.setFailFast(failFast);

            NopException error = assertThrows(NopException.class,
                    () -> engine.migrateDryRun(context), "failFast=" + failFast);
            assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), error.getErrorCode());
            // HALT left the ledger untouched: no seed row was written for either migration
            assertEquals(0, countRows("nop_db_migration_history"));
        }
    }

    @Test
    void testMarkRanContinuesToTheNextMigrationWithoutWriting() {
        bootstrapLedger();
        DbMigrationModel v1 = createTableMigration("V1.0.0__mark", "t_mark");
        v1.setPreconditions(new ArrayList<>(List.of(
                tableExists("p-mark", "t_missing", PreconditionOnFail.MARK_RAN))));
        DbMigrationModel v2 = insertMigration("V2.0.0__next", "t_next");

        MigrationContext context = context(v1, v2);
        context.setSqlPreview(true);
        MigrationPlanResult result = engine.migrateDryRun(context);

        MigrationPlanEntry marked = result.getEntry("V1.0.0__mark");
        assertTrue(marked.isWouldMarkRan(), "the MARK_RAN outcome is recorded, not written");
        assertTrue(marked.getChanges().get(0).getStatements().isEmpty(),
                "the would-MARK_RAN migration renders no statements");
        assertEquals(0, countRows("nop_db_migration_history"), "nothing was written");
        // the round continued: the next migration is still previewed
        assertNotNull(result.getEntry("V2.0.0__next"));
        assertEquals(MigrationPlanAction.EXECUTE, result.getAction("V2.0.0__next"));
    }

    @Test
    void testGuardSatisfiedIsRecordedAsWouldSkipWithoutSql() {
        executeSql("CREATE TABLE t_guarded (id INTEGER NOT NULL PRIMARY KEY)");
        bootstrapLedger();
        seed("V1.0.0__guarded", LedgerStates.PENDING, null, null);
        DbMigrationModel v1 = createTableMigration("V1.0.0__guarded", "t_guarded");

        MigrationContext context = context(v1);
        context.setSqlPreview(true);
        MigrationPlanResult result = engine.migrateDryRun(context);

        MigrationPlanEntry entry = result.getEntry("V1.0.0__guarded");
        assertTrue(entry.isWouldSkip(), "the real unit records ALREADY_SATISFIED and executes nothing");
        assertEquals("", statementsText(entry),
                "a would-skip change renders no SQL");
    }

    @Test
    void testUnitFailureStopsOnlyUnderFailFastAndFailOnError() throws Exception {
        bootstrapLedger();
        // a render failure as the unit failure: the transaction-control seam rejects the
        // statement during rendering (D13), which is a unit failure of the mirror
        SqlChange bad = new SqlChange();
        bad.setId("c-bad");
        bad.setType("sql");
        bad.setBody("SELECT 1; COMMIT");
        DbMigrationModel failing = createTableMigration("V1.0.0__ok", "t_unit");
        DbMigrationModel withBad = new DbMigrationModel();
        withBad.setVersion("V2.0.0__bad");
        withBad.setDescription("bad sql");
        withBad.setChangeset(new ArrayList<>(List.of(bad)));
        DbMigrationModel after = insertMigration("V3.0.0__after", "t_unit");

        // failFast && failOnError (model default): the round stops
        MigrationContext stop = context(failing, withBad, after);
        stop.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        stop.setSqlPreview(true);
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(stop));
        assertEquals(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT.getErrorCode(),
                error.getErrorCode());

        // failFast=false: the failure is recorded and the round continues
        setUp();
        bootstrapLedger();
        MigrationContext cont = context(failing, withBad, after);
        cont.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        cont.setSqlPreview(true);
        cont.setFailFast(false);
        MigrationPlanResult result = engine.migrateDryRun(cont);
        assertTrue(result.hasPreviewProblems(), "the unit failure is recorded, not swallowed");
        assertEquals(1, result.getPreviewProblems().size());
        assertEquals("V2.0.0__bad", result.getPreviewProblems().get(0).getVersion());
        assertNotNull(result.getEntry("V3.0.0__after"), "the round continued");
    }

    @Test
    void testChecksumMismatchIsTheSameHardFailureAsTheRealUnit() {
        bootstrapLedger();
        DbMigrationModel applied = createTableMigration("V1.0.0__applied", "t_ck");
        seed("V1.0.0__applied", LedgerStates.SUCCEEDED, "stale-checksum", null);

        MigrationContext context = context(applied);
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));
        assertEquals(ERR_DB_MIGRATION_CHECKSUM_MISMATCH.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testRunOnAlwaysReplayGateIsMirroredReadOnly() {
        bootstrapLedger();
        DbMigrationModel always = insertMigration("V1.0.0__always", "t_always");
        always.setRunOn(io.nop.db.migration.RunOnChange.ALWAYS);

        MigrationContext context = context(always);
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));
        assertEquals(ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE.getErrorCode(),
                error.getErrorCode(), "the replay gate is the same typed rejection");
        assertEquals(0, countRows("nop_db_migration_history"),
                "the gate runs read-only before any attempt is allocated");
    }

    @Test
    void testSkipDecisionsProduceNoStatementsAndNoWrites() {
        bootstrapLedger();
        DbMigrationModel applied = createTableMigration("V1.0.0__applied", "t_skip");
        seed("V1.0.0__applied", LedgerStates.SUCCEEDED, null, applied);
        DbMigrationModel pending = createTableMigration("V2.0.0__pending", "t_skip2");

        MigrationContext context = context(applied, pending);
        context.setSqlPreview(true);
        MigrationPlanResult result = engine.migrateDryRun(context);

        assertEquals(MigrationPlanAction.APPLIED, result.getAction("V1.0.0__applied"));
        assertEquals(0, result.getEntry("V1.0.0__applied").getChanges().get(0).getStatements().size(),
                "a unit-decision SKIP migration renders no SQL, like plan and like the real run");
        assertEquals(1, result.getEntry("V2.0.0__pending").getChanges().get(0).getStatements().size());
        assertEquals(1, countRows("nop_db_migration_history"), "no seed row for the pending migration");
    }

    @Test
    void testOutOfOrderPoliciesMirrorTheRealLoop() throws Exception {
        bootstrapLedger();
        DbMigrationModel applied = createTableMigration("V9.0.0__applied", "t_ooo");
        seed("V9.0.0__applied", LedgerStates.SUCCEEDED, null, applied);
        DbMigrationModel early = createTableMigration("V1.0.0__early", "t_ooo2");

        MigrationContext fail = context(applied, early);
        assertThrows(NopException.class, () -> engine.migrateDryRun(fail),
                "the defensive out-of-order failure mirrors the real loop");

        setUp();
        bootstrapLedger();
        DbMigrationModel applied2 = createTableMigration("V9.0.0__applied", "t_ooo");
        seed("V9.0.0__applied", LedgerStates.SUCCEEDED, null, applied2);
        MigrationContext ignore = context(applied2, early);
        ignore.setOutOfOrderPolicy(MigrationOutOfOrderPolicy.IGNORE);
        MigrationPlanResult result = engine.migrateDryRun(ignore);
        assertEquals(MigrationPlanAction.OUT_OF_ORDER, result.getAction("V1.0.0__early"));
    }

    // ------------------------------------------------------------------
    // takeover probe (M1) - the same three branches as migrate
    // ------------------------------------------------------------------

    @Test
    void testTakeoverProbeRejectsWithoutAllowExisting() {
        executeSql("CREATE TABLE t_probe (id INTEGER NOT NULL PRIMARY KEY)");
        DbMigrationModel migration = createTableMigration("V1.0.0__probe", "t_probe");

        MigrationContext context = context(migration);
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));
        assertEquals(ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER.getErrorCode(),
                error.getErrorCode());
    }

    @Test
    void testTakeoverProbeAllowsWithAllowExistingWithoutWritingABaselineRow() {
        executeSql("CREATE TABLE t_probe (id INTEGER NOT NULL PRIMARY KEY)");
        DbMigrationModel migration = createTableMigration("V1.0.0__probe", "t_probe");

        MigrationContext context = context(migration);
        context.setAllowExisting(true);
        MigrationPlanResult result = engine.migrateDryRun(context);

        assertEquals(MigrationPlanAction.EXECUTE, result.getAction("V1.0.0__probe"));
        assertFalse(tableExists("nop_db_migration_history"),
                "allow-existing only relaxes the probe; it never writes a baseline row");
    }

    @Test
    void testUnprovableProbeWarnsAndContinues() {
        DbMigrationModel migration = rawSqlMigration("V1.0.0__raw");

        MigrationContext context = context(migration);
        MigrationPlanResult result = engine.migrateDryRun(context);

        assertEquals(MigrationPlanAction.EXECUTE, result.getAction("V1.0.0__raw"));
    }

    // ------------------------------------------------------------------
    // residue: read-only classification and blocking (no finalize, no DIRTY)
    // ------------------------------------------------------------------

    @Test
    void testResidueBlocksReadOnlyWithExitThreeErrorAndZeroWrites() {
        bootstrapLedger();
        DbMigrationModel migration = createTableMigration("V1.0.0__residue", "t_res");
        seed("V1.0.0__residue", LedgerStates.RUNNING,
                MigrationChecksumAlgorithms.checksum(
                        MigrationChecksumAlgorithms.currentVersion(), migration), migration);

        String history = fingerprint("nop_db_migration_history");
        MigrationContext context = context(migration);

        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));
        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(history, fingerprint("nop_db_migration_history"),
                "the dry-run never finalizes the residue and never writes DIRTY");
    }

    // ------------------------------------------------------------------
    // structure / upgrade gate (R2-M5)
    // ------------------------------------------------------------------

    @Test
    void testV1LedgerWithoutMarkerIsLedgerSchemaMismatch() {
        executeSql("CREATE TABLE nop_db_migration_history ("
                + "version VARCHAR(200) NOT NULL PRIMARY KEY, description VARCHAR(500), "
                + "type VARCHAR(20), checksum VARCHAR(100), installed_on TIMESTAMP, "
                + "execution_time BIGINT, success BOOLEAN, installed_by VARCHAR(100))");
        executeSql("INSERT INTO nop_db_migration_history (version, success) VALUES ('1.0.0', TRUE)");
        Set<String> tables = tableNames();

        MigrationContext context = context(createTableMigration("V2.0.0__pending", "t_v1"));
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));

        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), error.getErrorCode());
        assertEquals(lockCarrierOnly(tables), lockCarrierOnly(tableNames()),
                "the gate is read-only inspect: zero writes beyond the lock carrier");
        assertEquals(1, countRows("nop_db_migration_history"));
    }

    @Test
    void testIncompleteUpgradeMarkerIsLedgerUpgradeIncomplete() {
        bootstrapLedger();
        createMarkerTable();
        executeSql("INSERT INTO nop_db_migration_ledger_upgrade (id, stage) "
                + "VALUES ('upgrade', 'DETECTED')");
        Set<String> tables = tableNames();

        MigrationContext context = context(createTableMigration("V1.0.0__pending", "t_up"));
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));

        assertEquals(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE.getErrorCode(), error.getErrorCode());
        assertEquals("DETECTED", error.<String>getParam("stage"));
        assertEquals(tables, tableNames());
    }

    @Test
    void testStructureMismatchIsReportedByPlanButRejectedByDryRun() {
        bootstrapLedger();
        executeSql("ALTER TABLE nop_db_migration_history ADD COLUMN extra_col VARCHAR(10)");
        DbMigrationModel migration = createTableMigration("V1.0.0__pending", "t_mm");

        // plan: the same input is a reported problem, not a typed rejection
        MigrationPlanResult plan = engine.plan(context(migration));
        assertFalse(plan.getValidation().isClean(), "plan reports the mismatch");

        // dry-run: the same input is a typed rejection
        MigrationContext context = context(migration);
        NopException error = assertThrows(NopException.class, () -> engine.migrateDryRun(context));
        assertEquals(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH.getErrorCode(), error.getErrorCode());
    }

    // ------------------------------------------------------------------
    // engine-level --fake × --dry-run (m6)
    // ------------------------------------------------------------------

    @Test
    void testEngineRejectsFakeDryRunConflictOnBothEntries() {
        MigrationContext conflict = context(createTableMigration("V1.0.0__x", "t_fx"));
        conflict.setFake(true);
        conflict.setFakeVersion("V1.0.0__x");
        conflict.setDryRun(true);

        NopException fromMigrate = assertThrows(NopException.class, () -> engine.migrate(conflict));
        assertEquals(ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT.getErrorCode(),
                fromMigrate.getErrorCode());
        NopException fromDryRun = assertThrows(NopException.class, () -> engine.migrateDryRun(conflict));
        assertEquals(ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT.getErrorCode(),
                fromDryRun.getErrorCode());
    }

    @Test
    void testClassicMigrateEntryRejectsADryRunContext() {
        MigrationContext context = context(createTableMigration("V1.0.0__x", "t_fx"));
        context.setDryRun(true);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), error.getErrorCode());
    }

    // ------------------------------------------------------------------
    // the whole-command lock (design 04 §8.5)
    // ------------------------------------------------------------------

    @Test
    void testDryRunTakesAndReleasesTheCommandLock() {
        RecordingResourceLockManager locks = new RecordingResourceLockManager(
                new LocalResourceLockManager());
        engine.setLockProvider("resource-lock");
        engine.setResourceLockManager(locks);

        DbMigrationModel migration = createTableMigration("V1.0.0__lock", "t_lock");
        MigrationContext context = context(migration);
        engine.migrateDryRun(context);

        assertFalse(locks.resourceIds.isEmpty(),
                "the dry-run is a COMMAND entry: it acquires the whole-command lock");
        // the lock was released: a second command can acquire it immediately
        engine.migrateDryRun(context(migration));
        assertTrue(locks.resourceIds.size() >= 2, "acquire/release is paired, not leaked");
    }

    // ------------------------------------------------------------------
    // zero-write guarantee (D7)
    // ------------------------------------------------------------------

    @Test
    void testDryRunWritesNothingAndBootstrapsNothing() {
        assertFalse(tableExists("nop_db_migration_history"));

        DbMigrationModel pending = createTableMigration("V1.0.0__pending", "t_zw");
        MigrationContext context = context(pending);
        context.setSqlPreview(true);
        Set<String> tables = tableNames();
        RecordingJdbcTemplate recording = new RecordingJdbcTemplate(jdbcTemplate);
        context.setJdbcTemplate(recording.proxy());

        MigrationPlanResult result = probeEngine.migrateDryRun(context);

        assertEquals(1, result.getEntry("V1.0.0__pending").getChanges().get(0).getStatements().size(),
                "the preview still renders its statements");
        assertFalse(tableExists("nop_db_migration_history"), "no ledger bootstrap");
        assertFalse(tableExists("nop_db_migration_change"));
        assertFalse(tableExists("nop_db_migration_ledger_upgrade"));
        assertEquals(lockCarrierOnly(tables), lockCarrierOnly(tableNames()),
                "no table beyond the lock carrier is created");
        assertTrue(onlyLockCarrierTargets(recording.updates),
                "every write targets the lock carrier only (plan D7): " + recording.updates);
        assertTrue(probeEngine.beforeImageCalls.isEmpty(), "before-image is never captured");
    }

    @Test
    void testDryRunOnExistingLedgerKeepsTheContentFingerprint() {
        bootstrapLedger();
        DbMigrationModel applied = createTableMigration("V1.0.0__applied", "t_fp");
        seed("V1.0.0__applied", LedgerStates.SUCCEEDED, null, applied);
        DbMigrationModel pending = createTableMigration("V2.0.0__pending", "t_fp2");

        String history = fingerprint("nop_db_migration_history");
        String change = fingerprint("nop_db_migration_change");
        Set<String> tables = tableNames();
        RecordingJdbcTemplate recording = new RecordingJdbcTemplate(jdbcTemplate);
        MigrationContext context = context(applied, pending);
        context.setSqlPreview(true);
        context.setJdbcTemplate(recording.proxy());

        engine.migrateDryRun(context);

        assertEquals(history, fingerprint("nop_db_migration_history"), "history rows are untouched");
        assertEquals(change, fingerprint("nop_db_migration_change"), "change rows are untouched");
        assertEquals(lockCarrierOnly(tables), lockCarrierOnly(tableNames()),
                "no table beyond the lock carrier is created or dropped");
        assertTrue(onlyLockCarrierTargets(recording.updates),
                "every write targets the lock carrier only (plan D7): " + recording.updates);
        assertTrue(probeEngine.beforeImageCalls.isEmpty());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static String sqlOf(MigrationStatement statement) {
        if (statement instanceof DdlStatement) {
            return ((DdlStatement) statement).getSql();
        }
        if (statement instanceof DmlStatement) {
            return ((DmlStatement) statement).getSql();
        }
        if (statement instanceof EqlStatement) {
            return ((EqlStatement) statement).getSql();
        }
        return ((EscapeHatchStatement) statement).getPayload();
    }

    private static List<Object> paramsOf(MigrationStatement statement) {
        if (statement instanceof DdlStatement) {
            return ((DdlStatement) statement).getParams();
        }
        if (statement instanceof DmlStatement) {
            return ((DmlStatement) statement).getParams();
        }
        if (statement instanceof EqlStatement) {
            return ((EqlStatement) statement).getParams();
        }
        return List.of();
    }

    /** The lock carrier's own platform bookkeeping is the only permitted write (plan D7). */
    private static Set<String> lockCarrierOnly(Set<String> tables) {
        Set<String> filtered = new TreeSet<>(tables);
        filtered.remove("NOP_DB_MIGRATION_LOCK_LEASE");
        return filtered;
    }

    private static boolean onlyLockCarrierTargets(List<String> updates) {
        for (String update : updates) {
            if (!update.toUpperCase().contains("NOP_DB_MIGRATION_LOCK_LEASE")) {
                return false;
            }
        }
        return true;
    }

    private String statementsText(MigrationPlanEntry entry) {
        StringBuilder text = new StringBuilder();
        for (MigrationChangePlan change : entry.getChanges()) {
            for (MigrationPreviewStatement statement : change.getStatements()) {
                text.append(statement.getSql());
            }
        }
        return text.toString();
    }

    private void createMarkerTable() {
        // the marker entity is not part of getLedgerEntities(): the gate only reads the
        // stage column, so the fixture creates the marker table from the ORM column list
        executeSql("CREATE TABLE nop_db_migration_ledger_upgrade ("
                + "id VARCHAR(100) NOT NULL PRIMARY KEY, stage VARCHAR(32), "
                + "source_table_name VARCHAR(100), source_shape VARCHAR(32), "
                + "started_on TIMESTAMP, updated_on TIMESTAMP, source_row_count INTEGER, "
                + "mapped_row_count INTEGER, detail CLOB)");
    }

    private void seed(String version, String state, String checksum, DbMigrationModel migration) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setChecksum(checksum != null ? checksum
                : (migration == null ? null : MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration)));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setType(MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    private String fingerprint(String tableName) {
        StringBuilder text = new StringBuilder();
        jdbcTemplate.executeQuery(io.nop.core.lang.sql.SQL.begin().querySpace(QS)
                        .name("test-fingerprint").sql("SELECT * FROM " + tableName + " ORDER BY 1").end(),
                dataSet -> {
                    for (io.nop.dataset.IDataRow row : dataSet) {
                        text.append(Arrays.deepToString(row.getFieldValues())).append('\n');
                    }
                    return null;
                });
        return text.toString();
    }

    private Set<String> tableNames() {
        Set<String> names = new TreeSet<>();
        jdbcTemplate.executeQuery(io.nop.core.lang.sql.SQL.begin().querySpace(QS).name("test-tables")
                .sql("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = 'PUBLIC'")
                .end(), dataSet -> {
            for (io.nop.dataset.IDataRow row : dataSet) {
                names.add(String.valueOf(row.getFieldValues()[0]));
            }
            return null;
        });
        return names;
    }

    /** Recording proxy over the JDBC seam: it records every executed write statement. */
    static final class RecordingJdbcTemplate implements InvocationHandler {
        private final io.nop.dao.jdbc.IJdbcTemplate target;
        final List<String> updates = new ArrayList<>();

        RecordingJdbcTemplate(io.nop.dao.jdbc.IJdbcTemplate target) {
            this.target = target;
        }

        io.nop.dao.jdbc.IJdbcTemplate proxy() {
            return (io.nop.dao.jdbc.IJdbcTemplate) Proxy.newProxyInstance(
                    io.nop.dao.jdbc.IJdbcTemplate.class.getClassLoader(),
                    new Class<?>[]{io.nop.dao.jdbc.IJdbcTemplate.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return method.invoke(target, args);
            }
            if (("executeUpdate".equals(method.getName())
                    || "executeMultiSql".equals(method.getName())) && args != null) {
                for (Object arg : args) {
                    if (arg instanceof io.nop.core.lang.sql.SQL) {
                        updates.add(((io.nop.core.lang.sql.SQL) arg).getText());
                    }
                }
            }
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
    }

    /** Delegating lock manager that records every requested resource id. */
    static final class RecordingResourceLockManager
            implements io.nop.commons.concurrent.lock.IResourceLockManager {
        private final io.nop.commons.concurrent.lock.IResourceLockManager delegate;
        final List<String> resourceIds = new ArrayList<>();

        RecordingResourceLockManager(io.nop.commons.concurrent.lock.IResourceLockManager delegate) {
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
        public io.nop.commons.concurrent.lock.IResourceLock getLock(
                @jakarta.annotation.Nonnull String resourceId, String holderId) {
            resourceIds.add(resourceId);
            return delegate.getLock(resourceId, holderId);
        }

        @Override
        public io.nop.commons.concurrent.lock.IResourceLockState getLockState(
                @jakarta.annotation.Nonnull String resourceId) {
            return delegate.getLockState(resourceId);
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return delegate.forceUnlock(resourceId);
        }
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private DbMigrationModel createTableMigration(String version, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName(tableName);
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

    private DbMigrationModel insertMigration(String version, String tableName) {
        InsertDataChange change = new InsertDataChange();
        change.setId("c-" + version);
        change.setType("insertData");
        change.setTableName(tableName);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(1);
        change.setColumns(List.of(column));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }

    private DbMigrationModel renameMigration(String version, String oldName, String newName) {
        RenameTableChange change = new RenameTableChange();
        change.setId("c-" + version);
        change.setType("renameTable");
        change.setOldTableName(oldName);
        change.setNewTableName(newName);
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }

    private DbMigrationModel rawSqlMigration(String version) {
        SqlChange change = new SqlChange();
        change.setId("c-" + version);
        change.setType("sql");
        change.setBody("SELECT 1");
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }

    private static TableExistsPrecondition tableExists(String id, String tableName,
                                                       PreconditionOnFail onFail) {
        TableExistsPrecondition node = new TableExistsPrecondition();
        node.setId(id);
        node.setTableName(tableName);
        node.setOnFail(onFail);
        node.setExpect(PreconditionExpect.EXISTS);
        return node;
    }
}
