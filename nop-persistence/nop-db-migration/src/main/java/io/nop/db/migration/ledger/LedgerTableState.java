package io.nop.db.migration.ledger;

/**
 * Classification of one ledger table against the ORM model (design decision
 * D5 of the WI2 plan).
 *
 * <ul>
 *   <li>{@link #ABSENT}: the table does not exist and is created by bootstrap.</li>
 *   <li>{@link #HEALABLE}: the table exists and only declared columns/indexes
 *       are missing; bootstrap adds them.</li>
 *   <li>{@link #COMPATIBLE}: every declared column/index exists with a
 *       compatible type.</li>
 *   <li>{@link #MISMATCH}: extra columns, column type differences or a v1
 *       shape; nothing is altered, the caller must run {@code upgrade-ledger}.</li>
 * </ul>
 */
public enum LedgerTableState {
    ABSENT,
    HEALABLE,
    COMPATIBLE,
    MISMATCH
}
