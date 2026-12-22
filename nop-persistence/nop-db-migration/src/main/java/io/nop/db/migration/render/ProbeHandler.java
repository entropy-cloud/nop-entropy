/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.HandlerKind;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.model.DbChangeModel;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATEMENT_KIND;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATEMENT;

/**
 * Test-only execution seam (D7): a probe registered through the legacy
 * {@code registerExecutor} API runs at execution time and produces no
 * statements. It exists so existing tests can observe the live context; it is
 * never part of the default registry.
 */
public class ProbeHandler implements IMigrationChangeHandler, IExecutionOnlyProbe {
    private final String changeType;
    private final IChangeExecutor executor;

    public ProbeHandler(String changeType, IChangeExecutor executor) {
        this.changeType = changeType;
        this.executor = executor;
    }

    @Override
    public String getChangeType() {
        return changeType;
    }

    @Override
    public Class<? extends AbstractComponentModel> getChangeModelClass() {
        return DbChangeModel.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(changeType);
    }

    @Override
    public HandlerKind getKind() {
        return HandlerKind.PROBE;
    }

    @Override
    public boolean isExecutionOnlyProbe() {
        return true;
    }

    @Override
    public void executeProbe(DbChangeModel change, MigrationContext context) {
        executor.execute(change, context, context.getDialect());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        // a probe has no statement model: validating it is a typed failure,
        // never an empty pass
        throw executionOnly(change);
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        throw executionOnly(change);
    }

    private NopException executionOnly(DbChangeModel change) {
        return new NopException(ERR_DB_MIGRATION_INVALID_STATEMENT)
                .param(ARG_CHANGE_ID, change.getId())
                .param(ARG_CHANGE_TYPE, changeType)
                .param(ARG_STATEMENT_KIND, "PROBE")
                .param(ARG_DETAIL, "a probe handler is execution-only and has no statements");
    }
}
