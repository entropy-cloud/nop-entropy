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
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.core.MigrationRecoveryDecision.Action;
import io.nop.db.migration.core.MigrationRecoveryDecision.Rule;
import io.nop.db.migration.core.MigrationRecoveryDecision.Verdict;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerChecksumVersions;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.core.RepairOption.Availability.AVAILABLE;
import static io.nop.db.migration.core.RepairOption.Availability.NEEDS_EXTERNAL_EVIDENCE;
import static io.nop.db.migration.core.RepairOption.Availability.REQUIRES_CONFIRMATION;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.COMPENSATE;
import static io.nop.db.migration.core.RepairOption.Kind.MARK_APPLIED;
import static io.nop.db.migration.core.RepairOption.Kind.REMOVE_FAILED;
import static io.nop.db.migration.core.RepairOption.Kind.RESUME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The recovery decision table (plan Phase 2, D3/D6): every R row, the R_else
 * fallback, the P1/P3 preconditions, the R1 allowed set and invariants, R14a's
 * reversed inverse set and the repair option availability rules.
 *
 * <p>The classifier is exercised as a pure function. The guard is supplied as a
 * value (or as a recording lambda), so the matrix does not need a database; the
 * gate-level cases at the end evaluate the real guard through H2 and prove that
 * classification performs no ledger write and no business execution.</p>
 */
class TestRecoveryDecisionTable extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String VERSION = "1.0.0";
    private static final String PROBE = "probe";

    private MigrationLedgerModel ledgerModel;
    private MigrationHandlerRegistry handlers;
    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ledgerModel = MigrationLedgerModel.load();
        engine = new MigrationEngine();
        handlers = engine.getHandlerRegistry();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    @AfterEach
    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
    }

    // ==================================================================
    // R0: unknown state token, no ledger write
    // ==================================================================

    @Test
    void testR0UnknownHistoryStateThrowsWithoutLedgerWrite() {
        NopDbMigrationHistory row = history("BOGUS", LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(residue(row), null);

        assertDecision(decision, Rule.R0, Verdict.LEDGER_INCONSISTENT, Action.THROW_INCONSISTENT, false);
        assertFalse(decision.isWritesLedger(), "R0 reports the token, it never rewrites it to DIRTY");
    }

    @Test
    void testR0UnknownChangeStateThrowsWithoutLedgerWrite() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                "WEIRD", LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration);

        assertDecision(decision, Rule.R0, Verdict.LEDGER_INCONSISTENT, Action.THROW_INCONSISTENT, false);
        assertFalse(decision.isWritesLedger());
    }

    // ==================================================================
    // R1: shape, attempt identity, model identity, handler existence
    // ==================================================================

    @Test
    void testR1AttemptMissingOrNonPositive() {
        NopDbMigrationHistory row = history(LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        row.setAttempt(null);
        assertR1(residue(row), migration());

        row.setAttempt(0);
        assertR1(residue(row), migration());
    }

    @Test
    void testR1AttemptKindMissingOrInconsistentWithState() {
        assertR1(residue(history(LedgerStates.RUNNING, null, 1, 1)), migration());

        // RUNNING must be an APPLY attempt, ROLLING_BACK a ROLLBACK attempt
        assertR1(residue(history(LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 1, 1)), migration());
        assertR1(residue(history(LedgerStates.ROLLING_BACK, LedgerRunKind.APPLY, 1, 1)), migration());
    }

    @Test
    void testR1ChangeStateNotAllowedInAttempt() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, row), migration);
    }

    @Test
    void testR1RunKindDoesNotMatchHistory() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 1, 1);

        assertR1(runningResidue(migration, row), migration);
    }

    @Test
    void testR1MoreThanOneRunningChangeRow() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));
        NopDbMigrationChange first = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange second = changeRow(migration.getChangeset().get(1), 1,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, first, second), migration);
    }

    @Test
    void testR1DuplicateOrder() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));
        NopDbMigrationChange first = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange second = changeRow(migration.getChangeset().get(1), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, first, second), migration);
    }

    @Test
    void testR1OrderOutOfRange() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 3,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, row), migration);
    }

    @Test
    void testR1NonContiguousApplyPositions() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"), sql("c3"));
        NopDbMigrationChange first = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange third = changeRow(migration.getChangeset().get(2), 2,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, first, third), migration);
    }

    @Test
    void testR1ChangeIdOrTypeDoesNotMatchModel() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange wrongId = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        wrongId.setChangeId("other");
        assertR1(runningResidue(migration, wrongId), migration);

        NopDbMigrationChange wrongType = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        wrongType.setChangeType("otherType");
        assertR1(runningResidue(migration, wrongType), migration);
    }

    @Test
    void testR1ChangeChecksumMismatchOrNotComparable() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange mismatch = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        mismatch.setChecksum("not-the-model-checksum");
        assertR1(runningResidue(migration, mismatch), migration);

        NopDbMigrationChange legacy = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        legacy.setChecksumVersion(LedgerChecksumVersions.LEGACY_UNKNOWN);
        assertR1(runningResidue(migration, legacy), migration);

        NopDbMigrationChange unregistered = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        unregistered.setChecksumVersion("V9");
        assertR1(runningResidue(migration, unregistered), migration);
    }

    @Test
    void testR1RunningAfterNonSuccessViolatesPrefixInvariant() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));
        NopDbMigrationChange failed = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange running = changeRow(migration.getChangeset().get(1), 1,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, failed, running), migration);
    }

    @Test
    void testR1HandlerMustExist() {
        SqlChange change = new SqlChange();
        change.setId("x1");
        change.setType("unregisteredType");
        change.setBody("SELECT 1");
        DbMigrationModel migration = migration(change);
        NopDbMigrationChange row = changeRow(change, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertR1(runningResidue(migration, row), migration);
    }

    @Test
    void testR1ForeignAttemptRunningRow() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange running = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange foreign = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 0, 0);

        MigrationLedgerResidue residue = new MigrationLedgerResidue(
                history(LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1),
                Collections.singletonList(running), Collections.singletonList(foreign));

        assertR1(residue, migration);
    }

    @Test
    void testR1MissingModel() {
        NopDbMigrationHistory row = history(LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        assertR1(residue(row), null);
    }

    @Test
    void testR1OnRollbackResidueTargetsTheRollbackDirtyEdge() {
        NopDbMigrationHistory row = history(LedgerStates.ROLLING_BACK, LedgerRunKind.ROLLBACK, 2, 1);
        row.setAttempt(null);

        MigrationRecoveryDecision decision = classify(residue(row), null);

        assertEquals(Rule.R1, decision.getRule());
        assertEquals(Action.MARK_ROLLBACK_DIRTY, decision.getAction(),
                "a rollback residue is finished as DIRTY, never marked as an apply residue");
    }

    // ==================================================================
    // R2 / R3: the two safe apply rows
    // ==================================================================

    @Test
    void testR2EmptyAttemptStartsResumeUnitOnNonTransactionalDialect() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));

        MigrationRecoveryDecision decision = classify(runningResidue(migration), migration);

        assertDecision(decision, Rule.R2, Verdict.SAFE_CONTINUE_FIRST, Action.START_RESUME_UNIT, true);
        assertTrue(decision.isWritesLedger());
    }

    @Test
    void testR3GuardSatisfiedMarksAlreadySatisfiedWithoutExecution() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT);
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration,
                GuardOutcome.satisfied("the table already exists"), false, true);

        assertDecision(decision, Rule.R3, Verdict.ALREADY_SATISFIED, Action.MARK_ALREADY_SATISFIED, false);
        assertTrue(decision.isWritesLedger());
    }

    // ==================================================================
    // R4 / R5 / R6 / R7 / R7b / R8 / R9 / R10: unsafe guard rows
    // ==================================================================

    @Test
    void testR4ConflictAndUnknownAreUnsafe() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT);
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        MigrationLedgerResidue residue = runningResidue(migration, row);

        MigrationRecoveryDecision conflict = classify(residue, migration,
                GuardOutcome.conflict("table c1 (id INT)", "table c1 (id VARCHAR)"), false, true);
        assertDecision(conflict, Rule.R4, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
        assertFalse(conflict.isResumeSafe(), "CONFLICT is never replayable evidence");
        assertTrue(conflict.getDetail().contains("expected"), conflict.getDetail());
        assertTrue(conflict.getDetail().contains("actual"), conflict.getDetail());

        MigrationRecoveryDecision unknown = classify(residue, migration,
                GuardOutcome.unknown("metadata unavailable"), false, true);
        assertDecision(unknown, Rule.R4, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
        assertFalse(unknown.isResumeSafe(), "UNKNOWN is never replayable evidence");
        assertTrue(unknown.getDetail().contains("metadata unavailable"), unknown.getDetail());
    }

    @Test
    void testMissingGuardOutcomeIsUnsafeNotSatisfied() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT);
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        MigrationLedgerResidue residue = runningResidue(migration, row);

        MigrationRecoveryDecision decision = MigrationRecoveryClassifier.classify(
                residue, migration, handlers,
                (change, handler) -> null, false, true, currentChecksum(residue, migration));

        assertDecision(decision, Rule.R4, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
        assertTrue(decision.getDetail().contains("missing"), decision.getDetail());
    }

    @Test
    void testNullResidueIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> MigrationRecoveryClassifier.classify(null, null, handlers, null, false, true, null));
    }

    @Test
    void testR5NoGuardNeverReplaysAndNeverEvaluatesTheGuard() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        MigrationLedgerResidue residue = runningResidue(migration, row);

        MigrationRecoveryDecision decision = MigrationRecoveryClassifier.classify(
                residue, migration, handlers,
                (change, handler) -> {
                    throw new AssertionError("guardKind=NONE must never be evaluated");
                }, false, true, currentChecksum(residue, migration));

        assertDecision(decision, Rule.R5, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
    }

    @Test
    void testR6TransactionalOnlyOnNonTransactionalDialect() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.TRANSACTIONAL_ONLY,
                Atomicity.SINGLE_STATEMENT);
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration,
                GuardOutcome.unsatisfied(), false, true);

        assertDecision(decision, Rule.R6, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
    }

    @Test
    void testR7TrueDialectNeverResumesAnUnfinishedChange() {
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration,
                GuardOutcome.satisfied("the table exists"), true, true);

        assertDecision(decision, Rule.R7, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
    }

    @Test
    void testR7bTrueDialectAllTerminalButNotComplete() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));

        // no change row at all: every row is vacuously terminal, but the attempt is not complete
        MigrationRecoveryDecision empty = classify(runningResidue(migration), migration,
                null, true, true);
        assertDecision(empty, Rule.R7B, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);

        // a FAILED row: terminal, but not R12
        NopDbMigrationChange failed = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.FAILED, LedgerRunKind.APPLY, 1, 1);
        MigrationRecoveryDecision failedDecision = classify(runningResidue(migration, failed), migration,
                null, true, true);
        assertDecision(failedDecision, Rule.R7B, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
    }

    @Test
    void testR8MultiStatementUnsatisfiedIsUnsafe() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.MULTI_STATEMENT);
        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration,
                GuardOutcome.unsatisfied(), false, true);

        assertDecision(decision, Rule.R8, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
    }

    @Test
    void testR9NoAutomaticRetryInWi7() {
        for (ReplayClass replayClass : Arrays.asList(ReplayClass.GUARDED, ReplayClass.REPLAY_SAFE)) {
            DbMigrationModel migration = probeMigration(GuardKind.EXISTS, replayClass,
                    Atomicity.SINGLE_STATEMENT);
            NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                    LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

            MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration,
                    GuardOutcome.unsatisfied(), false, true);

            assertDecision(decision, Rule.R9, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
            assertTrue(decision.getDetail().contains("does not retry"), decision.getDetail());
        }
    }

    @Test
    void testR10NonReplayableAndManualAreUnsafe() {
        for (ReplayClass replayClass : Arrays.asList(ReplayClass.NON_REPLAYABLE, ReplayClass.MANUAL)) {
            DbMigrationModel migration = probeMigration(GuardKind.EXISTS, replayClass,
                    Atomicity.SINGLE_STATEMENT);
            NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                    LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

            MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration,
                    GuardOutcome.unsatisfied(), false, true);

            assertDecision(decision, Rule.R10, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
        }
    }

    // ==================================================================
    // R11 / R12 / R13
    // ==================================================================

    @Test
    void testR11FailedOrSkippedPrefixStopsWithoutRetry() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));
        for (String state : Arrays.asList(LedgerStates.FAILED, LedgerStates.SKIPPED)) {
            NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                    state, LedgerRunKind.APPLY, 1, 1);

            MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration);

            assertDecision(decision, Rule.R11, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
        }
    }

    @Test
    void testR12AllModelChangesSucceededFinalizesSucceeded() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));
        NopDbMigrationChange first = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange second = changeRow(migration.getChangeset().get(1), 1,
                LedgerStates.ALREADY_SATISFIED, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, first, second), migration);

        assertDecision(decision, Rule.R12, Verdict.FINALIZE_SUCCEEDED, Action.FINALIZE_APPLY_SUCCEEDED, false);
        assertTrue(decision.isWritesLedger());
    }

    @Test
    void testR13SuccessPrefixWithUnstartedChangesContinuesNext() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));
        NopDbMigrationChange first = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(runningResidue(migration, first), migration);

        assertDecision(decision, Rule.R13, Verdict.SAFE_CONTINUE_NEXT, Action.CONTINUE_NEXT_CHANGE, true);
    }

    // ==================================================================
    // R14a / R14b: rollback residues
    // ==================================================================

    @Test
    void testR14aExactReversedInverseSetWithCompensatedForwardRows() {
        DbMigrationModel migration = migrationWithRollback(
                Arrays.asList(sql("c1"), sql("c2")), Arrays.asList(sql("r1"), sql("r2")));
        List<NopDbMigrationChange> inverse = Arrays.asList(
                changeRow(migration.getRollback().getChanges().get(1), 0,
                        LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1),
                changeRow(migration.getRollback().getChanges().get(0), 1,
                        LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1));
        List<NopDbMigrationChange> forward = Arrays.asList(
                changeRow(migration.getChangeset().get(0), 0,
                        LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1),
                changeRow(migration.getChangeset().get(1), 1,
                        LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1));

        MigrationRecoveryDecision decision = classify(
                rollbackResidue(2, 1, inverse, forward, null, LedgerChecksumVersions.V2), migration);

        assertDecision(decision, Rule.R14A, Verdict.FINALIZE_ROLLED_BACK,
                Action.FINALIZE_ROLLBACK_ROLLED_BACK, false);
        assertTrue(decision.isWritesLedger());
    }

    @Test
    void testR14aRealShapeImportRollbackWithoutForwardRows() {
        DbMigrationModel migration = migrationWithRollback(
                Collections.singletonList(sql("c1")), Collections.singletonList(sql("r1")));
        NopDbMigrationChange inverse = changeRow(migration.getRollback().getChanges().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);

        // the real residue shape: the rollback attempt is 2, the imported forward
        // attempt is 1, and baseline=true proves the import
        MigrationRecoveryDecision baseline = classify(
                rollbackResidue(2, 1, Collections.singletonList(inverse), Collections.emptyList(),
                        Boolean.TRUE, LedgerChecksumVersions.V2), migration);
        assertDecision(baseline, Rule.R14A, Verdict.FINALIZE_ROLLED_BACK,
                Action.FINALIZE_ROLLBACK_ROLLED_BACK, false);

        // imported v1 row: legacy checksum instead of the baseline flag
        MigrationRecoveryDecision imported = classify(
                rollbackResidue(2, 1, Collections.singletonList(inverse), Collections.emptyList(),
                        null, LedgerChecksumVersions.LEGACY_UNKNOWN), migration);
        assertDecision(imported, Rule.R14A, Verdict.FINALIZE_ROLLED_BACK,
                Action.FINALIZE_ROLLBACK_ROLLED_BACK, false);

        // the rollback attempt must be after the forward attempt: the old
        // constructed shape attempt=1/apply_attempt=1 is not a real rollback
        assertR14b(rollbackResidue(1, 1, Collections.singletonList(inverse), Collections.emptyList(),
                Boolean.TRUE, LedgerChecksumVersions.V2), migration);
    }

    @Test
    void testR14bAnyUnprovedRollbackIsDirty() {
        DbMigrationModel migration = migrationWithRollback(
                Arrays.asList(sql("c1"), sql("c2")), Arrays.asList(sql("r1"), sql("r2")));

        // a missing inverse row
        List<NopDbMigrationChange> shortSet = Collections.singletonList(
                changeRow(migration.getRollback().getChanges().get(1), 0,
                        LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1));
        assertR14b(rollbackResidue(2, 1, shortSet, compensatedForward(migration), null,
                LedgerChecksumVersions.V2), migration);

        // an inverse row that did not succeed
        List<NopDbMigrationChange> notSucceeded = new ArrayList<>(exactInverse(migration));
        notSucceeded.get(1).setState(LedgerStates.FAILED);
        assertR14b(rollbackResidue(2, 1, notSucceeded, compensatedForward(migration), null,
                LedgerChecksumVersions.V2), migration);

        // a forward row that is not compensated
        List<NopDbMigrationChange> uncompensated = compensatedForward(migration);
        uncompensated.get(1).setState(LedgerStates.SUCCEEDED);
        assertR14b(rollbackResidue(2, 1, exactInverse(migration), uncompensated, null,
                LedgerChecksumVersions.V2), migration);

        // no forward rows and no import/baseline proof
        assertR14b(rollbackResidue(2, 1, exactInverse(migration), Collections.emptyList(), null,
                LedgerChecksumVersions.V2), migration);

        // no rollback changeset in the model
        DbMigrationModel withoutRollback = migration(sql("c1"), sql("c2"));
        assertR14b(rollbackResidue(2, 1, exactInverse(migration), compensatedForward(migration), null,
                LedgerChecksumVersions.V2), withoutRollback);
    }

    // ==================================================================
    // R15 / R_else
    // ==================================================================

    @Test
    void testR15ExistingDirtyBlocksWithoutLedgerAction() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT);
        NopDbMigrationChange running = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(dirtyResidue(migration, running), migration,
                GuardOutcome.satisfied("the table exists"), false, true);

        assertDecision(decision, Rule.R15, Verdict.BLOCKED, Action.BLOCK, false);
        assertFalse(decision.isWritesLedger(), "an existing DIRTY row is not rewritten");
        assertNotNull(decision.getRepairCandidate());
        assertEquals(Rule.R3, decision.getRepairCandidate().getRule(),
                "the repair candidate recomputes resume safety from the current evidence");
    }

    @Test
    void testRElseKnownNonResidualStateNeverContinues() {
        NopDbMigrationHistory row = history(LedgerStates.PENDING, LedgerRunKind.APPLY, 1, 1);

        MigrationRecoveryDecision decision = classify(residue(row), migration());

        assertDecision(decision, Rule.R_ELSE, Verdict.LEDGER_INCONSISTENT, Action.MARK_APPLY_DIRTY, false);
    }

    // ==================================================================
    // P1 / P3 / P4 preconditions
    // ==================================================================

    @Test
    void testP1ChecksumMismatchIsDirtyWithBothValues() {
        DbMigrationModel migration = migration(sql("c1"));
        MigrationLedgerResidue residue = runningResidue(migration);
        residue.getHistory().setChecksum("stale-ledger-checksum");

        MigrationRecoveryDecision decision = classify(residue, migration);

        assertDecision(decision, Rule.P1, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);
        assertTrue(decision.getDetail().contains("stale-ledger-checksum"), decision.getDetail());
        assertTrue(decision.getDetail().contains(
                MigrationChecksumAlgorithms.checksum(LedgerChecksumVersions.V2, migration)),
                decision.getDetail());
        assertTrue(decision.getDetail().contains("checksumVersion="), decision.getDetail());
    }

    @Test
    void testP1NotComparableChecksumVersionsAreDirty() {
        DbMigrationModel migration = migration(sql("c1"));

        for (String checksumVersion : Arrays.asList(null, LedgerChecksumVersions.LEGACY_UNKNOWN, "V9")) {
            MigrationLedgerResidue residue = runningResidue(migration);
            residue.getHistory().setChecksumVersion(checksumVersion);

            MigrationRecoveryDecision decision = classify(residue, migration);

            assertEquals(Rule.P1, decision.getRule(), "checksumVersion=" + checksumVersion);
            assertEquals(Verdict.UNSAFE, decision.getVerdict());
        }
    }

    @Test
    void testP1DoesNotApplyToRollbackResidue() {
        DbMigrationModel migration = migrationWithRollback(
                Collections.singletonList(sql("c1")), Collections.singletonList(sql("r1")));
        NopDbMigrationChange inverse = changeRow(migration.getRollback().getChanges().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1);
        MigrationLedgerResidue residue = rollbackResidue(2, 1, Collections.singletonList(inverse),
                compensatedForward(migration), null, LedgerChecksumVersions.V2);
        residue.getHistory().setChecksum("unrelated");

        MigrationRecoveryDecision decision = classify(residue, migration);

        assertEquals(Rule.R14A, decision.getRule(), "R14a is decided from ledger evidence, not from P1");
    }

    @Test
    void testP3FilteredMigrationNeverExecutes() {
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));

        // R2 would execute the first change, but the migration is filtered out
        MigrationRecoveryDecision resumeFirst = classify(runningResidue(migration), migration,
                null, false, false);
        assertDecision(resumeFirst, Rule.P3, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);

        // R13 would execute the next change, but the migration is filtered out
        NopDbMigrationChange first = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        MigrationRecoveryDecision resumeNext = classify(runningResidue(migration, first), migration,
                null, false, false);
        assertDecision(resumeNext, Rule.P3, Verdict.UNSAFE, Action.MARK_APPLY_DIRTY, false);

        // ledger-only rows stay allowed: R12 and R3 do not execute
        NopDbMigrationChange all = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange all2 = changeRow(migration.getChangeset().get(1), 1,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        assertEquals(Rule.R12, classify(runningResidue(migration, all, all2), migration,
                null, false, false).getRule());

        DbMigrationModel one = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT);
        NopDbMigrationChange running = changeRow(one.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        assertEquals(Rule.R3, classify(runningResidue(one, running), one,
                GuardOutcome.satisfied("exists"), false, false).getRule());
    }

    @Test
    void testP4TrueDialectOnlyFinalizes() {
        DbMigrationModel migration = migration(sql("c1"));

        // empty attempt: no resume on a true-transaction dialect
        assertEquals(Rule.R7B, classify(runningResidue(migration), migration,
                null, true, true).getRule());

        // all changes successful: only the history terminal state is written
        NopDbMigrationChange succeeded = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        assertEquals(Rule.R12, classify(runningResidue(migration, succeeded), migration,
                null, true, true).getRule());
    }

    // ==================================================================
    // table-driven matrix: guard x atomicity x replay class x capability
    // ==================================================================

    @Test
    void testGuardAtomicityReplayCapabilityMatrix() {
        List<GuardOutcome> guards = Arrays.asList(
                GuardOutcome.satisfied("exists"),
                GuardOutcome.unsatisfied(),
                GuardOutcome.conflict("expected shape", "actual shape"),
                GuardOutcome.unknown("undecidable"));
        int cases = 0;
        for (GuardOutcome guard : guards) {
            for (Atomicity atomicity : Atomicity.values()) {
                for (ReplayClass replayClass : ReplayClass.values()) {
                    for (boolean ddlTransaction : Arrays.asList(false, true)) {
                        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, replayClass, atomicity);
                        NopDbMigrationChange row = changeRow(migration.getChangeset().get(0), 0,
                                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

                        MigrationRecoveryDecision decision = classify(runningResidue(migration, row),
                                migration, guard, ddlTransaction, true);

                        String label = "guard=" + guard.getResult() + ", atomicity=" + atomicity
                                + ", replay=" + replayClass + ", ddlTx=" + ddlTransaction;
                        assertFalse(decision.isExecutesBusinessStatements(),
                                "a RUNNING change is never executed by the classifier: " + label);
                        if (ddlTransaction) {
                            assertEquals(Rule.R7, decision.getRule(), label);
                        } else if (guard.getResult() == io.nop.db.migration.api.GuardResult.SATISFIED) {
                            assertEquals(Rule.R3, decision.getRule(), label);
                        } else if (guard.getResult() == io.nop.db.migration.api.GuardResult.CONFLICT
                                || guard.getResult() == io.nop.db.migration.api.GuardResult.UNKNOWN) {
                            assertEquals(Rule.R4, decision.getRule(), label);
                        } else {
                            assertEquals(expectedUnsatisfied(replayClass, atomicity), decision.getRule(), label);
                        }
                        cases++;
                    }
                }
            }
        }
        assertEquals(80, cases, "4 guards x 2 atomicities x 5 replay classes x 2 capability values");
    }

    private static Rule expectedUnsatisfied(ReplayClass replayClass, Atomicity atomicity) {
        if (replayClass == ReplayClass.TRANSACTIONAL_ONLY) {
            return Rule.R6;
        }
        if (atomicity == Atomicity.MULTI_STATEMENT) {
            return Rule.R8;
        }
        if (replayClass == ReplayClass.GUARDED || replayClass == ReplayClass.REPLAY_SAFE) {
            return Rule.R9;
        }
        return Rule.R10;
    }

    // ==================================================================
    // real change types: data change / sql / customChange / alterColumn
    // ==================================================================

    @Test
    void testUnsafeChangeTypesAreDirtyWithZeroExecution() {
        List<DbChangeModel> changes = Arrays.asList(
                sql("s1"), insert("i1"), custom("x1"), alterColumn("a1"));
        for (DbChangeModel change : changes) {
            DbMigrationModel migration = migration(change);
            NopDbMigrationChange row = changeRow(change, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

            MigrationRecoveryDecision decision = classify(runningResidue(migration, row), migration);

            assertEquals(Verdict.UNSAFE, decision.getVerdict(),
                    change.getType() + " must be DIRTY, not resumed");
            assertFalse(decision.isExecutesBusinessStatements(), change.getType());
        }
    }

    // ==================================================================
    // repair options (D6)
    // ==================================================================

    @Test
    void testRepairOptionsAreDescriptionsWithoutDefault() {
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, handlers);
        NopDbMigrationHistory row = history(LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        MigrationLedgerResidue residue = residue(row);

        RepairOptions options = gate.ledgerOptions(residue);

        assertEquals(4, options.all().size(), "one option per kind, no default selection");
        assertEquals(NEEDS_EXTERNAL_EVIDENCE, options.get(RESUME).getAvailability());
        assertEquals(UNAVAILABLE, options.get(COMPENSATE).getAvailability());
        assertEquals(REQUIRES_CONFIRMATION, options.get(MARK_APPLIED).getAvailability());
        assertEquals(REQUIRES_CONFIRMATION, options.get(REMOVE_FAILED).getAvailability());
        for (RepairOption option : options.all()) {
            assertNotNull(option.getReason());
            assertFalse(option.getReason().trim().isEmpty());
        }
    }

    @Test
    void testCompensateIsNeverAvailableWithoutBeforeImageAndInverseRegistry() {
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, handlers);
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange succeeded = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange running = changeRow(migration.getChangeset().get(0), 1,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        RepairOptions options = gate.ledgerOptions(runningResidue(migration, succeeded, running));
        assertEquals(NEEDS_EXTERNAL_EVIDENCE, options.get(COMPENSATE).getAvailability());
        assertTrue(options.get(COMPENSATE).getReason().contains("before-image"),
                options.get(COMPENSATE).getReason());
    }

    @Test
    void testMarkAppliedUnavailableForCompensatedForwardOrUnfinishedInverseRow() {
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, handlers);
        DbMigrationModel migration = migrationWithRollback(
                Collections.singletonList(sql("c1")), Collections.singletonList(sql("r1")));
        NopDbMigrationChange compensated = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1);
        NopDbMigrationChange inverseRunning = changeRow(migration.getRollback().getChanges().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.ROLLBACK, 2, 1);
        MigrationLedgerResidue residue = rollbackResidue(2, 1,
                Collections.singletonList(inverseRunning), Collections.singletonList(compensated),
                null, LedgerChecksumVersions.V2);

        RepairOptions options = gate.ledgerOptions(residue);

        assertEquals(UNAVAILABLE, options.get(MARK_APPLIED).getAvailability(),
                "mark-applied contradicts the compensated forward row / unfinished inverse row");
        assertEquals(UNAVAILABLE, options.get(RESUME).getAvailability(),
                "a rollback is never resumed as a forward run");

        NopDbMigrationChange inverseFailed = changeRow(migration.getRollback().getChanges().get(0), 0,
                LedgerStates.FAILED, LedgerRunKind.ROLLBACK, 2, 1);
        RepairOptions failedOptions = gate.ledgerOptions(rollbackResidue(2, 1,
                Collections.singletonList(inverseFailed), Collections.emptyList(),
                null, LedgerChecksumVersions.V2));
        assertEquals(UNAVAILABLE, failedOptions.get(MARK_APPLIED).getAvailability(),
                "a failed inverse row is an unfinished inverse row");
    }

    @Test
    void testRemoveFailedUnavailableAfterAnyExecution() {
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, handlers);
        DbMigrationModel migration = migration(sql("c1"));
        NopDbMigrationChange running = changeRow(migration.getChangeset().get(0), 0,
                LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);

        RepairOptions options = gate.ledgerOptions(runningResidue(migration, running));
        assertEquals(UNAVAILABLE, options.get(REMOVE_FAILED).getAvailability());
    }

    @Test
    void testRollbackProvedCompleteHasNoRepairOptions() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        DbMigrationModel migration = migrationWithRollback(
                Collections.singletonList(sql("c1")), Collections.singletonList(sql("r1")));
        NopDbMigrationHistory history = history(LedgerStates.ROLLING_BACK, LedgerRunKind.ROLLBACK, 2, 1);
        history.setBaseline(Boolean.TRUE);
        store.insertHistoryIfAbsent(history);
        store.insertChange(changeRow(migration.getRollback().getChanges().get(0), 0,
                LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1));

        MigrationRecoveryScan scan = newScan(migration);

        assertEquals(Rule.R14A, scan.getDecision(VERSION).getRule(),
                String.valueOf(scan.getDecision(VERSION)));
        assertTrue(scan.getOptions(VERSION).all().isEmpty(),
                "a proved-complete rollback needs no repair option");
    }

    // ==================================================================
    // guard evaluation in recovery (real H2 guard through the gate)
    // ==================================================================

    @Test
    void testGateGuardEvaluationSatisfiedMarksAlreadySatisfied() {
        DbMigrationModel migration = migration(createTable("c1", "gate_satisfied_t"));
        seedRunningWithChange(migration, "gate_satisfied_t exists as the same shape");
        executeSql("CREATE TABLE gate_satisfied_t (id INT NOT NULL PRIMARY KEY)");

        MigrationRecoveryScan scan = newScan(migration);

        assertEquals(Rule.R3, scan.getDecision(VERSION).getRule(),
                String.valueOf(scan.getDecision(VERSION)));
        assertEquals(AVAILABLE, scan.getOptions(VERSION).get(RESUME).getAvailability());
    }

    @Test
    void testGateGuardEvaluationUnsatisfiedIsDirtyWithoutRetry() {
        DbMigrationModel migration = migration(createTable("c1", "gate_missing_t"));
        seedRunningWithChange(migration, "the table does not exist");

        MigrationRecoveryScan scan = newScan(migration);

        assertEquals(Rule.R9, scan.getDecision(VERSION).getRule(),
                String.valueOf(scan.getDecision(VERSION)));
        assertEquals(UNAVAILABLE, scan.getOptions(VERSION).get(RESUME).getAvailability());
    }

    @Test
    void testGateGuardEvaluationConflictCarriesExpectedAndActual() {
        DbMigrationModel migration = migration(createTable("c1", "gate_conflict_t"));
        seedRunningWithChange(migration, "the table exists with another shape");
        executeSql("CREATE TABLE gate_conflict_t (id VARCHAR(36))");

        MigrationRecoveryScan scan = newScan(migration);

        MigrationRecoveryDecision decision = scan.getDecision(VERSION);
        assertEquals(Rule.R4, decision.getRule(), String.valueOf(decision));
        assertTrue(decision.getDetail().contains("CONFLICT"), decision.getDetail());
        assertTrue(decision.getDetail().contains("expected"), decision.getDetail());
        assertTrue(decision.getDetail().contains("actual"), decision.getDetail());
    }

    @Test
    void testGateGuardEvaluationUnknownIsNotReplayable() {
        DbMigrationModel migration = probeMigration(GuardKind.EXISTS, ReplayClass.GUARDED,
                Atomicity.SINGLE_STATEMENT);
        seedRunningWithChange(migration, "the probe handler has no guard implementation");

        MigrationRecoveryScan scan = newScan(migration);

        // the default evaluateGuard of the probe handler is unsupported: the evaluator
        // turns it into UNKNOWN, never into a satisfied guard
        assertEquals(Rule.R4, scan.getDecision(VERSION).getRule(),
                String.valueOf(scan.getDecision(VERSION)));
        assertTrue(scan.getDecision(VERSION).getDetail().contains("UNKNOWN")
                        || scan.getDecision(VERSION).getDetail().contains("can not decide"),
                scan.getDecision(VERSION).getDetail());
    }

    @Test
    void testGateGuardDatabaseErrorPropagatesUnchanged() {
        DbMigrationModel migration = migration(createTable("c1", "gate_error_t"));
        seedRunningWithChange(migration, "the guard read fails");
        NopException databaseError = new NopException(DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED);
        MigrationContext context = context(migration);
        context.setJdbcTemplate(failingGuardTemplate(databaseError));
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, handlers);
        MigrationRecoveryScan scan = gate.scan();

        NopException thrown = assertThrows(NopException.class,
                () -> gate.enrich(scan, Collections.singletonList(migration), context));

        assertSame(databaseError, thrown,
                "a database error of the guard is propagated unchanged, never translated into DIRTY");
    }

    // ==================================================================
    // zero side effects
    // ==================================================================

    @Test
    void testClassifierOnlyExecutesOnR2AndR13() {
        List<MigrationRecoveryDecision> decisions = new ArrayList<>();
        DbMigrationModel migration = migration(sql("c1"), sql("c2"));

        decisions.add(classify(runningResidue(migration), migration));                       // R2
        decisions.add(classify(runningResidue(migration,
                changeRow(migration.getChangeset().get(0), 0, LedgerStates.SUCCEEDED,
                        LedgerRunKind.APPLY, 1, 1)), migration));                            // R13
        decisions.add(classify(runningResidue(migration,
                changeRow(migration.getChangeset().get(0), 0, LedgerStates.RUNNING,
                        LedgerRunKind.APPLY, 1, 1)), migration,
                GuardOutcome.satisfied("exists"), false, true));                              // R3
        decisions.add(classify(runningResidue(migration,
                changeRow(migration.getChangeset().get(0), 0, LedgerStates.RUNNING,
                        LedgerRunKind.APPLY, 1, 1)), migration,
                GuardOutcome.unsatisfied(), false, true));                                    // R9

        for (MigrationRecoveryDecision decision : decisions) {
            boolean resuming = decision.getRule() == Rule.R2 || decision.getRule() == Rule.R13;
            assertEquals(resuming, decision.isExecutesBusinessStatements(), decision.toString());
        }
    }

    @Test
    void testGateClassificationPerformsZeroLedgerWrites() {
        DbMigrationModel migration = migration(createTable("c1", "gate_nowrite_t"));
        seedRunningWithChange(migration, "classification must not write");
        executeSql("CREATE TABLE gate_nowrite_t (id INT NOT NULL PRIMARY KEY)");
        NoWriteLedgerStore noWrite = new NoWriteLedgerStore(jdbcTemplate, QS);
        MigrationRecoveryGate gate = new MigrationRecoveryGate(noWrite, handlers);
        MigrationRecoveryScan scan = gate.scan();

        gate.enrich(scan, Collections.singletonList(migration), context(migration));

        assertEquals(0, noWrite.getWriteAttempts(), "classification never writes the ledger");
        assertNotNull(scan.getDecision(VERSION));
    }

    // ==================================================================
    // fixtures
    // ==================================================================

    private void assertR1(MigrationLedgerResidue residue, DbMigrationModel migration) {
        MigrationRecoveryDecision decision = classify(residue, migration);
        assertEquals(Rule.R1, decision.getRule(), String.valueOf(decision));
        assertEquals(Verdict.LEDGER_INCONSISTENT, decision.getVerdict(), String.valueOf(decision));
        assertFalse(decision.isExecutesBusinessStatements(), String.valueOf(decision));
        assertTrue(decision.isWritesLedger(), "R1 marks the row DIRTY with its evidence");
    }

    private void assertR14b(MigrationLedgerResidue residue, DbMigrationModel migration) {
        MigrationRecoveryDecision decision = classify(residue, migration);
        assertEquals(Rule.R14B, decision.getRule(), String.valueOf(decision));
        assertEquals(Verdict.UNSAFE, decision.getVerdict(), String.valueOf(decision));
        assertEquals(Action.MARK_ROLLBACK_DIRTY, decision.getAction(), String.valueOf(decision));
        assertFalse(decision.isExecutesBusinessStatements(), String.valueOf(decision));
    }

    private static void assertDecision(MigrationRecoveryDecision decision, Rule rule, Verdict verdict,
                                       Action action, boolean executes) {
        assertEquals(rule, decision.getRule(), String.valueOf(decision));
        assertEquals(verdict, decision.getVerdict(), String.valueOf(decision));
        assertEquals(action, decision.getAction(), String.valueOf(decision));
        assertEquals(executes, decision.isExecutesBusinessStatements(), String.valueOf(decision));
    }

    private MigrationRecoveryDecision classify(MigrationLedgerResidue residue, DbMigrationModel migration) {
        return classify(residue, migration, null, false, true);
    }

    private MigrationRecoveryDecision classify(MigrationLedgerResidue residue, DbMigrationModel migration,
                                               GuardOutcome guard, boolean ddlTransaction,
                                               boolean matchesFilters) {
        return MigrationRecoveryClassifier.classify(residue, migration, handlers,
                (change, handler) -> guard, ddlTransaction, matchesFilters,
                currentChecksum(residue, migration));
    }

    private static String currentChecksum(MigrationLedgerResidue residue, DbMigrationModel migration) {
        String checksumVersion = residue.getHistory().getChecksumVersion();
        if (migration == null || !MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            return null;
        }
        return MigrationChecksumAlgorithms.checksum(checksumVersion, migration);
    }

    private MigrationRecoveryScan newScan(DbMigrationModel migration) {
        MigrationRecoveryGate gate = new MigrationRecoveryGate(store, handlers);
        MigrationRecoveryScan scan = gate.scan();
        gate.enrich(scan, Collections.singletonList(migration), context(migration));
        return scan;
    }

    private void seedRunningWithChange(DbMigrationModel migration, String detail) {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        NopDbMigrationHistory row = ledgerModel.newHistoryEntity();
        row.setVersion(VERSION);
        row.setState(LedgerStates.PENDING);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setChecksum(MigrationChecksumAlgorithms.checksum(LedgerChecksumVersions.V2, migration));
        row.setChecksumVersion(LedgerChecksumVersions.V2);
        row.setType("VERSIONED");
        row.setDescription(detail);
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
        store.beginApply(VERSION, LedgerStates.PENDING, 0, false, Collections.emptyMap());

        DbChangeModel change = migration.getChangeset().get(0);
        NopDbMigrationChange changeRow = changeRow(change, 0, LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        store.insertChange(changeRow);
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

    private IJdbcTemplate failingGuardTemplate(NopException error) {
        return (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if ("existsTable".equals(method.getName())) {
                        throw error;
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private NopDbMigrationHistory history(String state, LedgerRunKind attemptKind,
                                          int attempt, int applyAttempt) {
        NopDbMigrationHistory row = ledgerModel.newHistoryEntity();
        row.setVersion(VERSION);
        row.setState(state);
        row.setAttempt(attempt);
        row.setAttemptKind(attemptKind == null ? null : attemptKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChecksum("ledger-checksum");
        row.setChecksumVersion(LedgerChecksumVersions.V2);
        row.setType("VERSIONED");
        row.setDescription("constructed " + VERSION);
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private MigrationLedgerResidue residue(NopDbMigrationHistory row) {
        return new MigrationLedgerResidue(row, Collections.emptyList(), Collections.emptyList());
    }

    private MigrationLedgerResidue runningResidue(DbMigrationModel migration,
                                                  NopDbMigrationChange... changes) {
        NopDbMigrationHistory row = history(LedgerStates.RUNNING, LedgerRunKind.APPLY, 1, 1);
        if (migration != null) {
            row.setChecksum(MigrationChecksumAlgorithms.checksum(LedgerChecksumVersions.V2, migration));
        }
        return new MigrationLedgerResidue(row, Arrays.asList(changes), Collections.emptyList());
    }

    private MigrationLedgerResidue dirtyResidue(DbMigrationModel migration,
                                                NopDbMigrationChange... changes) {
        NopDbMigrationHistory row = history(LedgerStates.DIRTY, LedgerRunKind.APPLY, 1, 1);
        if (migration != null) {
            row.setChecksum(MigrationChecksumAlgorithms.checksum(LedgerChecksumVersions.V2, migration));
        }
        return new MigrationLedgerResidue(row, Arrays.asList(changes), Collections.emptyList());
    }

    private MigrationLedgerResidue rollbackResidue(int attempt, int applyAttempt,
                                                   List<NopDbMigrationChange> inverse,
                                                   List<NopDbMigrationChange> forward,
                                                   Boolean baseline, String checksumVersion) {
        NopDbMigrationHistory row = history(LedgerStates.ROLLING_BACK, LedgerRunKind.ROLLBACK,
                attempt, applyAttempt);
        row.setBaseline(baseline);
        row.setChecksumVersion(checksumVersion);
        return new MigrationLedgerResidue(row, inverse, forward);
    }

    private NopDbMigrationChange changeRow(DbChangeModel modelChange, int order, String state,
                                           LedgerRunKind runKind, int attempt, int applyAttempt) {
        NopDbMigrationChange row = ledgerModel.newChangeEntity();
        row.setVersion(VERSION);
        row.setAttempt(attempt);
        row.setChangeId(modelChange.getId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(order);
        row.setChangeType(modelChange.getType());
        row.setState(state);
        row.setChecksum(MigrationChecksumAlgorithms.changeChecksum(LedgerChecksumVersions.V2, modelChange));
        row.setChecksumVersion(LedgerChecksumVersions.V2);
        row.setInstalledOn(LocalDateTime.now());
        return row;
    }

    private List<NopDbMigrationChange> exactInverse(DbMigrationModel migration) {
        List<DbChangeModel> rollback = migration.getRollback().getChanges();
        List<NopDbMigrationChange> rows = new ArrayList<>();
        for (int k = 0; k < rollback.size(); k++) {
            rows.add(changeRow(rollback.get(rollback.size() - 1 - k), k,
                    LedgerStates.SUCCEEDED, LedgerRunKind.ROLLBACK, 2, 1));
        }
        return rows;
    }

    private List<NopDbMigrationChange> compensatedForward(DbMigrationModel migration) {
        List<NopDbMigrationChange> rows = new ArrayList<>();
        for (int i = 0; i < migration.getChangeset().size(); i++) {
            rows.add(changeRow(migration.getChangeset().get(i), i,
                    LedgerStates.COMPENSATED, LedgerRunKind.APPLY, 1, 1));
        }
        return rows;
    }

    private DbMigrationModel migration(DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(VERSION);
        migration.setDescription("test migration " + VERSION);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private DbMigrationModel migrationWithRollback(List<DbChangeModel> changes,
                                                   List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = migration(changes.toArray(new DbChangeModel[0]));
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(new ArrayList<>(rollbackChanges));
        migration.setRollback(rollback);
        return migration;
    }

    /**
     * A migration whose single change is served by a handler with the requested
     * declarations. The change model is a plain {@code SqlChange} with the probe type;
     * the classifier never renders it.
     */
    private DbMigrationModel probeMigration(GuardKind guardKind, ReplayClass replayClass,
                                            Atomicity atomicity) {
        handlers.override(new DeclaredHandler(PROBE,
                declarations(guardKind, replayClass, atomicity)));
        SqlChange change = new SqlChange();
        change.setId("p1");
        change.setType(PROBE);
        change.setBody("SELECT 1");
        return migration(change);
    }

    private static ChangeDeclarations declarations(GuardKind guardKind, ReplayClass replayClass,
                                                   Atomicity atomicity) {
        return new ChangeDeclarations(guardKind, replayClass, atomicity,
                Reversibility.EXACT, "inverseProbe", BeforeImageRequirement.NONE);
    }

    private SqlChange sql(String id) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody("CREATE TABLE t_" + id + " (id INT)");
        return change;
    }

    private InsertDataChange insert(String id) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        return change;
    }

    private CustomChange custom(String id) {
        CustomChange change = new CustomChange();
        change.setId(id);
        change.setType("customChange");
        return change;
    }

    private AlterColumnChange alterColumn(String id) {
        AlterColumnChange change = new AlterColumnChange();
        change.setId(id);
        change.setType("alterColumn");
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

    /**
     * Handler with fully explicit declarations, used to reach every replay class and
     * atomicity value without inventing a production change type.
     */
    private static final class DeclaredHandler implements IMigrationChangeHandler {
        private final String changeType;
        private final ChangeDeclarations declarations;

        DeclaredHandler(String changeType, ChangeDeclarations declarations) {
            this.changeType = changeType;
            this.declarations = declarations;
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
        public IInverseChangeGenerator getInverseGenerator() {
            return context -> {
                SqlChange inverse = new SqlChange();
                inverse.setId(context.getInverseChangeId());
                inverse.setType("inverseProbe");
                inverse.setBody("SELECT 1");
                return inverse;
            };
        }

        @Override
        public void validate(DbChangeModel change, MigrationRenderContext context) {
            // the classifier never validates or renders
        }

        @Override
        public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
            throw new AssertionError("the classifier must never render a change");
        }
    }

    /**
     * Ledger store that fails the test on any write: classification must only read.
     */
    private static final class NoWriteLedgerStore extends MigrationLedgerStore {
        private int writeAttempts;

        NoWriteLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        int getWriteAttempts() {
            return writeAttempts;
        }

        @Override
        public void insertHistoryIfAbsent(NopDbMigrationHistory seed) {
            writeAttempts++;
            throw new AssertionError("classification must not insert a history row");
        }

        @Override
        public int beginApply(String version, String expectedState, int expectedAttempt,
                              boolean repeatable, Map<String, Object> metadata) {
            writeAttempts++;
            throw new AssertionError("classification must not begin an attempt");
        }

        @Override
        public void finishApply(String version, int attempt, String terminalState, long executionTime,
                                String errorCode, String errorMessage) {
            writeAttempts++;
            throw new AssertionError("classification must not finish an attempt");
        }

        @Override
        public int beginRollback(String version, int expectedAttempt, Map<String, Object> metadata) {
            writeAttempts++;
            throw new AssertionError("classification must not begin a rollback");
        }

        @Override
        public void finishRollback(String version, int attempt, String terminalState,
                                   long executionTime, String errorCode, String errorMessage) {
            writeAttempts++;
            throw new AssertionError("classification must not finish a rollback");
        }

        @Override
        public void resetToPending(String version, int attempt) {
            writeAttempts++;
            throw new AssertionError("classification must not reset a row");
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            writeAttempts++;
            throw new AssertionError("classification must not insert a change row");
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            writeAttempts++;
            throw new AssertionError("classification must not finish a change");
        }
    }
}
