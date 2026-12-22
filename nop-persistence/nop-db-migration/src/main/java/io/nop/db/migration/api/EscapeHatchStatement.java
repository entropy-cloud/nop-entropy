/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;

/**
 * Escape hatch statement (D2/D9): payload + unsafe flag + source.
 *
 * <p>{@code sql} changes carry the rendered SQL text as payload;
 * {@code customChange} carries the change model as input because XPL is not
 * previewable. The {@code multiStatement} flag preserves the
 * {@code splitStatements} execution shape of the legacy SQL executor.</p>
 */
public final class EscapeHatchStatement extends MigrationStatement {
    private final String payload;
    private final boolean unsafe;
    private final EscapeHatchSource source;
    private final DbChangeModel input;
    private final boolean multiStatement;

    public EscapeHatchStatement(String payload, boolean unsafe, EscapeHatchSource source,
                                DbChangeModel input, boolean multiStatement) {
        this.payload = payload;
        this.unsafe = unsafe;
        this.source = source;
        this.input = input;
        this.multiStatement = multiStatement;
    }

    public static EscapeHatchStatement sql(String sqlText, DbChangeModel change, boolean multiStatement) {
        return new EscapeHatchStatement(sqlText, true, EscapeHatchSource.SQL, change, multiStatement);
    }

    public static EscapeHatchStatement customChange(DbChangeModel change) {
        return new EscapeHatchStatement(null, true, EscapeHatchSource.CUSTOM_CHANGE, change, false);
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

    @Override
    public String toString() {
        return "EscapeHatchStatement{source=" + source + ", unsafe=" + unsafe
                + ", multiStatement=" + multiStatement + ", payload=" + payload + "}";
    }
}
