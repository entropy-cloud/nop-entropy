/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.render;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.DdlKind;
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.xlang.XLangErrors;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_ELEMENT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_PURPOSE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN;

final class RenderSupport {
    private RenderSupport() {
    }

    static NopException fieldRequired(MigrationRenderContext context, DbChangeModel change, String field) {
        return new NopException(ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED)
                .param(ARG_CHANGE_ID, change.getId())
                .param(ARG_CHANGE_TYPE, change.getType())
                .param(ARG_ELEMENT_NAME, field);
    }

    /**
     * The single shape of a dialect capability failure (D13/R9): the unified
     * error carries the dialect, the capability and the change identity, and
     * the original dedicated error stays as the cause.
     */
    static NopException dialectUnsupported(MigrationRenderContext context, String capability, Throwable cause) {
        NopException error = cause == null
                ? new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED)
                : new NopException(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED, cause);
        return error
                .param(ARG_DIALECT_NAME, context.getDialect() == null ? null : context.getDialect().getName())
                .param(ARG_CAPABILITY, capability)
                .param(ARG_CHANGE_ID, context.getChangeId())
                .param(ARG_VERSION, context.getVersion());
    }

    /**
     * XPL wraps non-bizFatal exceptions from tag evaluation as
     * {@code ERR_EXEC_INVOKE_METHOD_FAIL}; the typed dialect error thrown inside a
     * template (e.g. {@code std-data-type-not-supported}) must stay the surface
     * error, so the wrapper is unwrapped here.
     */
    static NopException unwrapTemplateError(NopException e) {
        if (XLangErrors.ERR_EXEC_INVOKE_METHOD_FAIL.getErrorCode().equals(e.getErrorCode())
                && e.getCause() instanceof NopException) {
            return (NopException) e.getCause();
        }
        return e;
    }

    static DdlStatement ddl(MigrationRenderContext context, DbChangeModel change, DdlKind ddlKind,
                            String sql, List<Object> params) {
        return new DdlStatement(context.getChangeId(), context.getVersion(), context.getChangeOrder(),
                ddlKind, change, sql, params);
    }

    static DmlStatement dml(MigrationRenderContext context, String sql, List<Object> params,
                            boolean unsafeLegacyWhere) {
        return new DmlStatement(sql, params, context.getChangeId(), unsafeLegacyWhere);
    }

    /**
     * The EQL is syntactically valid but its compilation/execution belongs to
     * WI18: it is a typed failure, never a fallback to concatenated SQL and
     * never a silent skip.
     */
    static NopException eqlUnavailable(MigrationRenderContext context, DbChangeModel change, String purpose) {
        return new NopException(ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE)
                .param(ARG_CHANGE_ID, change.getId())
                .param(ARG_VERSION, context.getVersion())
                .param(ARG_PURPOSE, purpose);
    }

    /**
     * STRICT: the {@code <where>} is EQL; it must be present and parse as a
     * boolean expression. LEGACY: raw SQL, gated by the escape hatch policy.
     */
    static void validateWhere(MigrationRenderContext context, DbChangeModel change, String where) {
        if (parseMode(context) == MigrationParseMode.STRICT) {
            if (io.nop.commons.util.StringHelper.isBlank(where)) {
                throw fieldRequired(context, change, "where");
            }
            io.nop.db.migration.core.EqlSupport.requireBooleanExpr(where, change.getId());
        } else if (io.nop.commons.util.StringHelper.isNotBlank(where)) {
            requireEscapeHatchAllowed(context, change);
        }
    }

    static MigrationParseMode parseMode(MigrationRenderContext context) {
        if (context.getMigrationContext() == null || context.getMigrationContext().getParseMode() == null) {
            return MigrationParseMode.STRICT;
        }
        return context.getMigrationContext().getParseMode();
    }

    static SqlEscapeHatchPolicy escapeHatchPolicy(MigrationRenderContext context) {
        if (context.getMigrationContext() == null
                || context.getMigrationContext().getSqlEscapeHatchPolicy() == null) {
            return SqlEscapeHatchPolicy.FORBID;
        }
        return context.getMigrationContext().getSqlEscapeHatchPolicy();
    }

    /**
     * The escape hatch (raw SQL or a legacy SQL predicate) is only allowed when
     * the policy explicitly allows it.
     */
    static void requireEscapeHatchAllowed(MigrationRenderContext context, DbChangeModel change) {
        if (escapeHatchPolicy(context) == SqlEscapeHatchPolicy.FORBID) {
            throw new NopException(ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN)
                    .param(ARG_CHANGE_ID, change.getId())
                    .param(ARG_VERSION, context.getVersion());
        }
    }
}
