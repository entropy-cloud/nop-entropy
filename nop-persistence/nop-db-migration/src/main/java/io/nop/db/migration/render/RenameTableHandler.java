/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.dao.DaoErrors;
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
import io.nop.db.migration.model.RenameTableChange;
import io.nop.orm.ddl.DdlSqlCreator;

import java.util.List;

/**
 * Native {@code renameTable} handler: the only DDL source is
 * {@link DdlSqlCreator#renameTable(String, String)} (design 03 §4.3). A
 * dialect without a template gets a typed "unsupported" error, never a
 * hand-written fallback.
 */
public class RenameTableHandler implements IMigrationChangeHandler {
    public static final String CAPABILITY = "renameTable";

    @Override
    public String getChangeType() {
        return ChangeTypes.RENAME_TABLE;
    }

    @Override
    public Class<RenameTableChange> getChangeModelClass() {
        return RenameTableChange.class;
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
        RenameTableChange renameTable = (RenameTableChange) change;
        if (StringHelper.isBlank(renameTable.getOldTableName())) {
            throw RenderSupport.fieldRequired(context, change, "oldTableName");
        }
        if (StringHelper.isBlank(renameTable.getNewTableName())) {
            throw RenderSupport.fieldRequired(context, change, "newTableName");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        RenameTableChange renameTable = (RenameTableChange) change;
        String sql;
        try {
            sql = DdlSqlCreator.forDialect(context.getDialect())
                    .renameTable(renameTable.getOldTableName(), renameTable.getNewTableName());
        } catch (NopException e) {
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        return RenderOutcome.of(List.of(
                RenderSupport.ddl(context, change, DdlKind.RENAME_TABLE, sql, null)));
    }

    /**
     * Existence guard over the old/new table quadrants: only "old gone, new present"
     * is SATISFIED; "old present, new gone" is UNSATISFIED; both or neither is a
     * CONFLICT.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        RenameTableChange renameTable = (RenameTableChange) change;
        if (StringHelper.isBlank(renameTable.getOldTableName())
                || StringHelper.isBlank(renameTable.getNewTableName())) {
            return GuardOutcome.unsatisfied();
        }
        boolean oldExists = context.existsTable(renameTable.getSchemaName(), renameTable.getOldTableName());
        boolean newExists = context.existsTable(renameTable.getSchemaName(), renameTable.getNewTableName());
        return GuardSupport.renameGuard(oldExists, newExists,
                "table " + renameTable.getOldTableName(), "table " + renameTable.getNewTableName());
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::renameTable;
    }
}
