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
 * an EQL statement is previewable but has no execution surface in this baseline (WI18).</p>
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

    public MigrationPreviewStatement(MigrationStatementKind kind, String sql, List<Object> params,
                                     String version, String changeId, int changeOrder,
                                     DdlKind ddlKind, EscapeHatchSource source,
                                     boolean multiStatement, boolean unsafe,
                                     boolean unsafeLegacyWhere, boolean executable,
                                     String note) {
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
                        false, false,
                        "EQL execution is not available in this baseline (WI18)");
            }
            case ESCAPE_HATCH: {
                EscapeHatchStatement escape = (EscapeHatchStatement) statement;
                String changeId = escape.getInput() == null ? null : escape.getInput().getId();
                String note = escape.getSource() == EscapeHatchSource.CUSTOM_CHANGE
                        ? "customChange runs XPL: no SQL preview" : null;
                return new MigrationPreviewStatement(MigrationStatementKind.ESCAPE_HATCH,
                        escape.getPayload(), null, version, changeId, changeOrder, null,
                        escape.getSource(), escape.isMultiStatement(), escape.isUnsafe(),
                        false, true, note);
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

    /** An explicit marker (EQL not executable, customChange not previewable), or {@code null}. */
    public String getNote() {
        return note;
    }

    /** Whether the statement has SQL text to show. */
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
            case ESCAPE_HATCH: {
                map.put("source", source == null ? null : source.name());
                map.put("sql", sql);
                map.put("multiStatement", multiStatement);
                map.put("unsafe", unsafe);
                break;
            }
            default:
                throw new IllegalStateException("unknown statement kind: " + kind);
        }
        return map;
    }

    @Override
    public String toString() {
        return kind + "{" + (changeId == null ? "" : "changeId=" + changeId + ", ")
                + "sql=" + sql + ", params=" + params + (note == null ? "" : ", note=" + note) + "}";
    }
}
