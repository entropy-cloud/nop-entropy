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
 * Compiled EQL statement (D2): dialect SQL + bound parameters. Its producer is
 * WI18; no handler of this work item creates it.
 */
public final class EqlStatement extends MigrationStatement {
    private final String sql;
    private final List<Object> params;

    public EqlStatement(String sql, List<Object> params) {
        this.sql = sql;
        this.params = params == null || params.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(params));
    }

    @Override
    public MigrationStatementKind getKind() {
        return MigrationStatementKind.EQL;
    }

    public String getSql() {
        return sql;
    }

    public List<Object> getParams() {
        return params;
    }

    @Override
    public String toString() {
        return "EqlStatement{sql=" + sql + ", params=" + params + "}";
    }
}
