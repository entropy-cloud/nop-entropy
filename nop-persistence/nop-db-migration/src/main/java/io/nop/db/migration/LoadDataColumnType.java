package io.nop.db.migration;

/**
 * CSV column value type of a {@code <loadData>} column mapping (v3 WI1).
 * Values are converted by the load data handler and rendered through
 * {@code InsertDataHandler.escapeValue}.
 */
public enum LoadDataColumnType {
    STRING,
    NUMERIC,
    BOOLEAN,
    DATE,
    TIMESTAMP
}
