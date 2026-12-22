package io.nop.db.migration.ledger;

import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One residual history row ({@code RUNNING} / {@code ROLLING_BACK} / {@code DIRTY}) together
 * with the change rows that belong to its attempt and the change rows of other attempts of the
 * same version.
 *
 * <p>The residue is pure data of the read surface: it decides nothing and writes nothing. The
 * recovery decision table (a later phase) consumes it; the cross-attempt rows exist because
 * the shape rules distinguish "at most one RUNNING change row in the attempt" from "a RUNNING
 * row mixed into another attempt" (design 04 §五, plan R1).</p>
 */
public final class MigrationLedgerResidue {

    private final NopDbMigrationHistory history;
    private final List<NopDbMigrationChange> attemptChanges;
    private final List<NopDbMigrationChange> otherAttemptChanges;

    public MigrationLedgerResidue(NopDbMigrationHistory history,
                                  List<NopDbMigrationChange> attemptChanges,
                                  List<NopDbMigrationChange> otherAttemptChanges) {
        this.history = history;
        this.attemptChanges = Collections.unmodifiableList(new ArrayList<>(attemptChanges));
        this.otherAttemptChanges = Collections.unmodifiableList(new ArrayList<>(otherAttemptChanges));
    }

    public NopDbMigrationHistory getHistory() {
        return history;
    }

    public String getVersion() {
        return history.getVersion();
    }

    public String getState() {
        return history.getState();
    }

    public Integer getAttempt() {
        return history.getAttempt();
    }

    public String getAttemptKind() {
        return history.getAttemptKind();
    }

    public Integer getApplyAttempt() {
        return history.getApplyAttempt();
    }

    /**
     * Whether this residue belongs to a rollback run: the history row is {@code ROLLING_BACK},
     * so the attempt rows are inverse operations ({@code run_kind=ROLLBACK}) and the forward
     * rows live in another attempt.
     */
    public boolean isRollbackResidue() {
        return LedgerStates.ROLLING_BACK.equals(getState());
    }

    /** The change rows of the residue attempt, ordered by changeset position. */
    public List<NopDbMigrationChange> getAttemptChanges() {
        return attemptChanges;
    }

    /** The change rows of every other attempt of the same version, ordered by attempt/position. */
    public List<NopDbMigrationChange> getOtherAttemptChanges() {
        return otherAttemptChanges;
    }

    /** The {@code RUNNING} change rows of the residue attempt. */
    public List<NopDbMigrationChange> getRunningChanges() {
        List<NopDbMigrationChange> running = new ArrayList<>();
        for (NopDbMigrationChange change : attemptChanges) {
            if (LedgerStates.RUNNING.equals(change.getState())) {
                running.add(change);
            }
        }
        return running;
    }

    /**
     * The {@code RUNNING} change rows of the same version that belong to another attempt. A
     * non-empty result is a mixed-attempt residue (plan R1), never a normal shape.
     */
    public List<NopDbMigrationChange> getForeignAttemptRunningChanges() {
        List<NopDbMigrationChange> running = new ArrayList<>();
        for (NopDbMigrationChange change : otherAttemptChanges) {
            if (LedgerStates.RUNNING.equals(change.getState())) {
                running.add(change);
            }
        }
        return running;
    }

    /** {@code SUCCEEDED + ALREADY_SATISFIED} rows of the residue attempt (the success prefix). */
    public int getSuccessPrefixCount() {
        int count = 0;
        for (NopDbMigrationChange change : attemptChanges) {
            if (isSuccess(change.getState())) {
                count++;
            }
        }
        return count;
    }

    public boolean hasRunningChange() {
        return !getRunningChanges().isEmpty();
    }

    /** Whether any row of the version (any attempt) is in one of the given states. */
    public boolean hasAnyRowInState(String... states) {
        for (NopDbMigrationChange change : attemptChanges) {
            if (matches(change.getState(), states)) {
                return true;
            }
        }
        for (NopDbMigrationChange change : otherAttemptChanges) {
            if (matches(change.getState(), states)) {
                return true;
            }
        }
        return false;
    }

    /** The first non-success attempt row, or {@code null} when all rows succeeded. */
    public NopDbMigrationChange getFirstNonSuccessChange() {
        for (NopDbMigrationChange change : attemptChanges) {
            if (!isSuccess(change.getState())) {
                return change;
            }
        }
        return null;
    }

    public static boolean isSuccess(String state) {
        return LedgerStates.SUCCEEDED.equals(state) || LedgerStates.ALREADY_SATISFIED.equals(state);
    }

    private static boolean matches(String state, String[] states) {
        for (String candidate : states) {
            if (candidate.equals(state)) {
                return true;
            }
        }
        return false;
    }
}
