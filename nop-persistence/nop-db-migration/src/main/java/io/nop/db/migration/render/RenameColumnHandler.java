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
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.orm.ddl.DdlSqlCreator;
import io.nop.commons.util.StringHelper;

import java.util.List;

import static io.nop.dao.DaoErrors.ARG_SQL_TEXT;

/**
 * Native {@code renameColumn} handler.
 *
 * <p>WI16 plan 2678 Phase 3 (D4a): the exact-name gate in this handler is
 * deleted; dialect coverage is expressed exclusively in the xlib layer — the base
 * {@code RenameColumn} tag fails closed with {@code ERR_SQL_FEATURE_NOT_SUPPORTED},
 * covered dialects ({@code mysql/mariadb/postgresql/oracle/h2/duckdb}, h2gis via h2)
 * override the tag with real syntax, and {@code mysql5.7} explicitly overrides it back
 * to the typed failure so it cannot silently inherit the mysql form. The handler only
 * translates the template error into the unified capability error via
 * {@link RenderSupport#dialectUnsupported} (D5). The DDL text comes exclusively from
 * the nop-orm {@link DdlSqlCreator} via {@link MigrationDdlAdapter}.</p>
 */
public class RenameColumnHandler implements IMigrationChangeHandler {
    public static final String CAPABILITY = "renameColumn";

    @Override
    public String getChangeType() {
        return ChangeTypes.RENAME_COLUMN;
    }

    @Override
    public Class<RenameColumnChange> getChangeModelClass() {
        return RenameColumnChange.class;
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
        RenameColumnChange renameColumn = (RenameColumnChange) change;
        if (StringHelper.isBlank(renameColumn.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (StringHelper.isBlank(renameColumn.getColumnName())) {
            throw RenderSupport.fieldRequired(context, change, "columnName");
        }
        if (StringHelper.isBlank(renameColumn.getNewColumnName())) {
            throw RenderSupport.fieldRequired(context, change, "newColumnName");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        RenameColumnChange renameColumn = (RenameColumnChange) change;
        String sql;
        try {
            sql = buildRenameColumnSql(renameColumn, context.getDialect());
        } catch (NopException e) {
            e = RenderSupport.unwrapTemplateError(e);
            if (DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        return RenderOutcome.of(List.of(
                RenderSupport.ddl(context, change, DdlKind.RENAME_COLUMN, sql, null)));
    }

    /**
     * Existence guard over the old/new column quadrants: only "old gone, new present"
     * is SATISFIED; "old present, new gone" is UNSATISFIED; both or neither is a
     * CONFLICT.
     */
    @Override
    public GuardOutcome evaluateGuard(DbChangeModel change, GuardEvaluationContext context) {
        RenameColumnChange renameColumn = (RenameColumnChange) change;
        if (StringHelper.isBlank(renameColumn.getTableName())
                || StringHelper.isBlank(renameColumn.getColumnName())
                || StringHelper.isBlank(renameColumn.getNewColumnName())) {
            return GuardOutcome.unsatisfied();
        }
        boolean oldExists = context.existsColumn(renameColumn.getSchemaName(), renameColumn.getTableName(),
                renameColumn.getColumnName());
        boolean newExists = context.existsColumn(renameColumn.getSchemaName(), renameColumn.getTableName(),
                renameColumn.getNewColumnName());
        return GuardSupport.renameGuard(oldExists, newExists,
                "column " + renameColumn.getTableName() + '.' + renameColumn.getColumnName(),
                "column " + renameColumn.getTableName() + '.' + renameColumn.getNewColumnName());
    }

    public static String buildRenameColumnSql(RenameColumnChange change, IDialect dialect) {
        if (dialect == null) {
            // no dialect selected: fail closed with the same typed template error
            // instead of guessing a dialect-specific form
            throw new NopException(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED)
                    .param(ARG_SQL_TEXT, CAPABILITY);
        }
        String[] pair = MigrationDdlAdapter.renameColumnPairOf(change);
        return DdlSqlCreator.forDialect(dialect).renameColumn(pair[0], pair[1], pair[2]);
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::renameColumn;
    }
}
