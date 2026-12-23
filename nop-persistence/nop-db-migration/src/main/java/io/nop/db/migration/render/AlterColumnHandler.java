/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.commons.util.StringHelper;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.IInverseChangeGenerator;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.executor.DdlSyntax;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.DbChangeModel;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;

/**
 * Native {@code alterColumn} handler. The DDL text is still the migrated legacy
 * construction: WI15 owns the {@code ModifyColumn} template.
 */
public class AlterColumnHandler implements IMigrationChangeHandler {
    public static final String CAPABILITY = "alterColumn";

    @Override
    public String getChangeType() {
        return ChangeTypes.ALTER_COLUMN;
    }

    @Override
    public Class<AlterColumnChange> getChangeModelClass() {
        return AlterColumnChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public DdlRendering getDdlRendering() {
        return DdlRendering.transitional("ModifyColumn");
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        AlterColumnChange alterColumn = (AlterColumnChange) change;
        if (StringHelper.isBlank(alterColumn.getTableName())) {
            throw RenderSupport.fieldRequired(context, change, "tableName");
        }
        if (StringHelper.isBlank(alterColumn.getColumnName())) {
            throw RenderSupport.fieldRequired(context, change, "columnName");
        }
        if (alterColumn.getNewType() == null && alterColumn.getNewNullable() == null
                && StringHelper.isBlank(alterColumn.getNewDefaultValue())
                && alterColumn.getNewDefaultString() == null && alterColumn.getNewDefaultNumeric() == null
                && alterColumn.getNewDefaultBoolean() == null && alterColumn.getNewDefaultDate() == null
                && alterColumn.getNewDefaultDateTime() == null) {
            throw RenderSupport.fieldRequired(context, change, "newType|newNullable|newDefault*");
        }
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        AlterColumnChange alterColumn = (AlterColumnChange) change;
        List<String> sqls;
        try {
            sqls = buildAlterColumnSqls(alterColumn, context.getDialect());
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
        if (sqls.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        List<MigrationStatement> statements = new ArrayList<>(sqls.size());
        for (String sql : sqls) {
            if (StringHelper.isNotBlank(sql)) {
                statements.add(RenderSupport.ddl(context, change, DdlKind.ALTER_COLUMN, sql, null));
            }
        }
        if (statements.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_CHANGE_TYPE, change.getType());
        }
        return RenderOutcome.of(statements);
    }

    /**
     * One statement per action: PostgreSQL/H2 do not accept chained
     * "TYPE x SET NOT NULL" in a single ALTER COLUMN clause, and MySQL needs a
     * single MODIFY COLUMN statement with the full definition.
     */
    public static List<String> buildAlterColumnSqls(AlterColumnChange change, IDialect dialect) {
        String tableName = dialect.escapeSQLName(change.getTableName());
        String columnName = dialect.escapeSQLName(change.getColumnName());

        String typeSql = null;
        StdSqlType newType = change.getNewType();
        if (newType != null) {
            Integer size = change.getNewSize();
            int precision = size != null && size > 0 ? size : -1;
            Integer digits = change.getNewDecimalDigits();
            int scale = digits != null && digits > 0 ? digits : -1;
            typeSql = dialect.stdToNativeSqlType(newType, precision, scale).toString();
        }
        Boolean newNullable = change.getNewNullable();
        String newDefault = DdlSyntax.renderNewDefaultValue(change, dialect);

        List<String> statements = new ArrayList<>();
        switch (DdlSyntax.family(dialect)) {
            case DdlSyntax.FAMILY_MYSQL:
            case DdlSyntax.FAMILY_ORACLE:
            case DdlSyntax.FAMILY_MSSQL:
                // MODIFY (Oracle) / MODIFY COLUMN (MySQL) / ALTER COLUMN (MSSQL)
                // replace the whole column definition, so the new type is
                // required to also change nullability or the default value
                if (typeSql == null && (newNullable != null || StringHelper.isNotBlank(newDefault))) {
                    throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                            .param(ARG_TABLE_NAME, change.getTableName())
                            .param(ARG_COLUMN_NAME,
                                    change.getColumnName() + ": newType is required on this dialect to alter"
                                            + " nullability or default value");
                }
                statements.add("ALTER TABLE " + tableName
                        + modifyColumnClause(dialect, columnName, typeSql, newNullable, newDefault));
                return statements;
            default:
                // PostgreSQL/H2 standard form: one ALTER COLUMN action per statement
                if (typeSql != null) {
                    statements.add("ALTER TABLE " + tableName + " ALTER COLUMN " + columnName
                            + (DdlSyntax.family(dialect) == DdlSyntax.FAMILY_H2 ? " SET DATA TYPE " : " TYPE ")
                            + typeSql);
                }
                if (newNullable != null) {
                    statements.add("ALTER TABLE " + tableName + " ALTER COLUMN " + columnName
                            + (newNullable ? " DROP NOT NULL" : " SET NOT NULL"));
                }
                if (StringHelper.isNotBlank(newDefault)) {
                    statements.add("ALTER TABLE " + tableName + " ALTER COLUMN " + columnName
                            + " SET DEFAULT " + newDefault);
                }
                return statements;
        }
    }

    private static String modifyColumnClause(IDialect dialect, String columnName, String typeSql,
                                             Boolean newNullable, String newDefault) {
        StringBuilder sb = new StringBuilder();
        String family = DdlSyntax.family(dialect);
        if (family == DdlSyntax.FAMILY_ORACLE) {
            sb.append(" MODIFY (").append(columnName);
        } else if (family == DdlSyntax.FAMILY_MSSQL) {
            sb.append(" ALTER COLUMN ").append(columnName);
        } else {
            sb.append(" MODIFY COLUMN ").append(columnName);
        }
        if (typeSql != null) {
            sb.append(" ").append(typeSql);
        }
        if (newNullable != null) {
            sb.append(newNullable ? " NULL" : " NOT NULL");
        }
        if (StringHelper.isNotBlank(newDefault)) {
            sb.append(" DEFAULT ").append(newDefault);
        }
        if (family == DdlSyntax.FAMILY_ORACLE) {
            sb.append(")");
        }
        return sb.toString();
    }

    @Override
    public IInverseChangeGenerator getInverseGenerator() {
        return InverseGenerators::alterColumn;
    }
}
