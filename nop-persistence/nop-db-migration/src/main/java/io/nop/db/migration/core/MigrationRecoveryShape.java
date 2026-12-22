package io.nop.db.migration.core;

import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerResidue;

import java.util.HashSet;
import java.util.Set;

/**
 * The ledger-only shape rules of R1 (plan D3, design 04 §五): attempt identity,
 * attempt-kind consistency, the states allowed in an attempt, the success-prefix
 * invariant, "at most one {@code RUNNING} change row" and "no {@code RUNNING} row
 * of another attempt is mixed in".
 *
 * <p>The decision table turns a problem into the R1 verdict, which the recovery
 * execution records as a conditional {@code DIRTY} write. An unknown state token
 * is rejected earlier by the residual scanner (it can not be written for). Model-
 * dependent identity checks (change id/type/checksum against the migration model,
 * handler existence) are added by the classifier because they need the parsed
 * model.</p>
 */
public final class MigrationRecoveryShape {

    private static final Set<String> APPLY_ATTEMPT_CHANGE_STATES = setOf(
            LedgerStates.RUNNING, LedgerStates.SUCCEEDED, LedgerStates.ALREADY_SATISFIED,
            LedgerStates.FAILED, LedgerStates.SKIPPED);

    private static final Set<String> ROLLBACK_ATTEMPT_CHANGE_STATES = setOf(
            LedgerStates.RUNNING, LedgerStates.SUCCEEDED, LedgerStates.FAILED, LedgerStates.SKIPPED);

    private MigrationRecoveryShape() {
    }

    /**
     * One shape violation: the offending change identity (when the problem is
     * change-level), its state, the ledger table and a human-readable detail.
     */
    public static final class Problem {
        private final String changeId;
        private final String state;
        private final String tableName;
        private final String detail;

        Problem(String changeId, String state, String tableName, String detail) {
            this.changeId = changeId;
            this.state = state;
            this.tableName = tableName;
            this.detail = detail;
        }

        public String getChangeId() {
            return changeId;
        }

        public String getState() {
            return state;
        }

        public String getTableName() {
            return tableName;
        }

        public String getDetail() {
            return detail;
        }
    }

    /**
     * @return the first shape problem, or {@code null} when the residue is shaped
     * like a ledger row of a known attempt
     */
    public static Problem check(MigrationLedgerResidue residue) {
        String version = residue.getVersion();
        Integer attempt = residue.getAttempt();
        String state = residue.getState();
        if (attempt == null || attempt <= 0) {
            return new Problem(null, state, MigrationLedgerModel.HISTORY_TABLE_NAME,
                    "the residual history row has no positive attempt");
        }
        String attemptKind = residue.getAttemptKind();
        if (!LedgerRunKind.APPLY.name().equals(attemptKind) && !LedgerRunKind.ROLLBACK.name().equals(attemptKind)) {
            return new Problem(null, state, MigrationLedgerModel.HISTORY_TABLE_NAME,
                    "the residual history row has no APPLY/ROLLBACK attempt kind");
        }
        if (LedgerStates.RUNNING.equals(state) && !LedgerRunKind.APPLY.name().equals(attemptKind)) {
            return new Problem(null, state, MigrationLedgerModel.HISTORY_TABLE_NAME,
                    "a RUNNING history row must carry attempt_kind=APPLY");
        }
        if (LedgerStates.ROLLING_BACK.equals(state) && !LedgerRunKind.ROLLBACK.name().equals(attemptKind)) {
            return new Problem(null, state, MigrationLedgerModel.HISTORY_TABLE_NAME,
                    "a ROLLING_BACK history row must carry attempt_kind=ROLLBACK");
        }

        boolean rollbackAttempt = LedgerRunKind.ROLLBACK.name().equals(attemptKind);
        Set<String> allowedStates = rollbackAttempt
                ? ROLLBACK_ATTEMPT_CHANGE_STATES : APPLY_ATTEMPT_CHANGE_STATES;
        Set<Integer> orders = new HashSet<>();
        boolean nonSuccessSeen = false;
        for (NopDbMigrationChange change : residue.getAttemptChanges()) {
            if (change.getChangeOrder() == null || change.getChangeOrder() < 0) {
                return new Problem(change.getChangeId(), change.getState(),
                        MigrationLedgerModel.CHANGE_TABLE_NAME,
                        "the change row has no non-negative changeset position");
            }
            if (!orders.add(change.getChangeOrder())) {
                return new Problem(change.getChangeId(), change.getState(),
                        MigrationLedgerModel.CHANGE_TABLE_NAME,
                        "duplicate changeset position " + change.getChangeOrder());
            }
            String expectedRunKind = rollbackAttempt
                    ? LedgerRunKind.ROLLBACK.name() : LedgerRunKind.APPLY.name();
            if (!expectedRunKind.equals(change.getRunKind())) {
                return new Problem(change.getChangeId(), change.getState(),
                        MigrationLedgerModel.CHANGE_TABLE_NAME,
                        "the change run kind does not match the history attempt kind " + attemptKind);
            }
            if (!allowedStates.contains(change.getState())) {
                return new Problem(change.getChangeId(), change.getState(),
                        MigrationLedgerModel.CHANGE_TABLE_NAME,
                        "the change state is not allowed in a " + attemptKind + " attempt");
            }
            if (nonSuccessSeen && LedgerStates.RUNNING.equals(change.getState())) {
                return new Problem(change.getChangeId(), change.getState(),
                        MigrationLedgerModel.CHANGE_TABLE_NAME,
                        "a RUNNING change row appears after a non-success row (success-prefix invariant)");
            }
            if (!MigrationLedgerResidue.isSuccess(change.getState())) {
                nonSuccessSeen = true;
            }
        }
        if (residue.getRunningChanges().size() > 1) {
            return new Problem(null, state, MigrationLedgerModel.CHANGE_TABLE_NAME,
                    "more than one RUNNING change row belongs to attempt " + attempt);
        }
        if (!residue.getForeignAttemptRunningChanges().isEmpty()) {
            NopDbMigrationChange foreign = residue.getForeignAttemptRunningChanges().get(0);
            return new Problem(foreign.getChangeId(), foreign.getState(),
                    MigrationLedgerModel.CHANGE_TABLE_NAME,
                    "a RUNNING change row is mixed into attempt " + foreign.getAttempt()
                            + " while the history row belongs to attempt " + attempt);
        }
        return null;
    }

    private static Set<String> setOf(String... values) {
        return Set.of(values);
    }
}
