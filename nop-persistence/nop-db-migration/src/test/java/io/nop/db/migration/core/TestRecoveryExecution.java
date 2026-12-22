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
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.DaoErrors;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 3 of WI7: the recovery execution. Each residue of the decision table is executed in
 * place: the resume unit continues the existing attempt, R3 records {@code ALREADY_SATISFIED},
 * R12 finalizes {@code SUCCEEDED}, R14a finalizes {@code ROLLED_BACK} and ends the command, and
 * every unsafe row is marked {@code DIRTY} immediately and stops the command.
 *
 * <p>The crash points C1-C13 are constructed as ledger residues on H2 (the
 * {@code supportDdlTransaction=false} checkpoint path). A forced capability override is used
 * only where the true-transaction branch is asserted; it changes the capability query, it does
 * not claim a real DDL transaction.</p>
 */
class TestRecoveryExecution extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        bootstrapLedger();
    }

    @AfterEach
    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
    }

    // ------------------------------------------------------------------
    // C1-C13: every crash point
    // ------------------------------------------------------------------

    /**
     * C1: {@code beginApply} happened, no intent row exists. No change was ever started, so
     * the resume unit starts at the first change and executes it forward.
     */
    @Test
    void testC1HistoryRunningWithoutChangeRowResumesFirstChange() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "c1_t"));
        seedPending(migration);
        markRunning("1.0.0");

        engine.migrate(context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(1), history.getAttempt(), "the resume unit reuses the attempt");
        assertTrue(tableExists("c1_t"), "the never-started change executes forward");
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 1);
        assertEquals(1, rows.size());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(0).getState());
    }

    /**
     * C2: the intent row exists, the change did not run. A guarded single-statement change with
     * an unsatisfied guard is not retried by WI7: it becomes {@code DIRTY}.
     */
    @Test
    void testC2IntentRowBeforeExecutionIsDirtyWithoutRetry() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "c2_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("c2_t"), "no automatic retry: the change is not executed again");
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState(),
                "the change row keeps its evidence");
    }

    /**
     * C3: the single statement executed but its result row was not written. The guard proves
     * the effect, so R3 records {@code ALREADY_SATISFIED} (executing nothing) and R12 finalizes.
     */
    @Test
    void testC3SingleStatementExecutedGuardSatisfiedMarksAlreadySatisfied() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "c3_t"));
        executeSql("CREATE TABLE c3_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(1), history.getAttempt());
        assertEquals(LedgerStates.ALREADY_SATISFIED, changeRows("1.0.0", 1).get(0).getState(),
                "the guard-proven effect is recorded, not executed again");
    }

    /**
     * C4: a multi-statement change with an unsatisfied guard may be partially complete:
     * {@code DIRTY} with zero execution.
     */
    @Test
    void testC4MultiStatementUnsatisfiedIsDirty() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("multiProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.MULTI_STATEMENT),
                guard -> GuardOutcome.unsatisfied(), context -> executions[0]++));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "multiProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(0, executions[0], "a possibly partially completed multi-statement change is never rerun");
    }

    /**
     * C5: the effect is complete before the result row is written, and a later change was never
     * started. R3 records the finished change, R13 resumes at the next change.
     */
    @Test
    void testC5EffectCompleteBeforeResultRowContinuesNextChange() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "c5_a_t"), createTable("c2", "c5_b_t"));
        executeSql("CREATE TABLE c5_a_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 1);
        assertEquals(2, rows.size());
        assertEquals(LedgerStates.ALREADY_SATISFIED, rows.get(0).getState());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(1).getState());
        assertTrue(tableExists("c5_b_t"), "the next change is executed by the resume unit");
    }

    /**
     * C6: the result row of a change is written and no next intent row exists. The success
     * prefix is complete, so the resume unit continues at the next unstarted change.
     */
    @Test
    void testC6ResultRowWrittenWithoutNextIntentContinuesNextChange() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "c6_a_t"), createTable("c2", "c6_b_t"));
        executeSql("CREATE TABLE c6_a_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 1);
        assertEquals(2, rows.size());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(0).getState(), "the existing result row is kept");
        assertEquals(LedgerStates.SUCCEEDED, rows.get(1).getState());
        assertTrue(tableExists("c6_b_t"));
        assertTrue(tableExists("c6_a_t"));
    }

    /**
     * C7: a failure summary was partially written ({@code FAILED} + {@code SKIPPED}, history still
     * {@code RUNNING}). There is no automatic retry: {@code DIRTY}.
     */
    @Test
    void testC7FailureSummaryResidueIsDirty() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "c7_a_t"), createTable("c2", "c7_b_t"),
                createTable("c3", "c7_c_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        insertChangeRow(migration, 1, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        insertChangeRow(migration, 2, LedgerStates.SKIPPED, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("c7_b_t"));
        assertFalse(tableExists("c7_c_t"));
        assertEquals(3, changeRows("1.0.0", 1).size(), "no change row is added or removed");
    }

    /**
     * C8: every change succeeded, only {@code finishApply} is missing. R12 finalizes the
     * attempt as {@code SUCCEEDED}.
     */
    @Test
    void testC8AllChangesSucceededFinalizesSucceeded() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "c8_a_t"), createTable("c2", "c8_b_t"));
        executeSql("CREATE TABLE c8_a_t (id INT)");
        executeSql("CREATE TABLE c8_b_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        insertChangeRow(migration, 1, LedgerStates.ALREADY_SATISFIED, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(1), history.getAttempt());
        assertEquals(2, changeRows("1.0.0", 1).size(), "the finalize writes no change row");
    }

    /**
     * C9: {@code finishApply} was in progress; the row is either terminal (not a residue) or
     * still {@code RUNNING}, which is C8.
     */
    @Test
    void testC9FinishApplyInProgressFinalizesSucceeded() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "c9_t"));
        executeSql("CREATE TABLE c9_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
    }

    /**
     * C10 (with guard evidence): the change executed but the result write failed. The guard
     * proves the effect, so the residue is recoverable.
     */
    @Test
    void testC10ResultWriteFailureWithGuardEvidenceRecovers() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "c10_t"));
        executeSql("CREATE TABLE c10_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.ALREADY_SATISFIED, changeRows("1.0.0", 1).get(0).getState());
    }

    /**
     * C10 (without guard evidence): a {@code sql} change has no guard, so a residue after its
     * execution is never replayed: {@code DIRTY}.
     */
    @Test
    void testC10ResultWriteFailureWithoutGuardIsDirtyAndNotReplayed() {
        DbMigrationModel migration = migration("1.0.0",
                sql("c1", "CREATE TABLE c10_sql_t (id INT)"));
        executeSql("CREATE TABLE c10_sql_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
        assertTrue(tableExists("c10_sql_t"), "the already executed effect is kept");
    }

    /**
     * C11: a {@code finishApply(DIRTY)} happened. The existing DIRTY row blocks globally and no
     * residue is executed or repaired.
     */
    @Test
    void testC11ExistingDirtyBlocksWithoutExecutingAnything() {
        DbMigrationModel dirtyMigration = migration("2.0.0", createTable("d1", "c11_dirty_t"));
        seedPending(dirtyMigration);
        markDirty("2.0.0");

        DbMigrationModel earlier = migration("1.0.0", createTable("e1", "c11_earlier_t"));
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(earlier, dirtyMigration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertFalse(tableExists("c11_earlier_t"));
        assertFalse(tableExists("c11_dirty_t"));
        assertEquals(LedgerStates.DIRTY, history("2.0.0").getState());
        assertNull(history("1.0.0"), "no attempt is allocated for the earlier migration");
    }

    /**
     * C12: a rollback residue with an unfinished inverse row. It is never continued: R14b
     * finishes the rollback as {@code DIRTY}.
     */
    @Test
    void testC12RollbackIncompleteIsDirtyWithoutInverseExecution() {
        DbMigrationModel migration = migrationWithRollback("1.0.0",
                Collections.singletonList(createTable("f1", "c12_forward_t")),
                Collections.singletonList(dropTable("r1", "c12_forward_t")));
        seedPending(migration);
        markRunning("1.0.0");
        markSucceeded("1.0.0");
        markRollingBack("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 2, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 2).get(0).getState(),
                "the unfinished inverse row is kept as evidence");
    }

    /**
     * C13: every inverse operation succeeded and every forward row is compensated. R14a only
     * verifies and finalizes {@code ROLLED_BACK}, then the command ends: no inverse operation
     * runs, {@code compensated_by_attempt} is not rewritten, the next migration does not start
     * and the history row is not reset to {@code PENDING}.
     */
    @Test
    void testC13RollbackProvablyCompleteFinalizesRolledBackAndEndsCommand() {
        int[] inverseExecutions = {0};
        engine.registerExecutor("dropTable", (change, context, dialect) -> inverseExecutions[0]++);

        DbMigrationModel migration = migrationWithRollback("1.0.0",
                Collections.singletonList(createTable("f1", "c13_forward_t")),
                Collections.singletonList(dropTable("r1", "c13_forward_t")));
        seedPending(migration);
        markRunning("1.0.0");
        NopDbMigrationChange forward = insertChangeRow(migration, 0, LedgerStates.RUNNING,
                LedgerRunKind.APPLY, 1, 1);
        store.finishChange(forward, LedgerStates.SUCCEEDED, 0L, null, null);
        markSucceeded("1.0.0");
        markRollingBack("1.0.0");
        NopDbMigrationChange inverse = insertChangeRow(migration, 0, LedgerStates.RUNNING,
                LedgerRunKind.ROLLBACK, 2, 1);
        store.finishChange(inverse, LedgerStates.SUCCEEDED, 0L, null, null);
        store.markCompensated(forward, 2);

        DbMigrationModel next = migration("2.0.0", createTable("n1", "c13_next_t"));
        engine.migrate(context(migration, next));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.ROLLED_BACK, history.getState(), "the command ended before the reset");
        assertEquals(Integer.valueOf(2), history.getAttempt());
        assertEquals(Integer.valueOf(2), changeRows("1.0.0", 1).get(0).getCompensatedByAttempt(),
                "the compensation pointer is not rewritten by the finalize");
        assertEquals(0, inverseExecutions[0], "no inverse operation is executed by recovery");
        assertNull(history("2.0.0"), "R14a ends the command: the next migration is not processed");
        assertFalse(tableExists("c13_forward_t"), "the migration is not re-applied");
    }

    // ------------------------------------------------------------------
    // R14a: exact inverse set, import/baseline case and negative cases
    // ------------------------------------------------------------------

    @Test
    void testR14aImportBaselineRollbackWithoutForwardRows() {
        DbMigrationModel migration = migrationWithRollback("1.0.0",
                Collections.singletonList(createTable("f1", "r14a_forward_t")),
                Collections.singletonList(dropTable("r1", "r14a_forward_t")));
        seedPending(migration);
        executeSql("UPDATE nop_db_migration_history SET baseline = TRUE WHERE version = '1.0.0'");
        markRunning("1.0.0");
        markSucceeded("1.0.0");
        markRollingBack("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);

        engine.migrate(context(migration));

        assertEquals(LedgerStates.ROLLED_BACK, history("1.0.0").getState(),
                "an imported/baseline version without forward rows can prove the rollback");
    }

    @Test
    void testR14aInverseSetWithFewerRowsIsDirty() {
        DbMigrationModel migration = twoStepRollback("1.0.0");
        seedRollbackResidue(migration);
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testR14aInverseSetWithMoreRowsIsDirty() {
        DbMigrationModel migration = twoStepRollback("1.0.0");
        seedRollbackResidue(migration);
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);
        insertChangeRow(migration, 1, LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);
        NopDbMigrationChange extra = changeEntity(migration, 2, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 2, 1);
        extra.setChangeId("extra");
        store.insertChange(extra);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testR14aInverseSetInWrongOrderIsDirty() {
        DbMigrationModel migration = twoStepRollback("1.0.0");
        seedRollbackResidue(migration);
        // reverse(rollback changeset) is [r2, r1]; insert [r1, r2] instead
        NopDbMigrationChange first = changeEntity(migration, 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 2, 1);
        first.setChangeId(migration.getRollback().getChanges().get(0).getId());
        NopDbMigrationChange second = changeEntity(migration, 1, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 2, 1);
        second.setChangeId(migration.getRollback().getChanges().get(1).getId());
        store.insertChange(first);
        store.insertChange(second);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    /**
     * No forward rows is only legal when the history row proves an imported/baseline version.
     * An exact inverse set alone is not enough.
     */
    @Test
    void testR14aNoForwardRowsWithoutImportProofIsDirty() {
        DbMigrationModel migration = migrationWithRollback("1.0.0",
                Collections.singletonList(createTable("f1", "no_proof_forward_t")),
                Collections.singletonList(dropTable("r1", "no_proof_forward_t")));
        seedRollbackResidue(migration);
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // write surface: F1, no unit transaction, idempotency, reentrancy, fencing
    // ------------------------------------------------------------------

    /**
     * F1: the resume unit writes only change rows of the same attempt and the history terminal
     * state. It never allocates an attempt ({@code beginApply}), never resets the row to
     * {@code PENDING} and never starts/finishes a rollback.
     */
    @Test
    void testResumeUnitWritesOnlySameAttemptRowsAndNeverBeginsAnAttempt() {
        RecordingLedgerStore recording = new RecordingLedgerStore(jdbcTemplate, QS);
        MigrationEngine recordingEngine = engineWithStore(recording);
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "f1_t"));
        seedPending(migration);
        markRunning("1.0.0");

        recordingEngine.migrate(context(migration));

        List<String> writes = recording.getWrites();
        assertTrue(writes.contains("insertChange:c1"), writes.toString());
        assertTrue(writes.contains("finishChange:c1:SUCCEEDED"), writes.toString());
        assertTrue(writes.contains("finishApply:SUCCEEDED"), writes.toString());
        assertFalse(writes.toString().contains("beginApply"), writes.toString());
        assertFalse(writes.toString().contains("beginRollback"), writes.toString());
        assertFalse(writes.toString().contains("resetToPending"), writes.toString());
        assertEquals(Integer.valueOf(1), history("1.0.0").getAttempt());
        assertEquals(1, countRows("nop_db_migration_history"));
        assertEquals(1, changeRows("1.0.0", 1).size());
    }

    /**
     * The resume unit runs in a suspended scope and never opens a unit transaction on the
     * non-DDL-transaction dialect.
     */
    @Test
    void testRecoveryUsesNoUnitTransaction() {
        List<String> events = MigrationTransactionTestSupport.events();
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(transactionTemplate, events);
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "no_unit_t"));
        seedPending(migration);
        markRunning("1.0.0");

        MigrationContext context = context(migration);
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, recorder,
                querySpace -> dialect));
        engine.migrate(context);

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(0, recorder.getOpenedUnitCount(),
                "recovery never registers a migration unit transaction: " + events);
        assertTrue(events.stream().noneMatch(event -> event.contains("REQUIRES_NEW")), events.toString());
    }

    @Test
    void testRecoveryIsIdempotentOnSecondRun() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "idem_t"));
        seedPending(migration);
        markRunning("1.0.0");
        engine.migrate(context(migration));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());

        RecordingLedgerStore second = new RecordingLedgerStore(jdbcTemplate, QS);
        engineWithStore(second).migrate(context(migration));

        assertTrue(second.getWrites().isEmpty(),
                "the second run sees no residue and writes nothing: " + second.getWrites());
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
    }

    /**
     * A never-started change is executed exactly once by the resume unit; the next command
     * (no residue) does not execute it again.
     */
    @Test
    void testResumeExecutesNeverStartedChangeExactlyOnce() {
        int[] executions = {0};
        engine.registerExecutor("onceProbe", (change, context, dialect) -> executions[0]++);
        DbMigrationModel migration = migration("1.0.0", typedChange("c1", "onceProbe"));
        seedPending(migration);
        markRunning("1.0.0");

        engine.migrate(context(migration));
        assertEquals(1, executions[0]);

        engine.migrate(context(migration));
        assertEquals(1, executions[0], "an applied version is not executed again");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
    }

    /**
     * A DIRTY decision stops the command immediately: a later residue is not classified,
     * resumed or written.
     */
    @Test
    void testDirtyStopsBeforeLaterResidue() {
        DbMigrationModel unsafe = migration("1.0.0", sql("c1", "CREATE TABLE stop_a_t (id INT)"));
        seedPending(unsafe);
        markRunning("1.0.0");
        insertChangeRow(unsafe, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        DbMigrationModel laterSafe = migration("2.0.0", createTable("c2", "stop_b_t"));
        seedPending(laterSafe);
        markRunning("2.0.0");

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(unsafe, laterSafe)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, history("2.0.0").getState(),
                "the later residue is not processed after the DIRTY decision");
        assertTrue(changeRows("2.0.0", 1).isEmpty());
        assertFalse(tableExists("stop_b_t"));
    }

    /**
     * Reentrancy: a ledger write failure in the middle of recovery leaves the residue intact and
     * the next command converges to the same terminal state (no retry loop inside one command).
     */
    @Test
    void testRecoveryConvergesAfterMidWriteFailure() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "reentrant_t"));
        executeSql("CREATE TABLE reentrant_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        FailingAlreadySatisfiedStore failing = new FailingAlreadySatisfiedStore(jdbcTemplate, QS);
        assertThrows(NopException.class,
                () -> engineWithStore(failing).migrate(context(migration)));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState(), "the residue is preserved");
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());

        engine.migrate(context(migration));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.ALREADY_SATISFIED, changeRows("1.0.0", 1).get(0).getState());
    }

    /**
     * Fencing: a write built from a stale observation gets zero rows and a typed conflict; it
     * never overwrites the newer state.
     */
    @Test
    void testFencingStaleHistoryAndChangeWritesAreTypedConflicts() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "fence_t"));
        executeSql("CREATE TABLE fence_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        engine.migrate(context(migration));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());

        NopException historyConflict = assertThrows(NopException.class,
                () -> store.finishApply("1.0.0", 1, LedgerStates.DIRTY, 0L, "stale", "stale write"));
        assertEquals(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION.getErrorCode(),
                historyConflict.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState(),
                "the stale history write does not overwrite the newer state");

        NopDbMigrationChange stale = store.getLedgerModel().newChangeEntity();
        stale.setVersion("1.0.0");
        stale.setAttempt(1);
        stale.setChangeId("c1");
        stale.setState(LedgerStates.RUNNING);
        NopException changeConflict = assertThrows(NopException.class,
                () -> store.finishChange(stale, LedgerStates.SUCCEEDED, 0L, null, null));
        assertEquals(ERR_DB_MIGRATION_CHANGE_CONCURRENT_MODIFICATION.getErrorCode(),
                changeConflict.getErrorCode());
        assertEquals(LedgerStates.SUCCEEDED, changeRows("1.0.0", 1).get(0).getState());
    }

    /**
     * P1: a history checksum that does not match the current model is not resumed: {@code DIRTY}
     * with zero additional execution.
     */
    @Test
    void testP1ChecksumMismatchIsDirtyWithoutExecution() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "p1_t"));
        seedPending(migration);
        markRunning("1.0.0");
        executeSql("UPDATE nop_db_migration_history SET checksum = 'stale-checksum' WHERE version = '1.0.0'");

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("p1_t"), "no change is executed when the model identity is unproven");
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("ledgerChecksum"),
                String.valueOf(error.getParam(ARG_DETAIL)));
    }

    @Test
    void testP1NotComparableChecksumVersionIsDirtyWithoutExecution() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "p1_legacy_t"));
        seedPending(migration);
        markRunning("1.0.0");
        executeSql("UPDATE nop_db_migration_history SET checksum_version = 'LEGACY_UNKNOWN' "
                + "WHERE version = '1.0.0'");

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("p1_legacy_t"), "an uncomparable checksum is never assumed to match");
    }

    /**
     * P3/F11: a migration that does not match the current context is never executed by the
     * resume unit; the residue is only classified and becomes {@code DIRTY}.
     */
    @Test
    void testP3FilteredMigrationIsNeverResumed() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "p3_filtered_t"));
        migration.setContexts("prod");
        seedPending(migration);
        markRunning("1.0.0");

        MigrationContext context = context(migration);
        context.setContext("test");
        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("p3_filtered_t"), "a filtered migration is never executed by recovery");
    }

    // ------------------------------------------------------------------
    // true-transaction dialect (forced capability): ledger-only finalization
    // ------------------------------------------------------------------

    /**
     * F3: on a DDL-transaction capable dialect an unfinished change row is {@code DIRTY}, even
     * when its guard would be satisfied. The override only changes the capability query; it
     * makes no claim about a real DDL transaction.
     */
    @Test
    void testTrueDialectUnfinishedChangeIsDirtyWithoutExecution() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "true_unfinished_t"));
        executeSql("CREATE TABLE true_unfinished_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(true, migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testTrueDialectCompleteAttemptFinalizesSucceeded() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "true_complete_t"));
        executeSql("CREATE TABLE true_complete_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        engine.migrate(context(true, migration));

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
    }

    @Test
    void testTrueDialectTerminalButIncompleteIsDirty() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "true_prefix_t"), createTable("c2", "true_missing_t"));
        executeSql("CREATE TABLE true_prefix_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(true, migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertFalse(tableExists("true_missing_t"), "a true dialect is never resumed");
    }

    // ------------------------------------------------------------------
    // resume failure rules (F9/F10)
    // ------------------------------------------------------------------

    /**
     * F10: a real failure inside the resume unit records the change as {@code FAILED}, the
     * remaining changes as {@code SKIPPED} and the history row as {@code DIRTY} (never
     * {@code FAILED}).
     */
    @Test
    void testResumeExecutionFailureRecordsChangeFailedAndHistoryDirty() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "resume_prefix_t"),
                sql("c2", "CREATE TABLE broken_resume_t (id INT"),
                createTable("c3", "resume_after_t"));
        executeSql("CREATE TABLE resume_prefix_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState(), "recovery never writes history FAILED");
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 1);
        assertEquals(3, rows.size());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(0).getState());
        assertEquals(LedgerStates.FAILED, rows.get(1).getState());
        assertEquals(LedgerStates.SKIPPED, rows.get(2).getState());
        assertFalse(tableExists("resume_after_t"));
    }

    /**
     * F9: a typed duplicate-object failure whose guard proves the effect is recorded as
     * {@code ALREADY_SATISFIED}, not {@code FAILED}, and the resume unit continues.
     */
    @Test
    void testDuplicateObjectFailureWithSatisfiedGuardRecordsAlreadySatisfied() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("dupProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> guard.existsTable(null, "dup_probe_t")
                        ? GuardOutcome.satisfied("table dup_probe_t exists")
                        : GuardOutcome.unsatisfied(),
                context -> {
                    executions[0]++;
                    context.getJdbcTemplate().executeUpdate(SQL.begin()
                            .append("CREATE TABLE dup_probe_t (id INT)").end());
                    throw new NopException(DaoErrors.ERR_SQL_DUPLICATE_KEY);
                }));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "dupProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");

        engine.migrate(context(migration));

        assertEquals(1, executions[0], "the failed statement ran exactly once");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.ALREADY_SATISFIED, changeRows("1.0.0", 1).get(0).getState(),
                "the typed duplicate-object error plus a satisfied guard is not a failure");
        assertTrue(tableExists("dup_probe_t"));
    }

    /**
     * F9 also classifies the SQLState of the translated JDBC error (never its text): H2 reports
     * "table already exists" as a typed JDBC error carrying the state, and the guard then
     * proves the effect.
     */
    @Test
    void testDuplicateObjectSqlStateIsClassified() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("dupStateProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> guard.existsTable(null, "dup_state_t")
                        ? GuardOutcome.satisfied("table dup_state_t exists")
                        : GuardOutcome.unsatisfied(),
                context -> {
                    executions[0]++;
                    context.getJdbcTemplate().executeUpdate(SQL.begin()
                            .append("CREATE TABLE dup_state_t (id INT)").end());
                    // the second creation is the real duplicate-object failure of the database
                    context.getJdbcTemplate().executeUpdate(SQL.begin()
                            .append("CREATE TABLE dup_state_t (id INT)").end());
                }));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "dupStateProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");

        engine.migrate(context(migration));

        assertEquals(1, executions[0]);
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.ALREADY_SATISFIED, changeRows("1.0.0", 1).get(0).getState(),
                "the database duplicate-object error is classified by its typed state");
    }

    // ------------------------------------------------------------------
    // no blind replay: unsafe residues execute zero business statements
    // ------------------------------------------------------------------

    @Test
    void testR5SqlResidueNeverReplays() {
        DbMigrationModel migration = migration("1.0.0", sql("c1", "CREATE TABLE replay_sql_t (id INT)"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertFalse(tableExists("replay_sql_t"), "a sql residue is never replayed");
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testR5DataChangeResidueNeverReplays() {
        int[] executions = {0};
        engine.registerExecutor("dataProbe", (change, context, dialect) -> executions[0]++);
        DbMigrationModel migration = migration("1.0.0", typedChange("c1", "dataProbe"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(0, executions[0]);
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testR8MultiStatementResidueNeverExecutes() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("multiProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.MULTI_STATEMENT),
                guard -> GuardOutcome.unsatisfied(), context -> executions[0]++));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "multiProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(0, executions[0]);
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testR4UnknownGuardNeverExecutes() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("unknownProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> GuardOutcome.unknown("metadata unavailable"), context -> executions[0]++));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "unknownProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(0, executions[0], "UNKNOWN is never replayable evidence");
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    @Test
    void testR4ConflictGuardNeverExecutes() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("conflictProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> GuardOutcome.conflict("expected A", "actual B"), context -> executions[0]++));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "conflictProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(0, executions[0]);
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(Integer.valueOf(1), error.getParam(ARG_ATTEMPT));
        assertNotNull(error.getParam(ARG_REPAIR_OPTIONS), "the blocking error carries repair options");
    }

    // ------------------------------------------------------------------
    // wiring: scan -> recovery action -> normal migration
    // ------------------------------------------------------------------

    @Test
    void testRecoveryRunsAfterScanAndBeforeNormalMigration() {
        List<String> events = new ArrayList<>();
        MigrationEngine recordingEngine = new MigrationEngine() {
            @Override
            protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore ledgerStore) {
                return new MigrationRecoveryGate(ledgerStore, getHandlerRegistry()) {
                    @Override
                    public MigrationRecoveryScan scan() {
                        events.add("scan");
                        return super.scan();
                    }
                };
            }
        };
        recordingEngine.registerExecutor("sql",
                (change, context, dialect) -> events.add("exec:" + ((DbChangeModel) change).getId()));

        DbMigrationModel residue = migration("1.0.0", sql("c1", "SELECT 1"));
        seedPending(residue);
        markRunning("1.0.0");
        DbMigrationModel next = migration("2.0.0", sql("n1", "SELECT 1"));

        recordingEngine.migrate(context(residue, next));

        assertEquals(Arrays.asList("scan", "exec:c1", "exec:n1"), events,
                "the recovery action runs after the scan and before the normal migration loop");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, history("2.0.0").getState());
    }

    // ------------------------------------------------------------------
    // ledger fixtures
    // ------------------------------------------------------------------

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private NopDbMigrationHistory seedPending(DbMigrationModel migration) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(migration.getVersion());
        row.setState(LedgerStates.PENDING);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + migration.getVersion());
        row.setType("VERSIONED");
        row.setChecksum(MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        return row;
    }

    private void markRunning(String version) {
        store.beginApply(version, LedgerStates.PENDING, 0, false, Collections.emptyMap());
    }

    private void markSucceeded(String version) {
        store.finishApply(version, 1, LedgerStates.SUCCEEDED, 0L, null, null);
    }

    private void markRollingBack(String version) {
        store.beginRollback(version, 1, Collections.emptyMap());
    }

    private void markDirty(String version) {
        NopDbMigrationHistory row = store.loadHistory(version);
        if (LedgerStates.PENDING.equals(row.getState())) {
            markRunning(version);
            row = store.loadHistory(version);
        }
        store.finishApply(version, row.getAttempt(), LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    private void seedRollbackResidue(DbMigrationModel migration) {
        seedPending(migration);
        markRunning(migration.getVersion());
        markSucceeded(migration.getVersion());
        markRollingBack(migration.getVersion());
    }

    private NopDbMigrationChange insertChangeRow(DbMigrationModel migration, int order, String state,
                                                 LedgerRunKind runKind, int attempt, int applyAttempt) {
        NopDbMigrationChange row = changeEntity(migration, order, state, runKind, attempt, applyAttempt);
        store.insertChange(row);
        return row;
    }

    private NopDbMigrationChange changeEntity(DbMigrationModel migration, int order, String state,
                                              LedgerRunKind runKind, int attempt, int applyAttempt) {
        DbChangeModel modelChange = modelChange(migration, runKind, order);
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(migration.getVersion());
        row.setAttempt(attempt);
        row.setChangeId(modelChange.getId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(modelChange.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(
                MigrationChecksumAlgorithms.currentVersion(), modelChange));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledOn(LocalDateTime.now());
        return row;
    }

    private DbChangeModel modelChange(DbMigrationModel migration, LedgerRunKind runKind, int order) {
        if (runKind == LedgerRunKind.ROLLBACK) {
            List<DbChangeModel> rollback = migration.getRollback().getChanges();
            int reversed = rollback.size() - 1 - order;
            return rollback.get(Math.max(0, reversed));
        }
        List<DbChangeModel> changeset = migration.getChangeset();
        return changeset.get(Math.min(order, changeset.size() - 1));
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private List<NopDbMigrationChange> changeRows(String version, int attempt) {
        return store.loadChanges(version, attempt);
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        return context(false, migrations);
    }

    private MigrationContext context(boolean ddlTransaction, DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(ddlTransaction
                ? MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, transactionTemplate,
                        querySpace -> MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true))
                : jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private MigrationEngine engineWithStore(MigrationLedgerStore ledgerStore) {
        return new MigrationEngine() {
            @Override
            protected MigrationHistoryManager newHistoryManager(MigrationContext migrationContext) {
                return new MigrationHistoryManager(migrationContext.getJdbcTemplate(),
                        migrationContext.getQuerySpace()) {
                    @Override
                    public MigrationLedgerStore getLedgerStore() {
                        return ledgerStore;
                    }
                };
            }
        };
    }

    // ------------------------------------------------------------------
    // migration models
    // ------------------------------------------------------------------

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private DbMigrationModel migrationWithRollback(String version, List<DbChangeModel> changes,
                                                   List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = migration(version, changes.toArray(new DbChangeModel[0]));
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(new ArrayList<>(rollbackChanges));
        migration.setRollback(rollback);
        return migration;
    }

    private DbMigrationModel twoStepRollback(String version) {
        return migrationWithRollback(version,
                Arrays.asList(createTable("f1", "two_step_a_t"), createTable("f2", "two_step_b_t")),
                Arrays.asList(dropTable("r1", "two_step_a_t"), dropTable("r2", "two_step_b_t")));
    }

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    private SqlChange sql(String id, String type, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType(type);
        change.setBody(body);
        return change;
    }

    private SqlChange typedChange(String id, String type) {
        return sql(id, type, "SELECT 1");
    }

    private CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType("dropTable");
        change.setName(tableName);
        return change;
    }

    private static ChangeDeclarations declarations(GuardKind guardKind, ReplayClass replayClass,
                                                   Atomicity atomicity) {
        return new ChangeDeclarations(guardKind, replayClass, atomicity,
                Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE);
    }

    // ------------------------------------------------------------------
    // test handlers and ledger store wrappers
    // ------------------------------------------------------------------

    /**
     * Execution-only handler with fully explicit declarations: it reaches every guard and
     * atomicity value without inventing a production change type. The execution counter proves
     * that an unsafe residue never runs a business statement.
     */
    private static final class TestHandler implements IMigrationChangeHandler, IExecutionOnlyProbe {
        private final String changeType;
        private final ChangeDeclarations declarations;
        private final Function<GuardEvaluationContext, GuardOutcome> guard;
        private final Consumer<MigrationContext> execution;

        TestHandler(String changeType, ChangeDeclarations declarations,
                    Function<GuardEvaluationContext, GuardOutcome> guard,
                    Consumer<MigrationContext> execution) {
            this.changeType = changeType;
            this.declarations = declarations;
            this.guard = guard;
            this.execution = execution;
        }

        @Override
        public String getChangeType() {
            return changeType;
        }

        @Override
        public Class<? extends AbstractComponentModel> getChangeModelClass() {
            return DbChangeModel.class;
        }

        @Override
        public ChangeDeclarations getDeclarations() {
            return declarations;
        }

        @Override
        public void validate(DbChangeModel change, MigrationRenderContext context) {
            // execution-only: nothing to validate
        }

        @Override
        public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
            throw new AssertionError("the test handler never renders");
        }

        @Override
        public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
            return guard.apply(context);
        }

        @Override
        public boolean isExecutionOnlyProbe() {
            return true;
        }

        @Override
        public void executeProbe(DbChangeModel change, MigrationContext context) {
            execution.accept(context);
        }
    }

    /**
     * Records every ledger write of one command, so the recovery write surface can be asserted
     * exactly (no new attempt, no reset, no rollback start, no deletion).
     */
    private static final class RecordingLedgerStore extends MigrationLedgerStore {
        private final List<String> writes = new ArrayList<>();

        RecordingLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        List<String> getWrites() {
            return writes;
        }

        @Override
        public int beginApply(String version, String expectedState, int expectedAttempt,
                              boolean repeatable, Map<String, Object> metadata) {
            writes.add("beginApply");
            return super.beginApply(version, expectedState, expectedAttempt, repeatable, metadata);
        }

        @Override
        public void finishApply(String version, int attempt, String terminalState, long executionTime,
                                String errorCode, String errorMessage) {
            writes.add("finishApply:" + terminalState);
            super.finishApply(version, attempt, terminalState, executionTime, errorCode, errorMessage);
        }

        @Override
        public int beginRollback(String version, int expectedAttempt, Map<String, Object> metadata) {
            writes.add("beginRollback");
            return super.beginRollback(version, expectedAttempt, metadata);
        }

        @Override
        public void finishRollback(String version, int attempt, String terminalState,
                                   long executionTime, String errorCode, String errorMessage) {
            writes.add("finishRollback:" + terminalState);
            super.finishRollback(version, attempt, terminalState, executionTime, errorCode, errorMessage);
        }

        @Override
        public void resetToPending(String version, int attempt) {
            writes.add("resetToPending");
            super.resetToPending(version, attempt);
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            writes.add("insertChange:" + row.getChangeId());
            super.insertChange(row);
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            writes.add("finishChange:" + row.getChangeId() + ":" + newState);
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
        }
    }

    /**
     * Fails once when the recovery tries to record {@code ALREADY_SATISFIED}: the residue stays
     * untouched and the next command must converge.
     */
    private static final class FailingAlreadySatisfiedStore extends MigrationLedgerStore {
        private boolean failed;

        FailingAlreadySatisfiedStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            if (!failed && LedgerStates.ALREADY_SATISFIED.equals(newState)) {
                failed = true;
                throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
            }
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
        }
    }
}
