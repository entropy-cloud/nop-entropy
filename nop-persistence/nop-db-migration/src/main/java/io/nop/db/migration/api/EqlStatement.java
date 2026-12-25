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
 * Compiled EQL statement (D1): the dialect SQL text plus the ordered binding
 * parameters, and the source EQL body that the execution seam replays through
 * {@link io.nop.orm.IOrmTemplate} (the ORM compiles the same body again through
 * the platform EQL compiler and executes the result through the bound SQL API).
 */
public final class EqlStatement extends MigrationStatement {
    private final String sql;
    private final List<Object> params;
    private final String sourceEql;

    public EqlStatement(String sql, List<Object> params) {
        this(sql, params, null);
    }

    public EqlStatement(String sql, List<Object> params, String sourceEql) {
        this.sql = sql;
        this.params = params == null || params.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(params));
        this.sourceEql = sourceEql;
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

    /**
     * The source EQL body, present only for statements produced by the WI18
     * producer; the executor routes it through the ORM template (never through
     * raw SQL text concatenation).
     */
    public String getSourceEql() {
        return sourceEql;
    }

    @Override
    public String toString() {
        return "EqlStatement{sql=" + sql + ", params=" + params + "}";
    }
}
