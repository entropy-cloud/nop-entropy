package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataRow;

import java.util.regex.Pattern;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_QUERY_FAILED;

/**
 * Shared {@code SELECT COUNT(*)} probe of the count-based leaves
 * ({@code tableIsEmpty} / {@code rowCount}).
 *
 * <p>Identifiers are never bindable parameters. Table and schema names are validated
 * against a strict plain-identifier pattern first, then normalized/escaped by the
 * dialect and concatenated into the ANSI count query. There is no
 * the metadata catalog query and no dialect branch: the only dialect work is
 * name normalization. A failing query (for example a missing table) stays a typed
 * error, never a count of zero.</p>
 */
final class PreconditionTableCounts {

    private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    private PreconditionTableCounts() {
    }

    static String countSql(IDialect dialect, String schemaName, String tableName) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM ");
        if (schemaName != null && !schemaName.isEmpty()) {
            sql.append(dialect.normalizeTableName(schemaName)).append('.');
        }
        sql.append(dialect.normalizeTableName(tableName));
        return sql.toString();
    }

    static long countRows(IJdbcTemplate jdbcTemplate, IDialect dialect, String querySpace,
                          String schemaName, String tableName,
                          PreconditionEvaluationContext context, String preconditionId,
                          String preconditionType) {
        requireIdentifier(context, preconditionId, "schemaName", schemaName);
        requireIdentifier(context, preconditionId, "tableName", tableName);

        String sqlText = countSql(dialect, schemaName, tableName);
        Long count;
        try {
            count = jdbcTemplate.executeQuery(
                    SQL.begin().querySpace(querySpace).sql(sqlText).end(),
                    dataSet -> {
                        if (!dataSet.hasNext()) {
                            return null;
                        }
                        IDataRow row = dataSet.next();
                        return row.getLong(0);
                    });
        } catch (NopException e) {
            throw new NopException(ERR_DB_MIGRATION_PRECONDITION_QUERY_FAILED, e)
                    .param(ARG_PRECONDITION_ID, preconditionId)
                    .param(ARG_PRECONDITION_TYPE, preconditionType)
                    .param(ARG_VERSION, context == null ? null : context.getVersion())
                    .param(ARG_TABLE_NAME, tableName)
                    .param(ARG_DETAIL, e.getMessage());
        }
        if (count == null) {
            throw new NopException(ERR_DB_MIGRATION_PRECONDITION_QUERY_FAILED)
                    .param(ARG_PRECONDITION_ID, preconditionId)
                    .param(ARG_PRECONDITION_TYPE, preconditionType)
                    .param(ARG_VERSION, context == null ? null : context.getVersion())
                    .param(ARG_TABLE_NAME, tableName)
                    .param(ARG_DETAIL, "SELECT COUNT(*) returned no row");
        }
        return count;
    }

    /**
     * A name is either absent or a plain identifier. Quotes, dots, whitespace and every
     * other SQL fragment character are rejected before the name reaches the SQL text.
     */
    private static void requireIdentifier(PreconditionEvaluationContext context, String preconditionId,
                                          String role, String value) {
        if (value == null) {
            if ("tableName".equals(role)) {
                throw IPreconditionChecker.invalidModel(context, preconditionId,
                        "tableName is required");
            }
            return;
        }
        if (!PLAIN_IDENTIFIER.matcher(value).matches()) {
            throw IPreconditionChecker.invalidModel(context, preconditionId,
                    role + " [" + value + "] is not a plain SQL identifier");
        }
    }
}
