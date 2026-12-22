package io.nop.db.migration.ledger;

/**
 * Result of one {@code upgrade-ledger} engine operation. Counts are the values
 * recorded in the upgrade marker: {@code sourceRowCount} is the number of v1
 * rows read and {@code mappedRowCount} the number of source rows that exist in
 * the v2 ledger (the {@code VERIFIED} definition of D6, not the number inserted
 * by this invocation).
 */
public class LedgerUpgradeResult {
    private String stage;
    private String sourceShape;
    private String sourceTableName;
    private boolean alreadyV2;
    private boolean dryRun;
    private boolean cleanedUp;
    private int sourceRowCount;
    private int mappedRowCount;
    private int insertedRowCount;

    public String getStage() {
        return stage;
    }

    void setStage(String stage) {
        this.stage = stage;
    }

    public String getSourceShape() {
        return sourceShape;
    }

    void setSourceShape(String sourceShape) {
        this.sourceShape = sourceShape;
    }

    public String getSourceTableName() {
        return sourceTableName;
    }

    void setSourceTableName(String sourceTableName) {
        this.sourceTableName = sourceTableName;
    }

    /**
     * True when the ledger was already v2 and no upgrade was needed.
     */
    public boolean isAlreadyV2() {
        return alreadyV2;
    }

    void setAlreadyV2(boolean alreadyV2) {
        this.alreadyV2 = alreadyV2;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }

    /**
     * True when the {@code *_v1} backup table and the marker row were removed
     * by an explicit cleanup.
     */
    public boolean isCleanedUp() {
        return cleanedUp;
    }

    void setCleanedUp(boolean cleanedUp) {
        this.cleanedUp = cleanedUp;
    }

    public int getSourceRowCount() {
        return sourceRowCount;
    }

    void setSourceRowCount(int sourceRowCount) {
        this.sourceRowCount = sourceRowCount;
    }

    public int getMappedRowCount() {
        return mappedRowCount;
    }

    void setMappedRowCount(int mappedRowCount) {
        this.mappedRowCount = mappedRowCount;
    }

    /**
     * Rows inserted by the import passes of this invocation. A re-entrant run
     * that only verifies already imported rows reports 0.
     */
    public int getInsertedRowCount() {
        return insertedRowCount;
    }

    void addInsertedRowCount(int inserted) {
        this.insertedRowCount += inserted;
    }
}
