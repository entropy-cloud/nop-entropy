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
import io.nop.db.migration.model.DropIndexChange;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.orm.ddl.model.DdlTableDef;

import java.util.List;

/**
 * Native {@code dropIndex} handler. The DDL text is still the migrated legacy
 * construction: WI15 owns the {@code DropIndex} template. WI15 plan 2677 Phase 3:
 * the DDL text comes exclusively from the nop-orm {@link DdlSqlCreator} (input-model
 * entry, xlib templates) via {@link MigrationDdlAdapter}.
 */
public class DropIndexHandler implements IMigrationChangeHandler {

    public static final String CAPABILITY = "dropIndex";

    @Override
    public String getChangeType() {
        return ChangeTypes.DROP_INDEX;
    }

    @Override
    public Class<DropIndexChange> getChangeModelClass() {
        return DropIndexChange.class;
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
        if (StringHelper.isBlank(((DropIndexChange) change).getName())) {
            throw RenderSupport.fieldRequired(context, change, "name");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        DropIndexChange dropIndex = (DropIndexChange) change;
        String sql;
        try {
            sql = buildDropIndexSql(dropIndex, context.getDialect());
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.DROP_INDEX, sql, null)));
    }

    /**
     * Existence guard: an absent index means the drop is already satisfied. Index
     * metadata is table-scoped, so a change without a table name can not decide
     * existence: it is UNKNOWN, never a false SATISFIED.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        DropIndexChange dropIndex = (DropIndexChange) change;
        if (StringHelper.isBlank(dropIndex.getName())) {
            return GuardOutcome.unsatisfied();
        }
        if (StringHelper.isBlank(dropIndex.getTableName())) {
            return GuardOutcome.unknown("index metadata is table-scoped but the change has no tableName");
        }
        return GuardSupport.absentGuard(
                context.existsIndex(dropIndex.getSchemaName(), dropIndex.getTableName(), dropIndex.getName()),
                "index " + dropIndex.getName());
    }

    public static String buildDropIndexSql(DropIndexChange change, IDialect dialect) {
        DdlTableDef table = MigrationDdlAdapter.tableRefOf(change.getTableName());
        return DdlSqlCreator.forDialect(dialect).dropIndex(table, MigrationDdlAdapter.dropIndexOf(change));
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::dropIndex;
    }
}
