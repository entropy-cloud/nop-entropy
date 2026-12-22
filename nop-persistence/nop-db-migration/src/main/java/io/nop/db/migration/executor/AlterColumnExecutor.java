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
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.render.AlterColumnHandler;

import java.util.List;

/**
 * Legacy shell of the {@code alterColumn} change. The rendering lives in
 * {@link AlterColumnHandler}; this class only keeps the executor seam for tests
 * that call it directly.
 */
public class AlterColumnExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.ALTER_COLUMN;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new AlterColumnHandler(), change, context, dialect);
    }

    protected List<String> buildAlterColumnSqls(AlterColumnChange change, IDialect dialect) {
        return AlterColumnHandler.buildAlterColumnSqls(change, dialect);
    }
}
