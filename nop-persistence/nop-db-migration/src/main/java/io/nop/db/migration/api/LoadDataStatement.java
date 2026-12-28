package io.nop.db.migration.api;

import io.nop.db.migration.model.LoadDataChange;

import java.util.List;

/**
 * The rendered {@code <loadData>} statement (v3 WI1). It is pure data; the executor
 * streams the referenced CSV file again when the statement is executed.
 *
 * <p>Values are never held in the statement: the executor renders the INSERT literals
 * from the CSV rows through the same escaping path that produced the preview. The
 * statement carries the resolved VFS path and the source fingerprint captured when the
 * change was rendered.</p>
 */
public final class LoadDataStatement extends MigrationStatement {
    private final String changeId;
    private final String version;
    private final LoadDataChange change;
    private final String resourcePath;
    private final MigrationFileFingerprint fingerprint;
    private final boolean dryRunSkip;
    private final boolean compensation;
    private final List<String> unmappedHeaders;

    public LoadDataStatement(String changeId, String version, LoadDataChange change,
                             String resourcePath, MigrationFileFingerprint fingerprint,
                             boolean dryRunSkip, boolean compensation, List<String> unmappedHeaders) {
        this.changeId = changeId;
        this.version = version;
        this.change = change;
        this.resourcePath = resourcePath;
        this.fingerprint = fingerprint;
        this.dryRunSkip = dryRunSkip;
        this.compensation = compensation;
        this.unmappedHeaders = unmappedHeaders == null ? List.of() : List.copyOf(unmappedHeaders);
    }

    @Override
    public MigrationStatementKind getKind() {
        return MigrationStatementKind.LOAD_DATA;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getVersion() {
        return version;
    }

    public LoadDataChange getChange() {
        return change;
    }

    public String getResourcePath() {
        return resourcePath;
    }

    public MigrationFileFingerprint getFingerprint() {
        return fingerprint;
    }

    public boolean isDryRunSkip() {
        return dryRunSkip;
    }

    public boolean isCompensation() {
        return compensation;
    }

    /** Source header labels that are not bound to any declared column (never imported). */
    public List<String> getUnmappedHeaders() {
        return unmappedHeaders;
    }

    @Override
    public String toString() {
        return "LoadDataStatement{changeId=" + changeId + ", version=" + version
                + ", tableName=" + (change == null ? null : change.getTableName())
                + ", file=" + (change == null ? null : change.getFile())
                + ", resourcePath=" + resourcePath + ", fingerprint=" + fingerprint
                + ", dryRunSkip=" + dryRunSkip + ", compensation=" + compensation
                + ", unmappedHeaders=" + unmappedHeaders + '}';
    }
}
