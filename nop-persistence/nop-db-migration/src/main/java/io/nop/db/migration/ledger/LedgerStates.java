package io.nop.db.migration.ledger;

/**
 * Ledger state tokens (design 01 §6.2). History rows carry the migration-level
 * state, change rows carry the change-level state; both are stored as text so a
 * new state can be introduced without a column type change.
 */
public interface LedgerStates {
    // migration (history) states
    String PENDING = "PENDING";
    String RUNNING = "RUNNING";
    String SUCCEEDED = "SUCCEEDED";
    String FAILED = "FAILED";
    String DIRTY = "DIRTY";
    String MARKED_RAN = "MARKED_RAN";
    String ROLLING_BACK = "ROLLING_BACK";
    String ROLLED_BACK = "ROLLED_BACK";

    // change states
    String ALREADY_SATISFIED = "ALREADY_SATISFIED";
    String COMPENSATED = "COMPENSATED";
    String COMPENSATION_FAILED = "COMPENSATION_FAILED";
    String SKIPPED = "SKIPPED";

    /**
     * Whether a history row in this state counts as applied for planning
     * purposes. SUCCEEDED and MARKED_RAN are applied; FAILED, DIRTY, RUNNING,
     * ROLLED_BACK and unknown states are not.
     */
    static boolean isApplied(String state) {
        return SUCCEEDED.equals(state) || MARKED_RAN.equals(state);
    }
}
