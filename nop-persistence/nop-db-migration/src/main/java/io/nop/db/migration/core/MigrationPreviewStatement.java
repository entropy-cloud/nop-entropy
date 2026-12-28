/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.api.SqlScript;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One ordered preview statement (plan D3): the statement IR plus the attributes the text
 * preview and the JSON document need, without a second rendering.
 *
 * <p>The SQL text and the ordered parameters are copied verbatim from the
 * {@link MigrationStatement}; nothing is rewritten, no parameter is inlined and no
 * terminator is added. {@code executable} is a statement property, not a plan decision:
 * an EQL statement is executable through the ORM runtime; without an ORM template the
 * whole change is rejected at plan time, so no preview statement is produced.</p>
 */
public final class MigrationPreviewStatement {

    private final MigrationStatementKind kind;
    private final String sql;
    private final List<Object> params;
    private final String version;
    private final String changeId;
    private final int changeOrder;
    private final DdlKind ddlKind;
    private final EscapeHatchSource source;
    private final boolean multiStatement;
    private final boolean unsafe;
    private final boolean unsafeLegacyWhere;
    private final boolean executable;
    private final String note;
    /** WI23 decision C: the compiled script body's source location, or {@code null}. */
    private final String sourceLocation;
    private final String resourcePath;
    private final Integer line;

    public MigrationPreviewStatement(MigrationStatementKind kind, String sql, List<Object> params,
                                     String version, String changeId, int changeOrder,
                                     DdlKind ddlKind, EscapeHatchSource source,
                                     boolean multiStatement, boolean unsafe,
                                     boolean unsafeLegacyWhere, boolean executable,
                                     String note) {
        this(kind, sql, params, version, changeId, changeOrder, ddlKind, source, multiStatement,
                unsafe, unsafeLegacyWhere, executable, note, null);
    }

    public MigrationPreviewStatement(MigrationStatementKind kind, String sql, List<Object> params,
                                     String version, String changeId, int changeOrder,
                                     DdlKind ddlKind, EscapeHatchSource source,
                                     boolean multiStatement, boolean unsafe,
                                     boolean unsafeLegacyWhere, boolean executable,
                                     String note, String sourceLocation) {
        this(kind, sql, params, version, changeId, changeOrder, ddlKind, source, multiStatement,
                unsafe, unsafeLegacyWhere, executable, note, sourceLocation, null, null);
    }

    public MigrationPreviewStatement(MigrationStatementKind kind, String sql, List<Object> params,
                                     String version, String changeId, int changeOrder,
                                     DdlKind ddlKind, EscapeHatchSource source,
                                     boolean multiStatement, boolean unsafe,
                                     boolean unsafeLegacyWhere, boolean executable,
                                     String note, String sourceLocation,
                                     String resourcePath, Integer line) {
        this.kind = kind;
        this.sql = sql;
        this.params = params == null || params.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(params));
        this.version = version;
        this.changeId = changeId;
        this.changeOrder = changeOrder;
        this.ddlKind = ddlKind;
        this.source = source;
        this.multiStatement = multiStatement;
        this.unsafe = unsafe;
        this.unsafeLegacyWhere = unsafeLegacyWhere;
        this.executable = executable;
        this.note = note;
        this.sourceLocation = sourceLocation;
        this.resourcePath = resourcePath;
        this.line = line;
    }

    /** The preview attribute view of one rendered statement of the top-level change. */
    public static MigrationPreviewStatement of(MigrationStatement statement, String version,
                                               int changeOrder) {
        if (statement == null) {
            throw new IllegalArgumentException("a preview statement needs a statement");
        }
        switch (statement.getKind()) {
            case DDL: {
                DdlStatement ddl = (DdlStatement) statement;
                return new MigrationPreviewStatement(MigrationStatementKind.DDL, ddl.getSql(),
                        ddl.getParams(), version, ddl.getChangeId(), changeOrder, ddl.getDdlKind(),
                        null, false, false, false, true, null);
            }
            case DML: {
                DmlStatement dml = (DmlStatement) statement;
                return new MigrationPreviewStatement(MigrationStatementKind.DML, dml.getSql(),
                        dml.getParams(), version, dml.getChangeId(), changeOrder, null, null,
                        false, false, dml.isUnsafeLegacyWhere(), true, null);
            }
            case EQL: {
                EqlStatement eql = (EqlStatement) statement;
                return new MigrationPreviewStatement(MigrationStatementKind.EQL, eql.getSql(),
                        eql.getParams(), version, null, changeOrder, null, null, false, false,
                        false, true, null);
            }
            case LOAD_DATA: {
                io.nop.db.migration.api.LoadDataStatement load =
                        (io.nop.db.migration.api.LoadDataStatement) statement;
                io.nop.db.migration.model.LoadDataChange model = load.getChange();
                String sql;
                String note;
                if (load.isDryRunSkip()) {
                    sql = "-- loadData " + model.getTableName() + " (dryRun=skip): skipped in dry-run";
                    note = "loadData is skipped in dry-run (dryRun=skip); a real run validates and loads the CSV";
                } else {
                    sql = "-- loadData " + model.getTableName() + " <- " + load.getResourcePath()
                            + " rows=" + load.getFingerprint().getRowCount()
                            + " batchSize=" + model.getBatchSize()
                            + (load.isCompensation() ? " compensation deleteKey=" + model.getDeleteKey() : "");
                    note = load.isCompensation()
                            ? "streams the CSV and issues batch DELETE statements by deleteKey"
                            : "streams the CSV and issues batch INSERT statements through escapeValue";
                    if (!load.getUnmappedHeaders().isEmpty()) {
                        note += "; unmappedHeaders (not imported)=" + load.getUnmappedHeaders();
                    }
                }
                return new MigrationPreviewStatement(MigrationStatementKind.LOAD_DATA, sql, null,
                        version, load.getChangeId(), changeOrder, null, null, false, false, false,
                        !load.isDryRunSkip(), note);
            }
            case ESCAPE_HATCH: {
                EscapeHatchStatement escape = (EscapeHatchStatement) statement;
                String changeId = escape.getInput() == null ? null : escape.getInput().getId();
                String note;
                if (escape.getSource() == EscapeHatchSource.CUSTOM_CHANGE) {
                    note = "customChange runs XPL: no SQL preview";
                } else if (escape.getSource() == EscapeHatchSource.SCRIPT) {
                    // WI23 D3: the plan reports the dry-run strategy of the script
                    note = dryRunStrategyNote(escape);
                } else {
                    note = null;
                }
                String sql = escape.getPayload();
                if (escape.getSource() == EscapeHatchSource.SQL && escape.isStripComments()) {
                    SqlScript script = escape.getSqlScript();
                    if (script == null) {
                        script = MigrationSqlScripts.parse(escape.getPayload(),
                                escape.isMultiStatement(), true, changeId, MigrationSqlScripts.INLINE);
                    }
                    sql = script.getEffectiveSql();
                }
                return new MigrationPreviewStatement(MigrationStatementKind.ESCAPE_HATCH,
                        sql, null, version, changeId, changeOrder, null,
                        escape.getSource(), escape.isMultiStatement(), escape.isUnsafe(),
                        false, true, note, scriptSourceLocation(escape));
            }
            case SQL_FILE: {
                SqlFileStatement file = (SqlFileStatement) statement;
                return new MigrationPreviewStatement(MigrationStatementKind.SQL_FILE, file.getSql(),
                        null, version, file.getChangeId(), changeOrder, null, null, false, true,
                        false, true, null, file.getSourceLocation(), file.getResourcePath(),
                        file.getLine());
            }
            default:
                throw new IllegalStateException("unknown statement kind: " + statement.getKind());
        }
    }

    public MigrationStatementKind getKind() {
        return kind;
    }

    /** The SQL text verbatim, or {@code null} when the statement has no SQL preview. */
    public String getSql() {
        return sql;
    }

    public List<Object> getParams() {
        return params;
    }

    public String getVersion() {
        return version;
    }

    public String getChangeId() {
        return changeId;
    }

    public int getChangeOrder() {
        return changeOrder;
    }

    /** The DDL category for a DDL statement, {@code null} otherwise. */
    public DdlKind getDdlKind() {
        return ddlKind;
    }

    /** The escape hatch source for an escape hatch statement, {@code null} otherwise. */
    public EscapeHatchSource getSource() {
        return source;
    }

    public boolean isMultiStatement() {
        return multiStatement;
    }

    public boolean isUnsafe() {
        return unsafe;
    }

    public boolean isUnsafeLegacyWhere() {
        return unsafeLegacyWhere;
    }

    /** Whether the execution surface can execute this statement in this baseline. */
    public boolean isExecutable() {
        return executable;
    }

    /** An explicit marker (customChange stays not previewable), or a script dry-run strategy note, or {@code null}. */
    public String getNote() {
        return note;
    }

    /**
     * WI23 decision C: the source location of the compiled script body (it points
     * back at the migration XML, the storage of the script source), or
     * {@code null} for non-script statements.
     */
    public String getSourceLocation() {
        return sourceLocation;
    }

    public String getResourcePath() {
        return resourcePath;
    }

    public Integer getLine() {
        return line;
    }

    /**
     * Whether the statement has text to show. WI23 D5: the script channel reports
     * its body text here (not-previewable fails for script); {@code customChange}
     * keeps the not-previewable semantics.
     */
    public boolean isPreviewable() {
        return sql != null && !sql.isEmpty();
    }

    /**
     * The fixed JSON shape of D6: one key set per statement kind. {@code params} carries the
     * ordered binding values of the statement model (plan D9) - never a before-image and
     * never a data row read back from the database.
     */
    public java.util.Map<String, Object> toJsonMap() {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("kind", kind.name());
        switch (kind) {
            case DDL: {
                map.put("ddlKind", ddlKind == null ? null : ddlKind.name());
                map.put("sql", sql);
                map.put("params", new ArrayList<>(params));
                break;
            }
            case DML: {
                map.put("sql", sql);
                map.put("params", new ArrayList<>(params));
                map.put("unsafeLegacyWhere", unsafeLegacyWhere);
                break;
            }
            case EQL: {
                map.put("sql", sql);
                map.put("params", new ArrayList<>(params));
                map.put("executable", executable);
                break;
            }
            case LOAD_DATA: {
                map.put("sql", sql);
                map.put("executable", executable);
                map.put("note", note);
                break;
            }
            case ESCAPE_HATCH: {
                map.put("source", source == null ? null : source.name());
                map.put("sql", sql);
                map.put("multiStatement", multiStatement);
                map.put("unsafe", unsafe);
                map.put("sourceLocation", sourceLocation);
                break;
            }
            case SQL_FILE: {
                map.put("sql", sql);
                map.put("unsafe", unsafe);
                map.put("resourcePath", resourcePath);
                map.put("line", line);
                map.put("sourceLocation", sourceLocation);
                break;
            }
            default:
                throw new IllegalStateException("unknown statement kind: " + kind);
        }
        return map;
    }

    /**
     * WI23 D3: the plan note of a script statement names its dry-run strategy, so the
     * skip is reported (not silent) and the execute carve-out is visible in the plan.
     */
    private static String dryRunStrategyNote(EscapeHatchStatement escape) {
        if (escape.getInput() instanceof io.nop.db.migration.model.ScriptChange) {
            io.nop.db.migration.ScriptDryRun strategy = io.nop.db.migration.ScriptDryRun
                    .effective(((io.nop.db.migration.model.ScriptChange) escape.getInput()).getDryRun());
            return strategy == io.nop.db.migration.ScriptDryRun.EXECUTE
                    ? "script runs XPL and executes in dry-run with isDryRun=true: no SQL preview"
                    : "script runs XPL and skips in dry-run (dryRun=skip): no SQL preview";
        }
        return "script runs XPL: no SQL preview";
    }

    /**
     * WI23 decision C: the source location of the compiled script body. The xpl
     * compile receives the XML node location, so this points back at the
     * migration file — the storage of the script source.
     */
    private static String scriptSourceLocation(EscapeHatchStatement escape) {
        if (escape.getInput() instanceof io.nop.db.migration.model.ScriptChange) {
            io.nop.core.lang.eval.IEvalAction body =
                    ((io.nop.db.migration.model.ScriptChange) escape.getInput()).getBody();
            if (body instanceof io.nop.api.core.util.ISourceLocationGetter) {
                io.nop.api.core.util.SourceLocation loc =
                        ((io.nop.api.core.util.ISourceLocationGetter) body).getLocation();
                return loc == null ? null : loc.toString();
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return kind + "{" + (changeId == null ? "" : "changeId=" + changeId + ", ")
                + "sql=" + sql + ", params=" + params + (note == null ? "" : ", note=" + note) + "}";
    }
}
