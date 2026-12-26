/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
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
import java.util.Locale;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_NEW_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT;

/**
 * Native {@code renameColumn} handler.
 *
 * <p>Dialect dispatch is by exact dialect name: {@code mysql5.7} is a distinct
 * dialect whose CHANGE syntax needs the complete column type (not carried by
 * the change model), and mssql uses sp_rename. Unsupported or unknown dialects
 * fail closed with a structured error instead of silently rewriting the change
 * semantics. WI15 plan 2677 Phase 3: the DDL text comes exclusively from the
 * nop-orm {@link DdlSqlCreator} (xlib {@code RenameColumn} tag) via
 * {@link MigrationDdlAdapter}.</p>
 */
public class RenameColumnHandler implements IMigrationChangeHandler {
    public static final String CAPABILITY = "renameColumn";

    /**
     * Exact dialect names that support {@code ALTER TABLE ... RENAME COLUMN}.
     * Deliberately a standalone exact-name set: the MySQL family also
     * contains mysql5.7, which must be rejected here.
     */
    public static final Set<String> SUPPORTED_DIALECTS = Set.of(
            "mysql", "mariadb", "postgresql", "oracle", "h2", "duckdb");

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
        requireDialectSupported(context, renameColumn);
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        RenameColumnChange renameColumn = (RenameColumnChange) change;
        requireDialectSupported(context, renameColumn);
        return RenderOutcome.of(List.of(RenderSupport.ddl(context, change, DdlKind.RENAME_COLUMN,
                buildRenameColumnSql(renameColumn, context.getDialect()), null)));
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
        checkDialectSupported(dialect, change);
        String[] pair = MigrationDdlAdapter.renameColumnPairOf(change);
        return DdlSqlCreator.forDialect(dialect).renameColumn(pair[0], pair[1], pair[2]);
    }

    public static void checkDialectSupported(IDialect dialect, RenameColumnChange change) {
        String name = dialect == null ? null : dialect.getName();
        if (name == null || !SUPPORTED_DIALECTS.contains(name.toLowerCase(Locale.ROOT))) {
            throw new NopException(ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT)
                    .param(ARG_DIALECT_NAME, name)
                    .param(ARG_TABLE_NAME, change.getTableName())
                    .param(ARG_COLUMN_NAME, change.getColumnName())
                    .param(ARG_NEW_COLUMN_NAME, change.getNewColumnName());
        }
    }

    /**
     * The handler boundary: the dedicated dialect error of the SQL builder is
     * translated into the unified capability error, keeping it as the cause.
     */
    private static void requireDialectSupported(MigrationRenderContext context, RenameColumnChange change) {
        try {
            checkDialectSupported(context.getDialect(), change);
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::renameColumn;
    }
}
