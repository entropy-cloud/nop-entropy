package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.BLOCK;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.CONTINUE_NEXT_CHANGE;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.FINALIZE_APPLY_SUCCEEDED;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.FINALIZE_ROLLBACK_ROLLED_BACK;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.MARK_ALREADY_SATISFIED;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.MARK_APPLY_DIRTY;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.MARK_ROLLBACK_DIRTY;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.START_RESUME_UNIT;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Action.THROW_INCONSISTENT;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.P1;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.P3;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R0;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R1;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R2;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R3;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R4;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R5;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R6;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R7;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R7B;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R8;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R9;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R10;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R11;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R12;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R12B;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R13;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R14A;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R14B;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R15;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Rule.R_ELSE;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.ALREADY_SATISFIED;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.BLOCKED;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.FINALIZE_ROLLED_BACK;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.FINALIZE_SUCCEEDED;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.LEDGER_INCONSISTENT;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.SAFE_CONTINUE_FIRST;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.SAFE_CONTINUE_NEXT;
import static io.nop.db.migration.core.MigrationRecoveryDecision.Verdict.UNSAFE;

/**
 * The recovery decision table (plan D3, design 04 §五). It is a pure function: it
 * reads the residue, the migration model, the handler declarations and (through the
 * caller-supplied {@link GuardEvaluator}) the live guard, and returns exactly one
 * {@link MigrationRecoveryDecision}. It never writes the ledger, never executes a
 * migration and never renders SQL.
 *
 * <p>The rows are matched in the documented order. {@code R0} is the only row that
 * reports an inconsistency without marking the row {@code DIRTY}; {@code R1} (which
 * also carries {@code P2}), the unsafe rows and the {@code R_else} fallback all end in
 * a {@code DIRTY} verdict. {@code R2}/{@code R3}/{@code R12}/{@code R13} are the only
 * rows that let a command continue, and {@code R2}/{@code R13} are the only rows that
 * execute forward business statements. {@code R14a} only finalizes a proved-complete
 * rollback and ends the command; every other rollback residue is {@code R14b}
 * ({@code DIRTY}).
 *
 * <p>Two preconditions are not numbered rows: {@code P1} (the history checksum of a
 * {@code RUNNING} APPLY attempt must match the current model, recomputed with the
 * stored algorithm version) and {@code P3} (an execution action requires the
 * migration to match the current context/labels and not be ignored). {@code P4} is
 * expressed by the {@code R7}/{@code R7b}/{@code R12} branch of a DDL-transaction
 * capable dialect.
 */
public final class MigrationRecoveryClassifier {

    /**
     * The read-only guard evaluation of one change. The classifier calls it only for
     * the single {@code RUNNING} change of an APPLY attempt whose handler declares a
     * guard; database/permission/IO errors must propagate unchanged (they are never
     * translated into a guard result or a decision).
     */
    @FunctionalInterface
    public interface GuardEvaluator {
        GuardOutcome evaluate(DbChangeModel change, IMigrationChangeHandler handler);
    }

    private MigrationRecoveryClassifier() {
    }

    /**
     * Classifies one residual history row.
     *
     * @param residue                the residual row with its attempt change rows
     * @param migration              the current migration model, or {@code null} when the
     *                               file no longer exists
     * @param handlers               the handler registry (never {@code null})
     * @param guardEvaluator         the live guard evaluation, or {@code null} when no
     *                               JDBC context is available
     * @param ddlTransactionSupported the dialect capability bit
     * @param matchesCommandFilters  whether the migration matches the current
     *                               context/labels and is not {@code ignore} /
     *                               {@code runOn=NEVER}
     * @param currentChecksum        the migration checksum recomputed with the history
     *                               row's stored algorithm version, or {@code null}
     *                               when it can not be computed
     */
    public static MigrationRecoveryDecision classify(MigrationLedgerResidue residue,
                                                     DbMigrationModel migration,
                                                     MigrationHandlerRegistry handlers,
                                                     GuardEvaluator guardEvaluator,
                                                     boolean ddlTransactionSupported,
                                                     boolean matchesCommandFilters,
                                                     String currentChecksum) {
        if (residue == null) {
            throw new IllegalArgumentException("the recovery residue must not be null");
        }
        if (handlers == null) {
            throw new IllegalArgumentException("the handler registry must not be null");
        }
        NopDbMigrationHistory history = residue.getHistory();
        String state = history.getState();

        // R0: an unknown state token is reported, never filtered away and never
        // rewritten to DIRTY by the classifier.
        if (!isKnownHistoryState(state)) {
            return new MigrationRecoveryDecision(R0, LEDGER_INCONSISTENT, THROW_INCONSISTENT,
                    false, false, state == null
                    ? "the residual history row has no state token"
                    : "the history state token '" + state + "' is not defined by the state machine",
                    null);
        }
        for (NopDbMigrationChange change : allChanges(residue)) {
            if (!isKnownChangeState(change.getState())) {
                return new MigrationRecoveryDecision(R0, LEDGER_INCONSISTENT, THROW_INCONSISTENT,
                        false, false, "the change row " + change.getChangeId()
                        + " has an undefined state token '" + change.getState() + "'",
                        null);
            }
        }

        // R1 / P2: shape, attempt identity, model identity, handler existence.
        MigrationRecoveryShape.Problem shape = MigrationRecoveryShape.check(residue);
        if (shape != null) {
            return ledgerInconsistent(residue, shape.getDetail());
        }
        String identityProblem = checkModelIdentity(residue, migration, handlers);
        if (identityProblem != null) {
            return ledgerInconsistent(residue, identityProblem);
        }

        // R15: an existing DIRTY row blocks. Its repair options are recomputed from
        // the current ledger and guard evidence; the candidate is diagnostic only.
        if (LedgerStates.DIRTY.equals(state)) {
            MigrationRecoveryDecision candidate = repairCandidate(residue, migration, handlers,
                    guardEvaluator, ddlTransactionSupported, matchesCommandFilters, currentChecksum);
            return new MigrationRecoveryDecision(R15, BLOCKED, BLOCK,
                    false, false,
                    "the history row is already DIRTY for attempt " + residue.getAttempt()
                            + "; only an explicit repair can change it",
                    candidate);
        }

        if (LedgerStates.RUNNING.equals(state)) {
            return classifyApply(residue, migration, handlers, guardEvaluator,
                    ddlTransactionSupported, matchesCommandFilters, currentChecksum, true);
        }
        if (LedgerStates.ROLLING_BACK.equals(state)) {
            return classifyRollback(residue, migration, handlers);
        }

        // R_else: a known but non-residual history state reached the classifier.
        // The fallback is never "continue".
        return new MigrationRecoveryDecision(R_ELSE, LEDGER_INCONSISTENT, MARK_APPLY_DIRTY,
                false, true, "the history state '" + state
                + "' is not a residual state; the combination is not classified by the decision table",
                null);
    }

    /**
     * Classifies one repair target as if its history row were {@code RUNNING}: the repair
     * entry owns {@code FAILED} / {@code DIRTY} rows, so it needs the same shape, model
     * identity and P1 checksum checks as a residual row, without the {@code R15} blocking
     * verdict that exists only for {@code DIRTY}. Returns {@code null} for a rollback run,
     * which repair never resumes.
     *
     * <p>The returned decision is diagnostic input: the caller maps {@code R12} to "report
     * only" (a repair resume never finalizes a {@code DIRTY}/{@code FAILED} row as
     * {@code SUCCEEDED}) and only executes the actions {@code R2}/{@code R3}/{@code R13}
     * (and the explicit retry decided from {@code R9}/{@code R11}).</p>
     */
    public static MigrationRecoveryDecision classifyForRepair(MigrationLedgerResidue residue,
                                                              DbMigrationModel migration,
                                                              MigrationHandlerRegistry handlers,
                                                              GuardEvaluator guardEvaluator,
                                                              boolean ddlTransactionSupported,
                                                              boolean matchesCommandFilters,
                                                              String currentChecksum) {
        if (residue == null) {
            throw new IllegalArgumentException("the repair residue must not be null");
        }
        if (handlers == null) {
            throw new IllegalArgumentException("the handler registry must not be null");
        }
        if (!LedgerRunKind.APPLY.name().equals(residue.getAttemptKind())) {
            return null;
        }
        for (NopDbMigrationChange change : allChanges(residue)) {
            if (!isKnownChangeState(change.getState())) {
                return new MigrationRecoveryDecision(R0, LEDGER_INCONSISTENT, THROW_INCONSISTENT,
                        false, false, "the change row " + change.getChangeId()
                        + " has an undefined state token '" + change.getState() + "'", null);
            }
        }
        MigrationRecoveryShape.Problem shape = MigrationRecoveryShape.check(residue);
        if (shape != null) {
            return ledgerInconsistent(residue, shape.getDetail());
        }
        String identityProblem = checkModelIdentity(residue, migration, handlers);
        if (identityProblem != null) {
            return ledgerInconsistent(residue, identityProblem);
        }
        return classifyApply(residue, migration, handlers, guardEvaluator,
                ddlTransactionSupported, matchesCommandFilters, currentChecksum, true);
    }

    // ------------------------------------------------------------------
    // APPLY path (history RUNNING)
    // ------------------------------------------------------------------

    private static MigrationRecoveryDecision classifyApply(MigrationLedgerResidue residue,
                                                           DbMigrationModel migration,
                                                           MigrationHandlerRegistry handlers,
                                                           GuardEvaluator guardEvaluator,
                                                           boolean ddlTransactionSupported,
                                                           boolean matchesCommandFilters,
                                                           String currentChecksum,
                                                           boolean checkP1) {
        NopDbMigrationHistory history = residue.getHistory();
        List<NopDbMigrationChange> changes = residue.getAttemptChanges();

        // P1: the history checksum of a RUNNING APPLY attempt must be comparable and
        // equal to the current model. A legacy/missing/unregistered version is not
        // comparable: the model identity is unproven.
        if (checkP1) {
            MigrationRecoveryDecision p1 = checkChecksum(history, currentChecksum);
            if (p1 != null) {
                return p1;
            }
        }

        // R12b: a compensation ran for this APPLY attempt (inverse rows live in their own
        // attempt, so the shape rules of R1 do not see them). Even when every forward row is
        // successful - the crash window between the last inverse and the history terminal
        // write - the attempt must never be finalized as SUCCEEDED nor resumed forward: the
        // explicit repair entry decides. Forward rows in COMPENSATED / COMPENSATION_FAILED
        // are already rejected by R1's allowed-state rule.
        MigrationRecoveryDecision compensationEvidence = compensationEvidence(residue);
        if (compensationEvidence != null) {
            return compensationEvidence;
        }

        // P4: on a DDL-transaction capable dialect there is no resume execution.
        // Only finalizing a proved-complete attempt is allowed.
        if (ddlTransactionSupported) {
            if (residue.hasRunningChange()) {
                return dirty(R7, residue, "the dialect supports DDL transactions, so a still "
                        + "unfinished change row means the unit boundary assumption is broken; "
                        + "recovery must not execute DDL without the unit transaction");
            }
            if (canFinalizeSucceeded(residue, migration)) {
                return new MigrationRecoveryDecision(R12, FINALIZE_SUCCEEDED, FINALIZE_APPLY_SUCCEEDED,
                        false, true, "every model change has a successful row and no RUNNING/FAILED row "
                        + "remains; only the history terminal state is missing", null);
            }
            return dirty(R7B, residue, "the dialect supports DDL transactions and every change row is "
                    + "terminal, but the attempt is not provably complete (unstarted, FAILED or SKIPPED "
                    + "changes); a true-transaction dialect is never resumed");
        }

        // R2: RUNNING with no change row yet and the migration is executable.
        if (changes.isEmpty()) {
            if (!matchesCommandFilters) {
                return filtered();
            }
            return new MigrationRecoveryDecision(R2, SAFE_CONTINUE_FIRST, START_RESUME_UNIT,
                    true, true, "the attempt has no change row yet; the resume unit starts at the "
                    + "first change and executes it forward", null);
        }

        // R3-R10: exactly one RUNNING change row.
        List<NopDbMigrationChange> running = residue.getRunningChanges();
        if (running.size() == 1) {
            return classifyRunningChange(residue, migration, handlers, guardEvaluator, running.get(0));
        }

        // R11/R12/R13: no RUNNING row.
        NopDbMigrationChange firstNonSuccess = residue.getFirstNonSuccessChange();
        if (firstNonSuccess != null) {
            if (LedgerStates.FAILED.equals(firstNonSuccess.getState())
                    || LedgerStates.SKIPPED.equals(firstNonSuccess.getState())) {
                return dirty(R11, residue, "the first non-success change " + firstNonSuccess.getChangeId()
                        + " is " + firstNonSuccess.getState()
                        + "; there is no automatic retry, a repair decides");
            }
            return new MigrationRecoveryDecision(R_ELSE, LEDGER_INCONSISTENT, MARK_APPLY_DIRTY,
                    false, true, "the first non-success change " + firstNonSuccess.getChangeId()
                    + " has the unclassified state " + firstNonSuccess.getState(), null);
        }
        if (canFinalizeSucceeded(residue, migration)) {
            return new MigrationRecoveryDecision(R12, FINALIZE_SUCCEEDED, FINALIZE_APPLY_SUCCEEDED,
                    false, true, "every model change has a successful row; the history row is the only "
                    + "missing commit point", null);
        }
        if (hasUnstartedChanges(residue, migration)) {
            if (!matchesCommandFilters) {
                return filtered();
            }
            return new MigrationRecoveryDecision(R13, SAFE_CONTINUE_NEXT, CONTINUE_NEXT_CHANGE,
                    true, true, "the success prefix is complete and no RUNNING row exists; the resume "
                    + "unit continues at the next unstarted change", null);
        }
        return new MigrationRecoveryDecision(R_ELSE, LEDGER_INCONSISTENT, MARK_APPLY_DIRTY,
                false, true, "the attempt rows are neither a success prefix with unstarted changes "
                + "nor a complete attempt", null);
    }

    private static MigrationRecoveryDecision classifyRunningChange(MigrationLedgerResidue residue,
                                                                   DbMigrationModel migration,
                                                                   MigrationHandlerRegistry handlers,
                                                                   GuardEvaluator guardEvaluator,
                                                                   NopDbMigrationChange row) {
        List<DbChangeModel> changeset = applyChangeset(migration);
        DbChangeModel change = changeset.get(row.getChangeOrder());
        IMigrationChangeHandler handler = handlers.get(row.getChangeType());
        if (handler == null) {
            // R1 already rejected a missing handler; never fall through to "continue".
            return dirty(R1, residue, "no handler is registered for change type " + row.getChangeType());
        }
        GuardKind guardKind = handler.getDeclarations().getGuardKind();
        if (guardKind == null) {
            throw invalidDeclaration(handler, "guardKind is null (there is no optimistic default)");
        }
        if (guardKind == GuardKind.NONE) {
            return dirty(R5, residue, "change " + row.getChangeId()
                    + " declares no guard: there is no evidence that its effect was reached");
        }
        GuardOutcome outcome = guardEvaluator == null ? null : guardEvaluator.evaluate(change, handler);
        if (outcome == null) {
            return dirty(R4, residue, "the guard outcome of change " + row.getChangeId()
                    + " is missing; absence of evidence is never treated as satisfied");
        }
        GuardResult result = outcome.getResult();
        if (result == null) {
            throw invalidDeclaration(handler, "the guard returned no result value");
        }
        switch (result) {
            case SATISFIED:
                return new MigrationRecoveryDecision(R3, ALREADY_SATISFIED, MARK_ALREADY_SATISFIED,
                        false, true, "the guard proves that the effect of change " + row.getChangeId()
                        + " already exists" + evidence(outcome)
                        + "; record ALREADY_SATISFIED and execute no statement", null);
            case CONFLICT:
                return dirty(R4, residue, "the guard of change " + row.getChangeId()
                        + " reports CONFLICT: expected " + outcome.getExpected()
                        + ", actual " + outcome.getActual());
            case UNKNOWN:
                return dirty(R4, residue, "the guard of change " + row.getChangeId()
                        + " can not decide whether the effect was reached: " + outcome.getActual());
            case UNSATISFIED:
                return classifyUnsatisfied(residue, handler, row);
            default:
                throw invalidDeclaration(handler, "unclassified guard result: " + result);
        }
    }

    /**
     * Compensation evidence of one APPLY attempt: an inverse-operation row whose
     * {@code apply_attempt} is the attempt itself. Such an attempt was already adjudicated as
     * failed and partially (or completely) compensated; finalizing it as {@code SUCCEEDED}
     * would erase that evidence and resume would run forward changes on a compensated database.
     */
    private static MigrationRecoveryDecision compensationEvidence(MigrationLedgerResidue residue) {
        Integer applyAttempt = residue.getApplyAttempt() != null && residue.getApplyAttempt() > 0
                ? residue.getApplyAttempt() : residue.getAttempt();
        for (NopDbMigrationChange row : residue.getOtherAttemptChanges()) {
            if (!LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())) {
                continue;
            }
            if (row.getApplyAttempt() == null || !row.getApplyAttempt().equals(applyAttempt)) {
                continue;
            }
            return dirty(R12B, residue, "the apply attempt " + applyAttempt
                    + " has an inverse-operation row (" + row.getChangeId() + " in attempt "
                    + row.getAttempt() + ", state " + row.getState()
                    + "): the attempt was compensated and is never finalized as SUCCEEDED; "
                    + "the explicit repair entry decides");
        }
        return null;
    }

    private static MigrationRecoveryDecision classifyUnsatisfied(MigrationLedgerResidue residue,
                                                                 IMigrationChangeHandler handler,
                                                                 NopDbMigrationChange row) {
        ReplayClass replayClass = handler.getDeclarations().getReplayClass();
        Atomicity atomicity = handler.getDeclarations().getAtomicity();
        if (replayClass == null) {
            throw invalidDeclaration(handler, "replayClass is null (there is no optimistic default)");
        }
        if (atomicity == null) {
            throw invalidDeclaration(handler, "atomicity is null (there is no optimistic default)");
        }
        if (replayClass == ReplayClass.TRANSACTIONAL_ONLY) {
            return dirty(R6, residue, "change " + row.getChangeId()
                    + " is TRANSACTIONAL_ONLY and the dialect can not roll back DDL");
        }
        if (atomicity == Atomicity.MULTI_STATEMENT) {
            return dirty(R8, residue, "the guard reports UNSATISFIED and change " + row.getChangeId()
                    + " may render several statements: a partial completion is possible");
        }
        switch (replayClass) {
            case GUARDED:
            case REPLAY_SAFE:
                // WI7 deliberately does not retry: retry and compensation belong to
                // the repair decision entry point.
                return dirty(R9, residue, "the guard reports UNSATISFIED for the single-statement "
                        + row.getChangeId() + " (" + replayClass + "); this recovery does not retry");
            case NON_REPLAYABLE:
            case MANUAL:
                return dirty(R10, residue, "change " + row.getChangeId() + " is " + replayClass
                        + ": it is never replayed automatically");
            default:
                throw invalidDeclaration(handler, "unclassified replayClass: " + replayClass);
        }
    }

    // ------------------------------------------------------------------
    // ROLLBACK path (history ROLLING_BACK)
    // ------------------------------------------------------------------

    private static MigrationRecoveryDecision classifyRollback(MigrationLedgerResidue residue,
                                                              DbMigrationModel migration,
                                                              MigrationHandlerRegistry handlers) {
        NopDbMigrationHistory history = residue.getHistory();
        List<NopDbMigrationChange> inverseRows = residue.getAttemptChanges();
        Integer applyAttempt = history.getApplyAttempt();
        List<NopDbMigrationChange> forwardRows = forwardRows(residue, applyAttempt);
        InverseChangeResolver.IdentityResolution expected = new InverseChangeResolver(handlers)
                .resolveIdentity(migration, forwardRows, forwardRows.isEmpty());
        String problem = expected.getProblem();

        if (problem == null) {
            Map<Integer, InverseChangeResolver.Identity> byPosition = new java.util.LinkedHashMap<>();
            for (InverseChangeResolver.Identity identity : expected.getIdentities()) {
                byPosition.put(identity.getPosition(), identity);
            }
            if (inverseRows.size() != byPosition.size()) {
                problem = "the rollback attempt has " + inverseRows.size()
                        + " inverse change row(s) but the identity plan has " + byPosition.size();
            } else {
                for (NopDbMigrationChange row : inverseRows) {
                    InverseChangeResolver.Identity identity = byPosition.get(row.getChangeOrder());
                    if (identity == null) {
                        problem = "the inverse row " + row.getChangeId() + " has position "
                                + row.getChangeOrder() + " but no inverse is expected there";
                        break;
                    }
                    if (!Objects.equals(row.getChangeId(), identity.getChangeId())
                            || !Objects.equals(row.getChangeType(), identity.getChangeType())) {
                        problem = "the inverse row at position " + row.getChangeOrder() + " is "
                                + row.getChangeId() + "/" + row.getChangeType() + " but "
                                + identity.getChangeId() + "/" + identity.getChangeType()
                                + " is expected";
                        break;
                    }
                    if (!LedgerStates.SUCCEEDED.equals(row.getState())) {
                        problem = "the inverse row " + row.getChangeId() + " is " + row.getState()
                                + ", not SUCCEEDED";
                        break;
                    }
                }
            }
        }

        if (problem == null) {
            if (forwardRows.isEmpty()) {
                boolean importOrBaseline = Boolean.TRUE.equals(history.getBaseline())
                        || MigrationChecksumAlgorithms.isLegacy(history.getChecksumVersion());
                // The attempt sequence is shared and monotonic: a rollback residue
                // normally has attempt = apply_attempt + 1 (the forward attempt was 1).
                boolean rollbackRun = LedgerRunKind.ROLLBACK.name().equals(history.getAttemptKind());
                boolean attemptAfterApply = history.getAttempt() != null
                        && applyAttempt != null && history.getAttempt() > applyAttempt;
                if (!(Integer.valueOf(1).equals(applyAttempt) && rollbackRun && attemptAfterApply
                        && importOrBaseline)) {
                    problem = "there are no forward change rows and the history row does not prove "
                            + "an imported/baseline version (attempt=" + history.getAttempt()
                            + ", applyAttempt=" + applyAttempt + ", attemptKind=" + history.getAttemptKind()
                            + ", baseline=" + history.getBaseline()
                            + ", checksumVersion=" + history.getChecksumVersion() + ")";
                }
            } else {
                for (NopDbMigrationChange forward : forwardRows) {
                    if (LedgerStates.ALREADY_SATISFIED.equals(forward.getState())) {
                        // consumed at apply time: no inverse row and no ledger change
                        continue;
                    }
                    if (!LedgerStates.COMPENSATED.equals(forward.getState())) {
                        problem = "the forward change " + forward.getChangeId() + " is "
                                + forward.getState() + ", not COMPENSATED";
                        break;
                    }
                }
            }
        }

        if (problem == null) {
            return new MigrationRecoveryDecision(R14A, FINALIZE_ROLLED_BACK,
                    FINALIZE_ROLLBACK_ROLLED_BACK, false, true,
                    "every expected inverse row is present in order and succeeded, "
                            + "and every forward row is compensated; finalize ROLLED_BACK and end the command",
                    null);
        }
        return dirty(R14B, residue, problem + "; the rollback is not continued automatically");
    }

    // ------------------------------------------------------------------
    // preconditions and model identity
    // ------------------------------------------------------------------

    private static MigrationRecoveryDecision checkChecksum(NopDbMigrationHistory history,
                                                           String currentChecksum) {
        String ledgerChecksum = history.getChecksum();
        String checksumVersion = history.getChecksumVersion();
        if (MigrationChecksumAlgorithms.isLegacy(checksumVersion)) {
            return checksumMismatch(history, currentChecksum,
                    "the history checksum is not comparable (legacy or missing checksum version)");
        }
        if (!MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            return checksumMismatch(history, currentChecksum,
                    "the history checksum is not comparable (unregistered checksum version)");
        }
        if (ledgerChecksum == null || currentChecksum == null) {
            return checksumMismatch(history, currentChecksum,
                    "the history checksum is not comparable (a checksum value is missing)");
        }
        if (!ledgerChecksum.equals(currentChecksum)) {
            return checksumMismatch(history, currentChecksum, "the history checksum differs from "
                    + "the current migration model");
        }
        return null;
    }

    private static MigrationRecoveryDecision checksumMismatch(NopDbMigrationHistory history,
                                                              String currentChecksum,
                                                              String reason) {
        return new MigrationRecoveryDecision(P1, UNSAFE, MARK_APPLY_DIRTY, false, true,
                reason + ": ledgerChecksum=" + history.getChecksum()
                        + ", currentChecksum=" + currentChecksum
                        + ", checksumVersion=" + history.getChecksumVersion(),
                null);
    }

    private static MigrationRecoveryDecision filtered() {
        return new MigrationRecoveryDecision(P3, UNSAFE, MARK_APPLY_DIRTY, false, true,
                "the migration is ignored, runOn=NEVER or does not match the current context/labels: "
                        + "recovery may only make a ledger decision for it, never execute it",
                null);
    }

    private static String checkModelIdentity(MigrationLedgerResidue residue, DbMigrationModel migration,
                                             MigrationHandlerRegistry handlers) {
        boolean rollbackAttempt = LedgerRunKind.ROLLBACK.name().equals(residue.getAttemptKind());
        if (rollbackAttempt) {
            return checkRollbackIdentity(residue, migration, handlers);
        }
        List<DbChangeModel> changeset = applyChangeset(migration);

        if (migration == null) {
            return "no migration model is available for version " + residue.getVersion();
        }
        if (changeset == null) {
            changeset = Collections.emptyList();
        }

        int lastOrder = -1;
        for (NopDbMigrationChange row : residue.getAttemptChanges()) {
            int order = row.getChangeOrder();
            if (order < 0) {
                return "change row " + row.getChangeId() + " has a negative position";
            }
            if (order <= lastOrder) {
                return "change rows are duplicated or out of order at position " + order;
            }
            lastOrder = order;
            if (order >= changeset.size()) {
                return "change row " + row.getChangeId() + " has position " + order
                        + " but the model has only " + changeset.size() + " change(s)";
            }
            DbChangeModel modelChange = changeset.get(order);
            if (!Objects.equals(row.getChangeId(), modelChange.getId())) {
                return "change at position " + order + " is " + row.getChangeId()
                        + " in the ledger but " + modelChange.getId() + " in the model";
            }
            if (!Objects.equals(row.getChangeType(), modelChange.getType())) {
                return "change " + row.getChangeId() + " is " + row.getChangeType()
                        + " in the ledger but " + modelChange.getType() + " in the model";
            }
            String checksumProblem = checkChangeChecksum(row, modelChange);
            if (checksumProblem != null) {
                return checksumProblem;
            }
            if (handlers.get(row.getChangeType()) == null) {
                return "no handler is registered for change type " + row.getChangeType()
                        + " (change " + row.getChangeId() + ")";
            }
        }

        for (int expected = 0; expected < residue.getAttemptChanges().size(); expected++) {
            if (residue.getAttemptChanges().get(expected).getChangeOrder() != expected) {
                return "the apply attempt change rows are not contiguous from 0: expected "
                        + "position " + expected;
            }
        }
        return null;
    }

    /**
     * Identity-only validation of a rollback attempt (plan D12): the expected inverse set
     * comes from the single resolver in identity-only mode (deterministic ids/types, no
     * before-image content), never from a second rollback-changeset parser.
     */
    private static String checkRollbackIdentity(MigrationLedgerResidue residue,
                                                DbMigrationModel migration,
                                                MigrationHandlerRegistry handlers) {
        Integer applyAttempt = residue.getApplyAttempt();
        List<NopDbMigrationChange> forwardRows = forwardRows(residue, applyAttempt);
        InverseChangeResolver.IdentityResolution expected = new InverseChangeResolver(handlers)
                .resolveIdentity(migration, forwardRows, forwardRows.isEmpty());
        if (expected.hasProblem()) {
            // an unprovable inverse set is not a ledger inconsistency: the rollback
            // classifier reports it as R14B (DIRTY), not as R1
            return null;
        }
        Map<Integer, InverseChangeResolver.Identity> byPosition = new java.util.LinkedHashMap<>();
        for (InverseChangeResolver.Identity identity : expected.getIdentities()) {
            byPosition.put(identity.getPosition(), identity);
        }
        int lastOrder = -1;
        for (NopDbMigrationChange row : residue.getAttemptChanges()) {
            int order = row.getChangeOrder();
            if (order < 0) {
                return "inverse change row " + row.getChangeId() + " has a negative position";
            }
            if (order <= lastOrder) {
                return "inverse change rows are duplicated or out of order at position " + order;
            }
            lastOrder = order;
            InverseChangeResolver.Identity identity = byPosition.get(order);
            if (identity == null) {
                return "inverse change row " + row.getChangeId() + " has position " + order
                        + " but no inverse is expected at that position";
            }
            if (!Objects.equals(row.getChangeId(), identity.getChangeId())) {
                return "inverse change at position " + order + " is " + row.getChangeId()
                        + " in the ledger but " + identity.getChangeId() + " is expected";
            }
            if (!Objects.equals(row.getChangeType(), identity.getChangeType())) {
                return "inverse change " + row.getChangeId() + " is " + row.getChangeType()
                        + " in the ledger but " + identity.getChangeType() + " is expected";
            }
            if (identity.getModel() != null) {
                String checksumProblem = checkChangeChecksum(row, identity.getModel());
                if (checksumProblem != null) {
                    return checksumProblem;
                }
            }
            if (handlers.get(row.getChangeType()) == null) {
                return "no handler is registered for inverse change type " + row.getChangeType()
                        + " (change " + row.getChangeId() + ")";
            }
        }
        return null;
    }

    private static String checkChangeChecksum(NopDbMigrationChange row, DbChangeModel modelChange) {
        String checksumVersion = row.getChecksumVersion();
        if (MigrationChecksumAlgorithms.isLegacy(checksumVersion)) {
            return "the checksum of change " + row.getChangeId()
                    + " is not comparable (legacy or missing checksum version)";
        }
        if (!MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            return "the checksum of change " + row.getChangeId()
                    + " is not comparable (unregistered checksum version " + checksumVersion + ")";
        }
        String modelChecksum = MigrationChecksumAlgorithms.changeChecksum(checksumVersion, modelChange);
        if (row.getChecksum() == null || !row.getChecksum().equals(modelChecksum)) {
            return "the checksum of change " + row.getChangeId() + " is " + row.getChecksum()
                    + " in the ledger but " + modelChecksum + " in the model";
        }
        return null;
    }

    private static boolean canFinalizeSucceeded(MigrationLedgerResidue residue, DbMigrationModel migration) {
        List<DbChangeModel> changeset = applyChangeset(migration);
        int modelSize = changeset == null ? 0 : changeset.size();
        if (residue.getAttemptChanges().size() != modelSize) {
            return false;
        }
        for (NopDbMigrationChange row : residue.getAttemptChanges()) {
            if (!MigrationLedgerResidue.isSuccess(row.getState())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasUnstartedChanges(MigrationLedgerResidue residue, DbMigrationModel migration) {
        List<DbChangeModel> changeset = applyChangeset(migration);
        int modelSize = changeset == null ? 0 : changeset.size();
        return residue.getAttemptChanges().size() < modelSize;
    }

    private static MigrationRecoveryDecision repairCandidate(MigrationLedgerResidue residue,
                                                             DbMigrationModel migration,
                                                             MigrationHandlerRegistry handlers,
                                                             GuardEvaluator guardEvaluator,
                                                             boolean ddlTransactionSupported,
                                                             boolean matchesCommandFilters,
                                                             String currentChecksum) {
        if (!LedgerRunKind.APPLY.name().equals(residue.getAttemptKind())) {
            // A DIRTY row of a rollback run can not be resumed as an apply and the
            // rollback itself can not be finalized from DIRTY.
            return null;
        }
        // The candidate answers "what would the table say if the history row were
        // RUNNING": it is diagnostic and never executes. P1 is scoped to a RUNNING
        // history row (D3), so it is not re-decided here.
        return classifyApply(residue, migration, handlers, guardEvaluator,
                ddlTransactionSupported, matchesCommandFilters, currentChecksum, false);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static List<DbChangeModel> applyChangeset(DbMigrationModel migration) {
        return migration == null ? null : migration.getChangeset();
    }

    private static List<NopDbMigrationChange> forwardRows(MigrationLedgerResidue residue,
                                                          Integer applyAttempt) {
        List<NopDbMigrationChange> rows = new ArrayList<>();
        if (applyAttempt == null || applyAttempt <= 0) {
            return rows;
        }
        for (NopDbMigrationChange row : residue.getOtherAttemptChanges()) {
            if (applyAttempt.equals(row.getAttempt())
                    && LedgerRunKind.APPLY.name().equals(row.getRunKind())) {
                rows.add(row);
            }
        }
        return rows;
    }

    private static List<NopDbMigrationChange> allChanges(MigrationLedgerResidue residue) {
        List<NopDbMigrationChange> all = new ArrayList<>(residue.getAttemptChanges());
        all.addAll(residue.getOtherAttemptChanges());
        return all;
    }

    private static String evidence(GuardOutcome outcome) {
        return outcome.getActual() == null ? "" : " (" + outcome.getActual() + ")";
    }

    private static boolean isKnownHistoryState(String state) {
        return io.nop.db.migration.ledger.LedgerStateMachine.isKnownHistoryState(state);
    }

    private static boolean isKnownChangeState(String state) {
        return io.nop.db.migration.ledger.LedgerStateMachine.isKnownChangeState(state);
    }

    private static MigrationRecoveryDecision dirty(MigrationRecoveryDecision.Rule rule,
                                                   MigrationLedgerResidue residue, String detail) {
        boolean rollback = LedgerRunKind.ROLLBACK.name().equals(residue.getAttemptKind());
        return new MigrationRecoveryDecision(rule, UNSAFE,
                rollback ? MARK_ROLLBACK_DIRTY : MARK_APPLY_DIRTY, false, true, detail, null);
    }

    /**
     * R1 reports a ledger shape/identity inconsistency. Unlike R0 it is a {@code DIRTY}
     * verdict (the row is marked with the evidence), but the verdict token stays
     * {@code LEDGER_INCONSISTENT}.
     */
    private static MigrationRecoveryDecision ledgerInconsistent(MigrationLedgerResidue residue,
                                                                 String detail) {
        boolean rollback = LedgerRunKind.ROLLBACK.name().equals(residue.getAttemptKind());
        return new MigrationRecoveryDecision(R1, LEDGER_INCONSISTENT,
                rollback ? MARK_ROLLBACK_DIRTY : MARK_APPLY_DIRTY, false, true, detail, null);
    }

    private static NopException invalidDeclaration(IMigrationChangeHandler handler, String detail) {
        return new NopException(ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION)
                .param(ARG_CHANGE_TYPE, handler.getChangeType())
                .param(ARG_DETAIL, detail);
    }

}
