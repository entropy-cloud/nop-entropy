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
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.render.AddColumnHandler;

import java.util.List;

/**
 * Legacy shell of the {@code addColumn} change. The rendering lives in
 * {@link AddColumnHandler}; this class only keeps the executor seam for tests
 * that call it directly.
 */
public class AddColumnExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.ADD_COLUMN;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new AddColumnHandler(), change, context, dialect);
    }

    protected List<String> buildAddColumnSqls(AddColumnChange change, ColumnDefinition column, IDialect dialect) {
        return AddColumnHandler.buildAddColumnSqls(change, column, dialect);
    }

    protected String buildAddColumnSql(AddColumnChange change, ColumnDefinition column, IDialect dialect) {
        return AddColumnHandler.buildAddColumnSql(change, column, dialect);
    }

    static String buildColumnType(ColumnDefinition column, IDialect dialect) {
        return AddColumnHandler.buildColumnType(column, dialect);
    }
}
