/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.eval.IEvalScope;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.sdk.MigrationSdk;
import io.nop.xlang.api.XLang;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED;

/**
 * The single XPL invocation of a {@code customChange}: shared by the legacy
 * executor and the statement execution seam, so there is no second copy.
 */
public final class CustomChangeRunner {
    private CustomChangeRunner() {
    }

    public static void run(CustomChange customChange, MigrationContext context, IDialect dialect) {
        IEvalAction implementation = customChange.getImplementation();
        if (implementation == null) {
            throw new NopException(ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED)
                    .param(ARG_CHANGE_ID, customChange.getId());
        }

        IEvalScope scope = XLang.newEvalScope();
        scope.setLocalValue("sdk", new MigrationSdk(context));
        scope.setLocalValue("context", context);
        scope.setLocalValue("dialect", dialect);
        scope.setLocalValue("change", customChange);

        implementation.invoke(scope);
    }
}
