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
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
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
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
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

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_DECISION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_MARK_APPLIED_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code repair --resume} (plan Phase 1, D2/D15):
 *
 * <ul>
 *   <li>{@code RUNNING} history reuses the existing WI7 resume unit (same attempt);</li>
 *   <li>{@code FAILED}/{@code DIRTY} open a new APPLY attempt through the repair edge and replay
 *       the whole changeset from index 0 (a successful change only evaluates its guard and is
 *       recorded {@code ALREADY_SATISFIED});</li>
 *   <li>the first incomplete change is retried exactly once, only under the explicit-retry
 *       rules; the automatic {@code migrate} preamble still does not retry;</li>
 *   <li>{@code R12} is reported, never finalized by {@code --resume};</li>
 *   <li>every new attempt comes from the unified allocator.</li>
 * </ul>
 */
class TestRepairResume extends AbstractMigrationTestCase {

    private static final String QS = "default";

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
    // RUNNING: the existing resume unit, same attempt
    // ------------------------------------------------------------------

    @Test
    void testRunningResidueResumesSameAttempt() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_r2_t"));
        seedPending(migration);
        markRunning("1.0.0");

        MigrationRepairResult result = engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"),
                context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(1), history.getAttempt(), "a RUNNING row is resumed in the same attempt");
        assertEquals(RepairOption.Kind.RESUME, result.getAction());
        assertEquals(LedgerStates.RUNNING, result.getSourceState());
        assertEquals(LedgerStates.SUCCEEDED, result.getTerminalState());
        assertTrue(tableExists("resume_r2_t"));
    }

    @Test
    void testRunningResidueContinuesAtNextUnstartedChange() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "resume_r13_a_t"), createTable("c2", "resume_r13_b_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(1), history.getAttempt());
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 1);
        assertEquals(2, rows.size());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(0).getState(), "the existing result row is kept");
        assertEquals(LedgerStates.SUCCEEDED, rows.get(1).getState());
        assertTrue(tableExists("resume_r13_b_t"));
    }

    // ------------------------------------------------------------------
    // FAILED / DIRTY: a new APPLY attempt replaying the whole changeset (B1)
    // ------------------------------------------------------------------

    @Test
    void testDirtyAttemptOpensNewAttemptAndReplaysFromIndexZero() {
        DbMigrationModel migration = migration("1.0.0",
                createTable("c1", "resume_b1_a_t"), createTable("c2", "resume_b1_b_t"));
        executeSql("CREATE TABLE resume_b1_a_t (id INT)");
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(2), history.getAttempt(),
                "the repair edge opens a new APPLY attempt allocated by max+1");
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 2);
        assertEquals(2, rows.size(), "the new attempt covers the whole changeset from index 0");
        assertEquals(Integer.valueOf(0), rows.get(0).getChangeOrder());
        assertEquals(LedgerStates.ALREADY_SATISFIED, rows.get(0).getState(),
                "a previously successful change is only guard-evaluated, never executed again");
        assertEquals(Integer.valueOf(1), rows.get(1).getChangeOrder());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(1).getState());
        assertTrue(tableExists("resume_b1_b_t"));
    }

    @Test
    void testFailedAttemptIsRetriedInANewAttempt() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_failed_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markFailed("1.0.0");

        engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration));

        NopDbMigrationHistory history = history("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(2), history.getAttempt());
        assertTrue(tableExists("resume_failed_t"));
    }

    @Test
    void testRepeatableResumePassesRepeatableTrue() {
        DbMigrationModel migration = migration("R__repair_resume",
                createTable("c1", "resume_rep_t"), createTable("c2", "resume_rep_t2"));
        executeSql("CREATE TABLE resume_rep_t (id INT)");
        seedPending(migration);
        markRunning("R__repair_resume");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markDirty("R__repair_resume");

        RecordingAttemptStore recording = new RecordingAttemptStore(jdbcTemplate, QS);
        engineWithStore(recording).repair(
                request(RepairOption.Kind.RESUME, "R__repair_resume"), context(migration));

        assertEquals(List.of(Boolean.TRUE), recording.getRepairRepeatable(),
                "an R__ resume passes repeatable=true to the state machine");
        NopDbMigrationHistory history = history("R__repair_resume");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(2), history.getAttempt());
    }

    // ------------------------------------------------------------------
    // explicit retry (D15) vs the automatic preamble
    // ------------------------------------------------------------------

    @Test
    void testExplicitRetryExecutesExactlyOnce() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("retryProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> GuardOutcome.unsatisfied(), context -> executions[0]++));

        DbMigrationModel migration = migration("1.0.0", sql("c1", "retryProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration));

        assertEquals(1, executions[0], "the explicit retry executes the guarded change exactly once");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testAutomaticPreambleStillDoesNotRetry() {
        int[] executions = {0};
        engine.overrideHandler(new TestHandler("retryProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> GuardOutcome.unsatisfied(), context -> executions[0]++));

        DbMigrationModel migration = migration("1.0.0", sql("c1", "retryProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));

        assertEquals(ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), error.getErrorCode());
        assertEquals(0, executions[0], "the automatic recovery never retries (WI7 adjudication)");
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // B1 regression: a crash in the middle of a resume
    // ------------------------------------------------------------------

    @Test
    void testResumeAfterCrashDoesNotRepeatOrOvershoot() {
        int[] counts = {0, 0, 0};
        boolean[] crashGuardSatisfied = {false};
        engine.overrideHandler(new TestHandler("crashProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> {
                    if ("c1".equals(guard.getChangeId())) {
                        return GuardOutcome.satisfied("seeded success");
                    }
                    if ("c2".equals(guard.getChangeId())) {
                        return crashGuardSatisfied[0]
                                ? GuardOutcome.satisfied("effect reached before the crash")
                                : GuardOutcome.unsatisfied();
                    }
                    return GuardOutcome.unsatisfied();
                },
                change -> {
                    if ("c2".equals(((DbChangeModel) change).getId())) {
                        counts[1]++;
                        crashGuardSatisfied[0] = true;
                        throw new AssertionError("simulated crash after the statement");
                    }
                    if ("c3".equals(((DbChangeModel) change).getId())) {
                        counts[2]++;
                    }
                }));

        DbMigrationModel migration = migration("1.0.0",
                sql("c1", "crashProbe", "SELECT 1"), sql("c2", "crashProbe", "SELECT 1"),
                sql("c3", "crashProbe", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        assertThrows(AssertionError.class, () -> engine.repair(
                request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));
        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState(),
                "the crash leaves the new attempt RUNNING");
        assertEquals(Integer.valueOf(2), history("1.0.0").getAttempt());

        engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration));

        assertEquals(0, counts[0], "the seeded success is never executed");
        assertEquals(1, counts[1], "the change interrupted by the crash is not executed twice");
        assertEquals(1, counts[2], "the resume continues after the crashed position, it does not overshoot");
        List<NopDbMigrationChange> rows = changeRows("1.0.0", 2);
        assertEquals(3, rows.size());
        for (int i = 0; i < rows.size(); i++) {
            assertEquals(Integer.valueOf(i), rows.get(i).getChangeOrder(),
                    "the attempt has no position gap");
        }
        assertEquals(LedgerStates.ALREADY_SATISFIED, rows.get(1).getState());
        assertEquals(LedgerStates.SUCCEEDED, rows.get(2).getState());
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // M5: R12 is reported, never finalized by --resume
    // ------------------------------------------------------------------

    @Test
    void testDirtyCompleteAttemptReportsMarkApplied() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_m5_a_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        NopException error = assertThrows(NopException.class, () -> engine.repair(
                request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(ERR_DB_MIGRATION_REPAIR_MARK_APPLIED_REQUIRED.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState(),
                "the repair never performs DIRTY -> SUCCEEDED on its own");
        assertEquals(Integer.valueOf(1), history("1.0.0").getAttempt());
        assertEquals(1, changeRows("1.0.0", 1).size());
        assertFalse(tableExists("resume_m5_a_t"), "the report executes nothing");
    }

    @Test
    void testFailedCompleteAttemptCreatesNoEmptyAttempt() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_m5_b_t"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        markFailed("1.0.0");

        NopException error = assertThrows(NopException.class, () -> engine.repair(
                request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(ERR_DB_MIGRATION_REPAIR_DECISION_REQUIRED.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.FAILED, history("1.0.0").getState());
        assertEquals(Integer.valueOf(1), history("1.0.0").getAttempt(),
                "no empty attempt is allocated");
        assertEquals(1, changeRows("1.0.0", 1).size());
        assertTrue(changeRows("1.0.0", 2).isEmpty(), "no attempt 2 row exists");
    }

    // ------------------------------------------------------------------
    // B2: one attempt allocator for APPLY / ROLLBACK / compensation rows
    // ------------------------------------------------------------------

    @Test
    void testAttemptAllocatorJumpsOverHigherRollbackAttemptRows() {
        DbMigrationModel migration = migration("R__allocator", createTable("c1", "resume_alloc_t"));
        migration.setRollback(new RollbackDefinition());
        migration.getRollback().setChanges(new ArrayList<>(List.of(createTable("r1", "resume_alloc_t"))));

        NopDbMigrationHistory seed = pendingSeed(migration);
        seed.setAttempt(1);
        seed.setApplyAttempt(1);
        seed.setState(LedgerStates.SUCCEEDED);
        seed.setChecksum("stale-checksum");
        store.insertHistoryIfAbsent(seed);
        NopDbMigrationChange apply = changeEntity(migration, 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1);
        store.insertChange(apply);
        NopDbMigrationChange compensation = changeEntity(migration, 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.ROLLBACK, 2, 1);
        compensation.setChangeId("inverse-1");
        store.insertChange(compensation);

        engine.migrate(context(migration));

        NopDbMigrationHistory history = history("R__allocator");
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(Integer.valueOf(3), history.getAttempt(),
                "max(history.attempt=1, change attempt=2) + 1");
        for (NopDbMigrationChange row : changeRows("R__allocator", 3)) {
            assertEquals(LedgerRunKind.APPLY.name(), row.getRunKind(),
                    "loadChanges never mixes APPLY and ROLLBACK rows of different attempts");
        }
        assertEquals(LedgerRunKind.ROLLBACK.name(), changeRows("R__allocator", 2).get(0).getRunKind());
    }

    // ------------------------------------------------------------------
    // unsafe cases: typed rejection, zero writes
    // ------------------------------------------------------------------

    @Test
    void testNoGuardChangeIsRejected() {
        DbMigrationModel migration = migration("1.0.0", sql("c1", "SELECT 1"));
        seedRunningWithRunningChange(migration);

        assertUnsafe(() -> engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertEquals(Integer.valueOf(1), history("1.0.0").getAttempt());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testDirtyAttemptWithUnguardedFailedChangeIsRejected() {
        DbMigrationModel migration = migration("1.0.0", sql("c1", "SELECT 1"));
        seedPending(migration);
        markRunning("1.0.0");
        insertChangeRow(migration, 0, LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        markDirty("1.0.0");

        assertUnsafe(() -> engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState());
        assertEquals(Integer.valueOf(1), history("1.0.0").getAttempt());
        assertEquals(LedgerStates.FAILED, changeRows("1.0.0", 1).get(0).getState());
        assertTrue(changeRows("1.0.0", 2).isEmpty(), "no new attempt is allocated");
    }

    @Test
    void testMultiStatementChangeIsRejected() {
        engine.overrideHandler(new TestHandler("multiProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.MULTI_STATEMENT),
                guard -> GuardOutcome.unsatisfied(), context -> {
        }));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "multiProbe", "SELECT 1"));
        seedRunningWithRunningChange(migration);

        assertUnsafe(() -> engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testDataChangeWithoutGuardIsRejected() {
        InsertDataChange data = new InsertDataChange();
        data.setId("c1");
        data.setType("insertData");
        DbMigrationModel migration = migration("1.0.0", data);
        seedRunningWithRunningChange(migration);

        assertUnsafe(() -> engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertEquals(LedgerStates.RUNNING, changeRows("1.0.0", 1).get(0).getState());
    }

    @Test
    void testUnknownGuardIsRejected() {
        engine.overrideHandler(new TestHandler("unknownProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> GuardOutcome.unknown("no metadata"), context -> {
        }));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "unknownProbe", "SELECT 1"));
        seedRunningWithRunningChange(migration);

        assertUnsafe(() -> engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
    }

    @Test
    void testConflictGuardIsRejected() {
        engine.overrideHandler(new TestHandler("conflictProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> GuardOutcome.conflict("expected one", "actual other"), context -> {
        }));
        DbMigrationModel migration = migration("1.0.0", sql("c1", "conflictProbe", "SELECT 1"));
        seedRunningWithRunningChange(migration);

        assertUnsafe(() -> engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
    }

    @Test
    void testModelIdentityMismatchIsRejected() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_identity_t"));
        seedPending(migration);
        markRunning("1.0.0");
        NopDbMigrationChange row = changeEntity(migration, 0, LedgerStates.SUCCEEDED,
                LedgerRunKind.APPLY, 1, 1);
        row.setChangeId("not-in-the-model");
        store.insertChange(row);

        NopException error = assertThrows(NopException.class, () -> engine.repair(
                request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(ERR_DB_MIGRATION_LEDGER_INCONSISTENT.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertEquals(1, changeRows("1.0.0", 1).size());
    }

    @Test
    void testP1ChecksumMismatchIsRejected() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_p1_t"));
        seedPending(migration);
        SQL update = SQL.begin()
                .sql("UPDATE nop_db_migration_history SET checksum = ? WHERE version = ?",
                        "wrong-checksum", "1.0.0").end();
        jdbcTemplate.executeUpdate(update);
        markRunning("1.0.0");

        NopException error = assertThrows(NopException.class, () -> engine.repair(
                request(RepairOption.Kind.RESUME, "1.0.0"), context(migration)));

        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertTrue(changeRows("1.0.0", 1).isEmpty());
    }

    @Test
    void testTrueDdlTransactionDialectIsRejected() {
        DbMigrationModel migration = migration("1.0.0", createTable("c1", "resume_true_t"));
        seedPending(migration);
        markRunning("1.0.0");

        MigrationContext context = context(migration);
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate,
                transactionTemplate, querySpace ->
                        MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true)));

        NopException error = assertThrows(NopException.class, () -> engine.repair(
                request(RepairOption.Kind.RESUME, "1.0.0"), context));

        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode());
        assertEquals(LedgerStates.RUNNING, history("1.0.0").getState());
        assertTrue(changeRows("1.0.0", 1).isEmpty(), "no change row is written on a true dialect");
        assertFalse(tableExists("resume_true_t"));
    }

    // ------------------------------------------------------------------
    // end to end: migrate DIRTY -> repair --resume -> next migrate
    // ------------------------------------------------------------------

    @Test
    void testMigrateDirtyRepairResumeThenMigrateIsANoOp() {
        int[] counts = {0, 0};
        boolean[] firstDone = {false};
        boolean[] secondSucceeded = {false};
        boolean[] firstFailureDone = {false};
        engine.overrideHandler(new TestHandler("flakyProbe",
                declarations(GuardKind.EXISTS, ReplayClass.GUARDED, Atomicity.SINGLE_STATEMENT),
                guard -> {
                    if ("c1".equals(guard.getChangeId())) {
                        return firstDone[0] ? GuardOutcome.satisfied("first change succeeded")
                                : GuardOutcome.unsatisfied();
                    }
                    return secondSucceeded[0] ? GuardOutcome.satisfied("second change succeeded")
                            : GuardOutcome.unsatisfied();
                },
                change -> {
                    String id = ((DbChangeModel) change).getId();
                    if ("c1".equals(id)) {
                        counts[0]++;
                        firstDone[0] = true;
                    } else {
                        counts[1]++;
                        if (!firstFailureDone[0]) {
                            firstFailureDone[0] = true;
                            throw new IllegalStateException("simulated first failure of c2");
                        }
                        secondSucceeded[0] = true;
                    }
                }));

        DbMigrationModel migration = migration("1.0.0",
                sql("c1", "flakyProbe", "SELECT 1"), sql("c2", "flakyProbe", "SELECT 1"));

        assertThrows(IllegalStateException.class, () -> engine.migrate(context(migration)),
                "the probe failure is rethrown unchanged after the DIRTY terminal state is written");
        assertEquals(LedgerStates.DIRTY, history("1.0.0").getState(),
                "a failure with a successful prefix is DIRTY");

        engine.repair(request(RepairOption.Kind.RESUME, "1.0.0"), context(migration));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(Integer.valueOf(2), history("1.0.0").getAttempt());
        assertEquals(1, counts[0], "the successful prefix is not executed again");
        assertEquals(2, counts[1], "the failed change ran once and the retry ran once");

        engine.migrate(context(migration));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(Integer.valueOf(2), history("1.0.0").getAttempt(), "the next migrate is a no-op");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertUnsafe(org.junit.jupiter.api.function.Executable executable) {
        NopException error = assertThrows(NopException.class, executable);
        assertEquals(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE.getErrorCode(), error.getErrorCode(),
                "an unsafe resume is a typed rejection: " + error);
    }

    private void seedRunningWithRunningChange(DbMigrationModel migration) {
        seedPending(migration);
        markRunning(migration.getVersion());
        insertChangeRow(migration, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
    }

    private MigrationRepairRequest request(RepairOption.Kind action, String version) {
        return MigrationRepairRequest.of(action, version);
    }

    private NopDbMigrationHistory pendingSeed(DbMigrationModel migration) {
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
        return row;
    }

    private void seedPending(DbMigrationModel migration) {
        store.insertHistoryIfAbsent(pendingSeed(migration));
    }

    private void markRunning(String version) {
        store.beginApply(version, LedgerStates.PENDING, 0, false, Collections.emptyMap());
    }

    private void markDirty(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.DIRTY, 0L, "test", "constructed dirty");
    }

    private void markFailed(String version) {
        NopDbMigrationHistory row = history(version);
        store.finishApply(version, row.getAttempt(), LedgerStates.FAILED, 0L, "test", "constructed failed");
    }

    private NopDbMigrationHistory history(String version) {
        return store.loadHistory(version);
    }

    private List<NopDbMigrationChange> changeRows(String version, int attempt) {
        return store.loadChanges(version, attempt);
    }

    private NopDbMigrationChange insertChangeRow(DbMigrationModel migration, int order, String state,
                                                 LedgerRunKind runKind, int attempt, int applyAttempt) {
        NopDbMigrationChange row = changeEntity(migration, order, state, runKind, attempt, applyAttempt);
        store.insertChange(row);
        return row;
    }

    private NopDbMigrationChange changeEntity(DbMigrationModel migration, int order, String state,
                                              LedgerRunKind runKind, int attempt, int applyAttempt) {
        DbChangeModel modelChange = runKind == LedgerRunKind.ROLLBACK
                ? migration.getRollback().getChanges().get(order)
                : migration.getChangeset().get(order);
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

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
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

    private static ChangeDeclarations declarations(GuardKind guardKind, ReplayClass replayClass,
                                                   Atomicity atomicity) {
        return new ChangeDeclarations(guardKind, replayClass, atomicity,
                Reversibility.IMPOSSIBLE, null, BeforeImageRequirement.NONE);
    }

    /**
     * Execution-only handler with fully explicit declarations (the same seam used by the WI7
     * recovery tests): it reaches every guard/atomicity value without inventing a production
     * change type, and its execution counter proves whether a statement ran.
     */
    private static final class TestHandler implements IMigrationChangeHandler, IExecutionOnlyProbe {
        private final String changeType;
        private final ChangeDeclarations declarations;
        private final Function<GuardEvaluationContext, GuardOutcome> guard;
        private final Consumer<DbChangeModel> execution;

        TestHandler(String changeType, ChangeDeclarations declarations,
                    Function<GuardEvaluationContext, GuardOutcome> guard,
                    Consumer<DbChangeModel> execution) {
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
            execution.accept(change);
        }
    }

    private static final class RecordingAttemptStore extends MigrationLedgerStore {
        private final List<Boolean> repairRepeatable = new ArrayList<>();

        RecordingAttemptStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        List<Boolean> getRepairRepeatable() {
            return repairRepeatable;
        }

        @Override
        public int beginRepairApply(String version, String expectedState, int expectedAttempt,
                                    boolean repeatable, Map<String, Object> metadata) {
            repairRepeatable.add(repeatable);
            return super.beginRepairApply(version, expectedState, expectedAttempt, repeatable, metadata);
        }
    }
}
