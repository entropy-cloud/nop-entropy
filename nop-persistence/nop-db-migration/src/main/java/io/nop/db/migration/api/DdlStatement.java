/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.db.migration.model.DbChangeModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * DDL statement (D2): identity ({@code changeId}, {@code version}, changeset
 * order, DDL kind) + neutral input + rendered SQL and ordered parameters.
 */
public final class DdlStatement extends MigrationStatement {
    private final String changeId;
    private final String version;
    private final int changeOrder;
    private final DdlKind ddlKind;
    private final DbChangeModel input;
    private final String sql;
    private final List<Object> params;

    public DdlStatement(String changeId, String version, int changeOrder, DdlKind ddlKind,
                        DbChangeModel input, String sql, List<Object> params) {
        this.changeId = changeId;
        this.version = version;
        this.changeOrder = changeOrder;
        this.ddlKind = ddlKind;
        this.input = input;
        this.sql = sql;
        this.params = params == null || params.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(params));
    }

    @Override
    public MigrationStatementKind getKind() {
        return MigrationStatementKind.DDL;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getVersion() {
        return version;
    }

    public int getChangeOrder() {
        return changeOrder;
    }

    public DdlKind getDdlKind() {
        return ddlKind;
    }

    public DbChangeModel getInput() {
        return input;
    }

    public String getSql() {
        return sql;
    }

    public List<Object> getParams() {
        return params;
    }

    @Override
    public String toString() {
        return "DdlStatement{" + ddlKind + ", changeId=" + changeId + ", version=" + version
                + ", changeOrder=" + changeOrder + ", sql=" + sql + ", params=" + params + "}";
    }
}
