/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT;

/**
 * Native {@code customChange} handler: XPL is carried by an
 * {@link EscapeHatchStatement} (source {@code customChange}) and is explicitly
 * not previewable.
 */
public class CustomChangeHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.CUSTOM_CHANGE;
    }

    @Override
    public Class<CustomChange> getChangeModelClass() {
        return CustomChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        // WI23 D1: STRICT rejects the legacy escape-hatch form per handler
        // (DeleteDataHandler precedent); xdef:deprecated carries only the LEGACY
        // warning semantics, never the rejection.
        if (RenderSupport.parseMode(context) == MigrationParseMode.STRICT) {
            throw new NopException(ERR_DB_MIGRATION_CUSTOM_CHANGE_FORBIDDEN_IN_STRICT)
                    .param(ARG_CHANGE_ID, change.getId());
        }
        if (((CustomChange) change).getImplementation() == null) {
            throw new NopException(ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED)
                    .param(ARG_CHANGE_ID, change.getId());
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        // XPL is not previewable: the statement carries the model, not SQL.
        return RenderOutcome.of(List.of(EscapeHatchStatement.customChange(change)));
    }
}
