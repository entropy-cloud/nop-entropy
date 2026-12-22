/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical-entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.render.SqlChangeHandler;

/**
 * Legacy shell of the {@code sql} change. The rendering lives in
 * {@link SqlChangeHandler}; this class only keeps the executor seam for tests
 * that call it directly.
 */
public class SqlExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.SQL;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new SqlChangeHandler(), change, context, dialect);
    }

    protected String getSqlForDialect(SqlChange change, IDialect dialect) {
        return SqlChangeHandler.getSqlForDialect(change, dialect);
    }
}
