/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.render.RenameColumnHandler;


/**
 * Legacy shell of the {@code renameColumn} change. The rendering lives in
 * {@link RenameColumnHandler}; this class only keeps the executor seam for
 * tests that call it directly.
 */
public class RenameColumnExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.RENAME_COLUMN;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new RenameColumnHandler(), change, context, dialect);
    }

    protected String buildRenameColumnSql(RenameColumnChange change, IDialect dialect) {
        return RenameColumnHandler.buildRenameColumnSql(change, dialect);
    }
}
