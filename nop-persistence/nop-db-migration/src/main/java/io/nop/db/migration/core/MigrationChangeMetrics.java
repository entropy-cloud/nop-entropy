package io.nop.db.migration.core;

/**
 * Terminal numeric metrics of one executed change (v3 F1/F13). Every slot is optional:
 * {@code null} means the change kind does not report that fact (never fabricate 0).
 * The values only feed {@code MigrationEvent}; they are never persisted in the ledger.
 */
public final class MigrationChangeMetrics {
    private Long sourceBytes;
    private Long dataRows;
    private Long processedRows;
    private Long insertedRows;
    /**
     * Rows executed inside a caller-owned outer transaction, not yet committed. They only
     * become part of a post-commit deferred success event; failure turns never publish them.
     * Starts at zero for loadData and stays zero on independently committed chunk paths.
     */
    private Long uncommittedInsertedRows;

    public Long getSourceBytes() {
        return sourceBytes;
    }

    public void setSourceBytes(Long sourceBytes) {
        this.sourceBytes = sourceBytes;
    }

    public Long getDataRows() {
        return dataRows;
    }

    public void setDataRows(Long dataRows) {
        this.dataRows = dataRows;
    }

    public Long getProcessedRows() {
        return processedRows;
    }

    public void setProcessedRows(Long processedRows) {
        this.processedRows = processedRows;
    }

    public Long getInsertedRows() {
        return insertedRows;
    }

    public void setInsertedRows(Long insertedRows) {
        this.insertedRows = insertedRows;
    }

    public Long getUncommittedInsertedRows() {
        return uncommittedInsertedRows;
    }

    public void setUncommittedInsertedRows(Long uncommittedInsertedRows) {
        this.uncommittedInsertedRows = uncommittedInsertedRows;
    }
}
