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
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.render.AddColumnHandler;
import io.nop.db.migration.render.CreateTableHandler;

import java.util.List;

/**
 * Legacy shell of the {@code createTable} change. The rendering lives in
 * {@link CreateTableHandler}; this class only keeps the executor seam for
 * tests that call it directly.
 */
public class CreateTableExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.CREATE_TABLE;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new CreateTableHandler(), change, context, dialect);
    }

    protected List<String> buildCreateTableStatements(CreateTableChange change, IDialect dialect) {
        return CreateTableHandler.buildCreateTableStatements(change, dialect);
    }

    protected String buildCreateTableSql(CreateTableChange change, IDialect dialect) {
        return CreateTableHandler.buildCreateTableSql(change, dialect);
    }

    protected String buildColumnType(ColumnDefinition column, IDialect dialect) {
        return AddColumnHandler.buildColumnType(column, dialect);
    }
}
