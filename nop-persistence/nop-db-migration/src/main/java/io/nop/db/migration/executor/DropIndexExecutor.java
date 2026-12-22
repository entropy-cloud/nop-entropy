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
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.render.DropIndexHandler;

/**
 * Legacy shell of the {@code dropIndex} change. The rendering lives in
 * {@link DropIndexHandler}; this class only keeps the executor seam for tests
 * that call it directly.
 */
public class DropIndexExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.DROP_INDEX;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new DropIndexHandler(), change, context, dialect);
    }

    protected String buildDropIndexSql(DropIndexChange change, IDialect dialect) {
        return DropIndexHandler.buildDropIndexSql(change, dialect);
    }
}
