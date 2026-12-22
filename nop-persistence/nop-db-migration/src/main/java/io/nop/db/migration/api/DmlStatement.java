/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Rendered DML statement (D2): SQL + ordered parameters + change id +
 * {@code unsafeLegacyWhere}. It is neither DDL, nor compiled EQL, nor an
 * escape hatch.
 */
public final class DmlStatement extends MigrationStatement {
    private final String sql;
    private final List<Object> params;
    private final String changeId;
    private final boolean unsafeLegacyWhere;

    public DmlStatement(String sql, List<Object> params, String changeId, boolean unsafeLegacyWhere) {
        this.sql = sql;
        this.params = params == null || params.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(params));
        this.changeId = changeId;
        this.unsafeLegacyWhere = unsafeLegacyWhere;
    }

    @Override
    public MigrationStatementKind getKind() {
        return MigrationStatementKind.DML;
    }

    public String getSql() {
        return sql;
    }

    public List<Object> getParams() {
        return params;
    }

    public String getChangeId() {
        return changeId;
    }

    public boolean isUnsafeLegacyWhere() {
        return unsafeLegacyWhere;
    }

    @Override
    public String toString() {
        return "DmlStatement{changeId=" + changeId + ", unsafeLegacyWhere=" + unsafeLegacyWhere
                + ", sql=" + sql + ", params=" + params + "}";
    }
}
