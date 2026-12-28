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
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.SqlScript;
import io.nop.db.migration.DbTypeNames;
import io.nop.db.migration.core.MigrationSqlScripts;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbSpecificSql;
import io.nop.db.migration.model.SqlChange;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT;

import java.util.List;

/**
 * Native {@code sql} handler: the escape hatch is represented as an
 * {@link EscapeHatchStatement} with the unsafe flag, and is gated by the
 * {@code sql-escape-hatch} policy (default forbid).
 */
public class SqlChangeHandler implements IMigrationChangeHandler {
    public static final String CAPABILITY = "sqlDialectVariant";

    @Override
    public String getChangeType() {
        return ChangeTypes.SQL;
    }

    @Override
    public Class<SqlChange> getChangeModelClass() {
        return SqlChange.class;
    }

    @Override
    public ChangeDeclarations getDeclarations() {
        return DefaultChangeContracts.declarationsFor(getChangeType());
    }

    @Override
    public void validate(DbChangeModel change, MigrationRenderContext context) {
        RenderSupport.requireEscapeHatchAllowed(context, change);
        sqlForDialect((SqlChange) change, context);
    }

    @Override
    public RenderOutcome render(DbChangeModel change, MigrationRenderContext context) {
        RenderSupport.requireEscapeHatchAllowed(context, change);
        SqlChange sqlChange = (SqlChange) change;
        String sql = sqlForDialect(sqlChange, context);
        SqlScript script = MigrationSqlScripts.parse(sql, sqlChange.isSplitStatements(),
                sqlChange.isStripComments(), context.getChangeId(), MigrationSqlScripts.INLINE);
        return RenderOutcome.of(List.of(
                EscapeHatchStatement.sql(sql, change, sqlChange.isSplitStatements(),
                        sqlChange.isStripComments(), script)));
    }

    /**
     * The handler boundary: a missing dialect variant is a unified capability
     * failure whose cause is the dedicated "no SQL for dialect" error.
     */
    private static String sqlForDialect(SqlChange change, MigrationRenderContext context) {
        try {
            return getSqlForDialect(change, context.getDialect());
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT.getErrorCode().equals(e.getErrorCode())) {
                throw RenderSupport.dialectUnsupported(context, CAPABILITY, e);
            }
            throw e;
        }
    }

    /**
     * The dialect-specific SQL text, or the generic body. A missing text is a
     * typed failure, never an empty statement.
     */
    public static String getSqlForDialect(SqlChange change, IDialect dialect) {
        if (change.getDbSpecific() != null && !change.getDbSpecific().isEmpty()) {
            String dialectName = DbTypeNames.normalizeDbType(dialect.getName());
            for (DbSpecificSql specific : change.getDbSpecific()) {
                if (specific.getDbType() != null
                        && DbTypeNames.normalizeDbType(specific.getDbType()).equals(dialectName)) {
                    return specific.getBody();
                }
            }
        }
        String body = change.getBody();
        if (StringHelper.isBlank(body)) {
            throw new NopException(ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT)
                    .param(ARG_CHANGE_TYPE, ChangeTypes.SQL);
        }
        return body;
    }
}
