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
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.DbChangeModel;

/**
 * Thin adapter of the legacy executor shells: validate and render through the
 * native handler, then execute the ordered statement list through
 * {@link MigrationStatementExecutor}.
 *
 * <p>It is a test/compatibility seam only. The production dispatch goes
 * through {@code MigrationRenderer}; no handler delegates rendering back to an
 * executor.</p>
 */
final class LegacyExecutorAdapter {
    private LegacyExecutorAdapter() {
    }

    static void renderAndExecute(IMigrationChangeHandler handler, AbstractComponentModel change,
                                 MigrationContext context, IDialect dialect) {
        DbChangeModel model = (DbChangeModel) change;
        MigrationRenderContext renderContext = new MigrationRenderContext(context, dialect, null,
                model.getId(), 0, "", null);
        handler.validate(model, renderContext);
        RenderOutcome outcome = handler.render(model, renderContext);
        new MigrationStatementExecutor().executeAll(outcome.getStatements(), context);
    }
}
