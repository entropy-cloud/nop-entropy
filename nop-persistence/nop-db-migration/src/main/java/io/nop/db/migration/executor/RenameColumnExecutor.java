/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.RenameColumnChange;

import java.util.Locale;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_NEW_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT;

/**
 * Executes {@code ALTER TABLE t RENAME COLUMN old TO new}.
 *
 * <p>The SQL form is supported by MySQL 8.0+, MariaDB 10.5+, PostgreSQL,
 * Oracle 12c+, H2 and duckdb. Dialect dispatch is by exact dialect name (not
 * family): {@code mysql5.7} is a distinct dialect whose CHANGE syntax needs
 * the complete column type (not carried by the change model), and mssql uses
 * sp_rename. Unsupported or unknown dialects fail closed with a structured
 * error instead of silently rewriting the change semantics.
 */
public class RenameColumnExecutor implements IChangeExecutor {

    public static final String CHANGE_TYPE = "renameColumn";

    /**
     * Exact dialect names that support {@code ALTER TABLE ... RENAME COLUMN}.
     * Deliberately a standalone exact-name set: DdlSyntax.MYSQL_LIKE also
     * contains mysql5.7, which must fall back here.
     */
    public static final Set<String> SUPPORTED_DIALECTS = Set.of(
        "mysql", "mariadb", "postgresql", "oracle", "h2", "duckdb");

    @Override
    public void execute(AbstractComponentModel change, MigrationContext context, IDialect dialect) {
        RenameColumnChange renameColumn = (RenameColumnChange) change;
        String tableName = renameColumn.getTableName();
        String columnName = renameColumn.getColumnName();
        String newColumnName = renameColumn.getNewColumnName();
        if (StringHelper.isBlank(tableName) || StringHelper.isBlank(columnName)
            || StringHelper.isBlank(newColumnName)) {
            return;
        }
        String sql = buildRenameColumnSql(renameColumn, dialect);
        if (StringHelper.isNotBlank(sql)) {
            context.getJdbcTemplate().executeUpdate(
                SQL.begin()
                    .querySpace(context.getQuerySpace())
                    .name("rename-column-" + tableName + "-" + columnName)
                    .append(sql)
                    .end()
            );
        }
    }

    @Override
    public String generateRollbackSql(AbstractComponentModel change, IDialect dialect) {
        RenameColumnChange renameColumn = (RenameColumnChange) change;
        checkDialectSupported(dialect, renameColumn);
        return "ALTER TABLE " + dialect.escapeSQLName(renameColumn.getTableName()) +
               " RENAME COLUMN " + dialect.escapeSQLName(renameColumn.getNewColumnName()) +
               " TO " + dialect.escapeSQLName(renameColumn.getColumnName());
    }

    @Override
    public boolean supports(String changeType) {
        return CHANGE_TYPE.equals(changeType);
    }

    protected String buildRenameColumnSql(RenameColumnChange change, IDialect dialect) {
        checkDialectSupported(dialect, change);
        return "ALTER TABLE " + dialect.escapeSQLName(change.getTableName()) +
               " RENAME COLUMN " + dialect.escapeSQLName(change.getColumnName()) +
               " TO " + dialect.escapeSQLName(change.getNewColumnName());
    }

    private void checkDialectSupported(IDialect dialect, RenameColumnChange change) {
        String name = dialect == null ? null : dialect.getName();
        if (name == null || !SUPPORTED_DIALECTS.contains(name.toLowerCase(Locale.ROOT))) {
            throw new NopException(ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT)
                .param(ARG_DIALECT_NAME, name)
                .param(ARG_TABLE_NAME, change.getTableName())
                .param(ARG_COLUMN_NAME, change.getColumnName())
                .param(ARG_NEW_COLUMN_NAME, change.getNewColumnName());
        }
    }
}
