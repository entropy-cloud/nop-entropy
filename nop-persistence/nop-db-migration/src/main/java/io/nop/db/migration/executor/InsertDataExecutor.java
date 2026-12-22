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
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.render.InsertDataHandler;

import java.time.LocalDate;

/**
 * Legacy shell of the {@code insertData} change. The rendering lives in
 * {@link InsertDataHandler}; this class only keeps the executor seam for tests
 * that call it directly.
 */
public class InsertDataExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = ChangeTypes.INSERT_DATA;

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        LegacyExecutorAdapter.renderAndExecute(new InsertDataHandler(), change, context, dialect);
    }

    protected String buildInsertSql(InsertDataChange change, IDialect dialect) {
        return InsertDataHandler.buildInsertSql(change, dialect);
    }

    static String escapeValue(String value, Number valueNumeric, Boolean valueBoolean,
                              LocalDate valueDate, IDialect dialect) {
        return InsertDataHandler.escapeValue(value, valueNumeric, valueBoolean, valueDate, dialect);
    }
}
