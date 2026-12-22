/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.EqlChange;

import java.util.List;

/**
 * Syntax-level validation of EQL-bearing fields: statement count and statement kind.
 *
 * <p>This is not the EQL data plane: entity/column resolution against the ORM model,
 * predicate compilation and dialect SQL generation belong to the EQL execution work.
 * It only guarantees that a model never carries EQL that is not exactly one statement of
 * the allowed kind (DML for {@code eql}, a SELECT for view bodies).</p>
 */
public final class MigrationModelValidator {
    private MigrationModelValidator() {
    }

    public static void validate(DbMigrationModel model) {
        if (model == null) {
            return;
        }
        validateChangeList(model.getChangeset());
        if (model.getRollback() != null) {
            validateChangeList(model.getRollback().getChanges());
        }
    }

    private static void validateChangeList(List<?> changes) {
        if (changes == null) {
            return;
        }
        for (Object item : changes) {
            if (!(item instanceof DbChangeModel)) {
                continue;
            }
            DbChangeModel change = (DbChangeModel) item;
            if (change instanceof EqlChange) {
                EqlSupport.requireSingleDml(((EqlChange) change).getBody(), change.getId());
            } else if (change instanceof CreateViewChange) {
                CreateViewChange view = (CreateViewChange) change;
                if (view.getBody() != null) {
                    EqlSupport.requireSingleSelect(view.getBody(), change.getId());
                }
            } else if (change instanceof DbTypeFilterChange) {
                validateChangeList(((DbTypeFilterChange) change).getChanges());
            }
        }
    }
}
