package io.nop.db.migration.ledger;

/**
 * Kind of a ledger attempt (design 01 §6.1). An APPLY attempt executes the
 * migration forward; a ROLLBACK attempt executes the inverse operations and
 * compensates the forward change rows.
 */
public enum LedgerRunKind {
    APPLY,
    ROLLBACK
}
