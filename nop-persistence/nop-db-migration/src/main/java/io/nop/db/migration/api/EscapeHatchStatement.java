/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;
import io.nop.core.lang.eval.IEvalAction;

/**
 * Escape hatch statement (D2/D9): payload + unsafe flag + source.
 *
 * <p>{@code sql} changes carry the rendered SQL text as payload;
 * {@code customChange} carries the change model as input because XPL is not
 * previewable (WI23 decision C: this not-previewable semantics fails for the
 * {@code script} channel — the plan reports its dry-run strategy and the
 * compiled body's source location; it stays for {@code customChange}). The
 * {@code multiStatement} flag preserves the
 * {@code splitStatements} execution shape of the legacy SQL executor.</p>
 */
public final class EscapeHatchStatement extends MigrationStatement {
    private final String payload;
    private final boolean unsafe;
    private final EscapeHatchSource source;
    private final DbChangeModel input;
    private final boolean multiStatement;
    private final boolean stripComments;
    private final SqlScript sqlScript;
    /**
     * WI23: the version of the migration the script change belongs to. It is injected
     * into the script context as {@code version} (D3); SQL and customChange statements
     * keep {@code null} (their channels predate the field).
     */
    private final String version;

    public EscapeHatchStatement(String payload, boolean unsafe, EscapeHatchSource source,
                                DbChangeModel input, boolean multiStatement) {
        this(payload, unsafe, source, input, multiStatement, null);
    }

    public EscapeHatchStatement(String payload, boolean unsafe, EscapeHatchSource source,
                                DbChangeModel input, boolean multiStatement, String version) {
        this(payload, unsafe, source, input, multiStatement, version, false, null);
    }

    public EscapeHatchStatement(String payload, boolean unsafe, EscapeHatchSource source,
                                DbChangeModel input, boolean multiStatement, String version,
                                boolean stripComments, SqlScript sqlScript) {
        this.payload = payload;
        this.unsafe = unsafe;
        this.source = source;
        this.input = input;
        this.multiStatement = multiStatement;
        this.version = version;
        this.stripComments = stripComments;
        this.sqlScript = sqlScript;
    }

    public static EscapeHatchStatement sql(String sqlText, DbChangeModel change, boolean multiStatement) {
        return new EscapeHatchStatement(sqlText, true, EscapeHatchSource.SQL, change, multiStatement);
    }

    public static EscapeHatchStatement sql(String sqlText, DbChangeModel change, boolean multiStatement,
                                            boolean stripComments, SqlScript sqlScript) {
        return new EscapeHatchStatement(sqlText, true, EscapeHatchSource.SQL, change, multiStatement,
                null, stripComments, sqlScript);
    }

    public static EscapeHatchStatement customChange(DbChangeModel change) {
        return new EscapeHatchStatement(null, true, EscapeHatchSource.CUSTOM_CHANGE, change, false);
    }

    /**
     * WI23 Phase 1 skeleton: the {@code <script>} channel exists as a distinct
     * escape-hatch source.
     */
    public static EscapeHatchStatement script(DbChangeModel change) {
        return script(change, null);
    }

    /**
     * WI23 Phase 2: the executed script channel carries the migration version so the
     * runner can inject it into the script context (D3). WI23 Phase 3 (decision C):
     * the migration XML is the storage of the script source, so the plan does not
     * duplicate the code — the payload carries the source text only when the compiled
     * action retains it ({@code IWithSourceCode}, tag-body form), and the plan
     * statement reports the compiled body's {@code sourceLocation} (pointing back at
     * the migration file). The payload is report-only: execution always reads the
     * {@link DbChangeModel} input, never the payload.
     */
    public static EscapeHatchStatement script(DbChangeModel change, String version) {
        return new EscapeHatchStatement(scriptSourceText(change), true, EscapeHatchSource.SCRIPT,
                change, false, version);
    }

    /**
     * The optional report-only source text of the compiled body (decision C):
     * present only for the {@code IWithSourceCode} compile form, {@code null}
     * for expression bodies (their source lives in the migration XML).
     */
    private static String scriptSourceText(DbChangeModel change) {
        if (!(change instanceof io.nop.db.migration.model.ScriptChange)) {
            return null;
        }
        IEvalAction body = ((io.nop.db.migration.model.ScriptChange) change).getBody();
        if (body instanceof io.nop.xlang.api.source.IWithSourceCode) {
            return ((io.nop.xlang.api.source.IWithSourceCode) body).getSource();
        }
        return null;
    }

    @Override
    public MigrationStatementKind getKind() {
        return MigrationStatementKind.ESCAPE_HATCH;
    }

    public String getPayload() {
        return payload;
    }

    public boolean isUnsafe() {
        return unsafe;
    }

    public EscapeHatchSource getSource() {
        return source;
    }

    public DbChangeModel getInput() {
        return input;
    }

    public boolean isMultiStatement() {
        return multiStatement;
    }

    public boolean isStripComments() {
        return stripComments;
    }

    /**
     * The parsed script attached at render time; direct API callers may leave this null
     * and let validation/execution use the same shared parser as a fallback.
     */
    public SqlScript getSqlScript() {
        return sqlScript;
    }

    /** The version of the migration the script belongs to, or {@code null}. */
    public String getVersion() {
        return version;
    }

    @Override
    public String toString() {
        return "EscapeHatchStatement{source=" + source + ", unsafe=" + unsafe
                + ", multiStatement=" + multiStatement + ", payload=" + payload + "}";
    }
}
