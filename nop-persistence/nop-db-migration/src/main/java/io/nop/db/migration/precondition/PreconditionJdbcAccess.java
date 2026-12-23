package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;

import java.util.function.BooleanSupplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;

/**
 * Shared access to the command's JDBC seam for precondition checkers.
 *
 * <p>A missing template or dialect is a typed error, never an NPE and never a boolean
 * answer. A metadata probe that the dialect does not implement is the unified
 * unsupported-capability error, not "does not exist".</p>
 */
final class PreconditionJdbcAccess {

    private PreconditionJdbcAccess() {
    }

    static IJdbcTemplate requireJdbcTemplate(PreconditionEvaluationContext context) {
        IJdbcTemplate jdbcTemplate = context == null ? null : context.getJdbcTemplate();
        if (jdbcTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, context == null ? null : context.getQuerySpace());
        }
        return jdbcTemplate;
    }

    static IDialect requireDialect(PreconditionEvaluationContext context) {
        IDialect dialect = context == null ? null : context.getDialect();
        if (dialect == null) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, context == null ? null : context.getQuerySpace());
        }
        return dialect;
    }

    /**
     * Runs a platform metadata probe. {@link UnsupportedOperationException} means the
     * dialect has no implementation for the capability, which is an error - not an
     * absent object.
     */
    static boolean exists(IJdbcTemplate jdbcTemplate, String querySpace, String capability,
                          BooleanSupplier probe) {
        try {
            return probe.getAsBoolean();
        } catch (UnsupportedOperationException e) {
            IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED, e)
                    .param(ARG_DIALECT_NAME, dialect == null ? null : dialect.getName())
                    .param(ARG_CAPABILITY, capability);
        }
    }
}
