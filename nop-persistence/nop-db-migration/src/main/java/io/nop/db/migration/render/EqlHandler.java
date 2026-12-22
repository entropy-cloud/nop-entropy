/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.core.EqlSupport;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.EqlChange;

/**
 * Native {@code eql} handler.
 *
 * <p>It only validates EQL syntax, statement count and kind (one DML
 * statement). Compilation and execution belong to WI18, so a valid EQL change
 * is a typed "content not available" failure, never {@code UNKNOWN_CHANGE_TYPE}
 * and never a silent skip.</p>
 */
public class EqlHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.EQL;
    }

    @Override
    public Class<EqlChange> getChangeModelClass() {
        return EqlChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        EqlSupport.requireSingleDml(((EqlChange) change).getBody(), change.getId());
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        throw RenderSupport.eqlUnavailable(context, change, "eql");
    }
}
