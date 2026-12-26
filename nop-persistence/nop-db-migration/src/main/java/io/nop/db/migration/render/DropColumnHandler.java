/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.DaoErrors;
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
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlTableDef;

import java.util.List;

/**
 * Native {@code dropColumn} handler. WI15 plan 2677 Phase 3: the DDL text comes
 * exclusively from the nop-orm {@link DdlSqlCreator} (input-model entry, xlib
 * templates) via {@link MigrationDdlAdapter}; no hand-written SQL here.
 */
public class DropColumnHandler implements IMigrationChangeHandler {

    public static final String CAPABILITY = "dropColumn";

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
        return DdlRendering.ddlSqlCreator();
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
        String sql;
        try {
            sql = buildDropColumnSql(dropColumn, context.getDialect());
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.DROP_COLUMN, sql, null)));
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
        DdlTableDef table = MigrationDdlAdapter.tableRefOf(change.getTableName());
        return DdlSqlCreator.forDialect(dialect).dropColumn(table,
                MigrationDdlAdapter.dropColumnOf(change, table));
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::dropColumn;
    }
}
