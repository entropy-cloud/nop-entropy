/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.commons.util.StringHelper;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropTableChange;

import java.util.List;

/**
 * Native {@code dropTable} handler. The DDL text is still the migrated legacy
 * construction: WI15 owns the {@code DropTable} template.
 */
public class DropTableHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.DROP_TABLE;
    }

    @Override
    public Class<DropTableChange> getChangeModelClass() {
        return DropTableChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("DropTable");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        if (StringHelper.isBlank(((DropTableChange) change).getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DropTableChange dropTable = (DropTableChange) change;
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.DROP_TABLE,
                buildDropTableSql(dropTable, context.getDialect()), null)));
    }

    /**
     * Existence guard: an absent table means the drop is already satisfied.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        DropTableChange dropTable = (DropTableChange) change;
        if (StringHelper.isBlank(dropTable.getName())) {
            return GuardOutcome.unsatisfied();
        }
        return GuardSupport.absentGuard(
                context.existsTable(dropTable.getSchemaName(), dropTable.getName()),
                "table " + dropTable.getName());
    }

    public static String buildDropTableSql(DropTableChange change, IDialect dialect) {
        return "DROP TABLE " + dialect.escapeSQLName(change.getName());
    }
}
