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
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DropColumnChange;

import java.util.List;

/**
 * Native {@code dropColumn} handler. The DDL text is still the migrated legacy
 * construction: WI15 owns the {@code DropColumn} template.
 */
public class DropColumnHandler implements IMigrationChangeHandler {

    @Override
    public String getChangeType() {
        return ChangeTypes.DROP_COLUMN;
    }

    @Override
    public Class<DropColumnChange> getChangeModelClass() {
        return DropColumnChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("DropColumn");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        DropColumnChange dropColumn = (DropColumnChange) change;
        if (StringHelper.isBlank(dropColumn.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (StringHelper.isBlank(dropColumn.getColumnName())) {
            throw RenderSupport.fieldRequired(context, change, "columnName");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DropColumnChange dropColumn = (DropColumnChange) change;
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.DROP_COLUMN,
                buildDropColumnSql(dropColumn, context.getDialect()), null)));
    }

    /**
     * Existence guard: an absent column means the drop is already satisfied.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        DropColumnChange dropColumn = (DropColumnChange) change;
        if (StringHelper.isBlank(dropColumn.getTableName()) || StringHelper.isBlank(dropColumn.getColumnName())) {
            return GuardOutcome.unsatisfied();
        }
        return GuardSupport.absentGuard(
                context.existsColumn(dropColumn.getSchemaName(), dropColumn.getTableName(),
                        dropColumn.getColumnName()),
                "column " + dropColumn.getTableName() + '.' + dropColumn.getColumnName());
    }

    public static String buildDropColumnSql(DropColumnChange change, IDialect dialect) {
        return "ALTER TABLE " + dialect.escapeSQLName(change.getTableName())
                + " DROP COLUMN " + dialect.escapeSQLName(change.getColumnName());
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::dropColumn;
    }
}
