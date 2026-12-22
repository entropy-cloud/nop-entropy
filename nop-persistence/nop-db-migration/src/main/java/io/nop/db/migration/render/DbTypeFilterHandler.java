/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.executor.DbTypeNames;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbTypeFilterChange;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;

/**
 * {@code dbTypeFilter} handler: dispatches nested changes through the same
 * registry (D10). A dialect mismatch is the only legal empty statement list
 * and carries an explicit reason.
 *
 * <p>The parse layer already restricts the nested changes to {@code sql} /
 * {@code customChange}; the handler re-asserts it defensively. Guard / replay /
 * atomicity are declared as the wrapper floor: the nested set has no guard in
 * this work item (F14).</p>
 */
public class DbTypeFilterHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.DB_TYPE_FILTER;
    }

    @Override
    public Class<DbTypeFilterChange> getChangeModelClass() {
        return DbTypeFilterChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        DbTypeFilterChange filter = (DbTypeFilterChange) change;
        if (filter.getDbTypes() == null || filter.getDbTypes().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "dbTypes");
        }
        if (filter.getChanges() == null || filter.getChanges().isEmpty()) {
            throw RenderSupport.fieldRequired(context, change, "changes");
        }
        for (DbChangeModel nested : filter.getChanges()) {
            if (nested == null) {
                throw RenderSupport.fieldRequired(context, change, "changes[]");
            }
            String nestedType = nested.getType();
            if (nestedType != null && !ChangeTypes.SQL.equals(nestedType)
                    && !ChangeTypes.CUSTOM_CHANGE.equals(nestedType)) {
                throw new NopException(ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE)
                        .param(ARG_CHANGE_TYPE, nestedType)
                        .param(ARG_CHANGE_ID, nested.getId());
            }
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DbTypeFilterChange filter = (DbTypeFilterChange) change;
        Set<String> dbTypes = filter.getDbTypes();
        String currentDbType = DbTypeNames.normalizeDbType(context.getDialect().getName());
        boolean matched = false;
        for (String allowedType : dbTypes) {
            if (allowedType != null && DbTypeNames.normalizeDbType(allowedType).equals(currentDbType)) {
                matched = true;
                break;
            }
        }
        if (!matched) {
            return RenderOutcome.dialectFiltered("dialect " + currentDbType
                    + " is not in dbTypes " + dbTypes + " of change " + change.getId());
        }

        List<MigrationStatement> statements = new ArrayList<>();
        for (DbChangeModel nested : filter.getChanges()) {
            statements.addAll(context.renderNested(nested).getStatements());
        }
        if (statements.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        return RenderOutcome.of(statements);
    }
}
