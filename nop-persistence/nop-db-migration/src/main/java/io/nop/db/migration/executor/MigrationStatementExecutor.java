/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.model.CustomChange;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PURPOSE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;

/**
 * The statement execution seam (D9): it executes the ordered statements
 * through {@link io.nop.dao.jdbc.IJdbcTemplate} only, binds parameters through
 * the {@link SQL} object, and never renders. It has no renderer field or
 * parameter and never opens a connection or manages a transaction.
 */
public class MigrationStatementExecutor {

    public void executeAll(List<MigrationStatement> statements, MigrationContext context) {
        if (statements == null) {
            return;
        }
        for (MigrationStatement statement : statements) {
            execute(statement, context);
        }
    }

    public void execute(MigrationStatement statement, MigrationContext context) {
        if (statement == null) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_VERSION, (String) null)
                    .param(ARG_DETAIL, "statement is null");
        }
        switch (statement.getKind()) {
            case DDL:
                executeSql(((DdlStatement) statement).getSql(), ((DdlStatement) statement).getParams(),
                        "migration-ddl", context);
                break;
            case DML:
                executeSql(((DmlStatement) statement).getSql(), ((DmlStatement) statement).getParams(),
                        "migration-dml", context);
                break;
            case EQL:
                // Eql statements have no producer before WI18; executing one is a typed failure.
                throw new NopException(ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE)
                        .param(ARG_CHANGE_ID, (String) null)
                        .param(ARG_VERSION, (String) null)
                        .param(ARG_PURPOSE, "eql statement execution");
            case ESCAPE_HATCH:
                executeEscapeHatch((EscapeHatchStatement) statement, context);
                break;
            default:
                throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                        .param(ARG_VERSION, (String) null)
                        .param(ARG_DETAIL, "unknown statement kind: " + statement.getKind());
        }
    }

    private void executeSql(String sqlText, List<Object> params, String name, MigrationContext context) {
        SQL.SqlBuilder builder = SQL.begin()
                .querySpace(context.getQuerySpace())
                .name(name)
                .sqlWithParams(sqlText, params == null ? List.of() : params);
        context.getJdbcTemplate().executeUpdate(builder.end());
    }

    private void executeEscapeHatch(EscapeHatchStatement statement, MigrationContext context) {
        if (statement.getSource() == EscapeHatchSource.SQL) {
            SQL.SqlBuilder builder = SQL.begin()
                    .querySpace(context.getQuerySpace())
                    .name("migration-sql")
                    .sqlWithParams(statement.getPayload(), List.of());
            SQL sql = builder.end();
            if (statement.isMultiStatement()) {
                context.getJdbcTemplate().executeMultiSql(sql);
            } else {
                context.getJdbcTemplate().executeUpdate(sql);
            }
            return;
        }
        if (!(statement.getInput() instanceof CustomChange)) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                    .param(ARG_VERSION, (String) null)
                    .param(ARG_DETAIL, "a customChange escape hatch must carry a CustomChange model");
        }
        CustomChangeRunner.run((CustomChange) statement.getInput(), context, context.getDialect());
    }
}
