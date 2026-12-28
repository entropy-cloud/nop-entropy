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
import io.nop.db.migration.api.DdlStatement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.EqlStatement;
import io.nop.db.migration.api.EscapeHatchSource;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.api.RenderOutcome;
import io.nop.db.migration.api.SqlFileStatement;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationHandlerRegistry;
import io.nop.db.migration.core.MigrationStatementValidator;
import io.nop.db.migration.model.DbChangeModel;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATEMENT_KIND;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EMPTY_STATEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HANDLER_CLASS_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_STATEMENT;

/**
 * The only rendering entry (D2/D11). One instance per command; it holds the
 * resolved dialect of that command and no static state.
 *
 * <p>Every change is dispatched through the single handler registry, validated
 * and rendered exactly once. Nested {@code dbTypeFilter} changes recurse
 * through the same instance and keep the top-level change identity.</p>
 */
public class MigrationRenderer implements IMigrationRenderer {
    private final MigrationHandlerRegistry handlers;
    private final MigrationContext migrationContext;
    private final IDialect dialect;

    public MigrationRenderer(MigrationHandlerRegistry handlers, MigrationContext migrationContext,
                             IDialect dialect) {
        this.handlers = handlers;
        this.migrationContext = migrationContext;
        this.dialect = dialect;
    }

    @Override
    public List<MigrationStatement> render(DbChangeModel change, String version, int changeOrder) {
        String topChangeId = change == null ? null : change.getId();
        return renderChange(change, version, changeOrder, topChangeId, "").getStatements();
    }

    /**
     * Renders a changeset in order and flattens the statements (preview path).
     */
    public List<MigrationStatement> renderAll(List<DbChangeModel> changeset, String version) {
        List<MigrationStatement> statements = new ArrayList<>();
        if (changeset == null) {
            return statements;
        }
        for (int i = 0; i < changeset.size(); i++) {
            statements.addAll(render(changeset.get(i), version, i));
        }
        return statements;
    }

    private RenderOutcome renderChange(DbChangeModel change, String version, int changeOrder,
                                       String topChangeId, String path) {
        if (change == null) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_STATEMENT)
                    .param(ARG_CHANGE_ID, null)
                    .param(ARG_CHANGE_TYPE, null)
                    .param(ARG_STATEMENT_KIND, "NONE")
                    .param(ARG_DETAIL, "change is null");
        }
        String changeType = change.getType();
        IMigrationChangeHandler handler = handlers.require(changeType, version, changeOrder, change.getId());
        if (!handler.getChangeModelClass().isInstance(change)) {
            throw new NopException(ERR_DB_MIGRATION_HANDLER_CLASS_MISMATCH)
                    .param(ARG_CHANGE_TYPE, changeType)
                    .param(ARG_EXPECTED, handler.getChangeModelClass().getName())
                    .param(ARG_ACTUAL, change.getClass().getName());
        }

        String childPath = path.isEmpty() ? changeType : path + "/" + changeType;
        MigrationRenderContext context = new MigrationRenderContext(migrationContext, dialect, version,
                topChangeId, changeOrder, childPath,
                nested -> renderChange(nested, version, changeOrder, topChangeId, childPath));
        handler.validate(change, context);
        RenderOutcome outcome = handler.render(change, context);
        validateOutcome(outcome, change, handler, version);
        return outcome;
    }

    private void validateOutcome(RenderOutcome outcome, DbChangeModel change,
                                 IMigrationChangeHandler handler, String version) {
        if (outcome == null || outcome.getStatements() == null) {
            throw invalidStatement(change, handler, "NONE", "the handler returned no outcome");
        }
        if (outcome.getStatements().isEmpty()) {
            if (!outcome.isDialectFiltered()) {
                throw new NopException(ERR_DB_MIGRATION_EMPTY_STATEMENT)
                        .param(ARG_CHANGE_ID, change.getId())
                        .param(ARG_CHANGE_TYPE, change.getType());
            }
            return;
        }
        for (MigrationStatement statement : outcome.getStatements()) {
            validateStatement(statement, change, handler);
        }
        validateStatementBoundaries(outcome.getStatements(), change, version);
    }

    /**
     * The shared statement boundary seam (plan D13, design 04 §8.4): every {@code sql}
     * escape hatch payload is checked for transaction / connection state control
     * statements here, so the preview and the execution path reject the same statement with
     * the same typed error. {@code statementIndex} is the index in the flattened, execution
     * ordered statement sequence of the change: a multi-statement payload counts every
     * statement the execution side would run.
     */
    private void validateStatementBoundaries(List<MigrationStatement> statements,
                                             DbChangeModel change, String version) {
        int index = 0;
        for (MigrationStatement statement : statements) {
            if (statement.getKind() == MigrationStatementKind.ESCAPE_HATCH) {
                EscapeHatchStatement escape = (EscapeHatchStatement) statement;
                index += MigrationStatementValidator.validateEscapeHatch(escape, version,
                        change.getId(), index);
            } else if (statement.getKind() == MigrationStatementKind.SQL_FILE) {
                index += MigrationStatementValidator.validateSqlFile((SqlFileStatement) statement,
                        version, change.getId(), index);
            } else {
                index++;
            }
        }
    }

    private void validateStatement(MigrationStatement statement, DbChangeModel change,
                                   IMigrationChangeHandler handler) {
        if (statement == null) {
            throw invalidStatement(change, handler, "NONE", "the statement list contains null");
        }
        switch (statement.getKind()) {
            case DDL: {
                DdlStatement ddl = (DdlStatement) statement;
                requireSql(change, handler, ddl.getSql(), "DDL");
                requireNonNull(change, handler, "DDL", "ddlKind", ddl.getDdlKind());
                requireNonNull(change, handler, "DDL", "input", ddl.getInput());
                requireNonBlank(change, handler, "DDL", "changeId", ddl.getChangeId());
                break;
            }
            case DML: {
                DmlStatement dml = (DmlStatement) statement;
                requireSql(change, handler, dml.getSql(), "DML");
                requireNonBlank(change, handler, "DML", "changeId", dml.getChangeId());
                break;
            }
            case EQL: {
                EqlStatement eql = (EqlStatement) statement;
                requireSql(change, handler, eql.getSql(), "EQL");
                break;
            }
            case LOAD_DATA: {
                io.nop.db.migration.api.LoadDataStatement load = (io.nop.db.migration.api.LoadDataStatement) statement;
                requireNonBlank(change, handler, "LOAD_DATA", "changeId", load.getChangeId());
                requireNonNull(change, handler, "LOAD_DATA", "change", load.getChange());
                if (!load.isDryRunSkip()) {
                    requireNonBlank(change, handler, "LOAD_DATA", "resourcePath", load.getResourcePath());
                    requireNonNull(change, handler, "LOAD_DATA", "fingerprint", load.getFingerprint());
                }
                break;
            }
            case SQL_FILE: {
                SqlFileStatement file = (SqlFileStatement) statement;
                requireNonNull(change, handler, "SQL_FILE", "input", file.getInput());
                requireNonBlank(change, handler, "SQL_FILE", "changeId", file.getChangeId());
                requireNonBlank(change, handler, "SQL_FILE", "resourcePath", file.getResourcePath());
                requireNonBlank(change, handler, "SQL_FILE", "sql", file.getSql());
                requireNonBlank(change, handler, "SQL_FILE", "sourceLocation", file.getSourceLocation());
                requireNonNull(change, handler, "SQL_FILE", "fingerprint", file.getFingerprint());
                if (file.getLine() < 1) {
                    throw invalidStatement(change, handler, "SQL_FILE", "line must be positive");
                }
                if (file.getStatementCount() < 1 || file.getStatementIndex() < 0
                        || file.getStatementIndex() >= file.getStatementCount()) {
                    throw invalidStatement(change, handler, "SQL_FILE", "statement index is out of range");
                }
                break;
            }
            case ESCAPE_HATCH: {
                EscapeHatchStatement escape = (EscapeHatchStatement) statement;
                requireNonNull(change, handler, "ESCAPE_HATCH", "source", escape.getSource());
                if (escape.getSource() == EscapeHatchSource.SQL) {
                    requireSql(change, handler, escape.getPayload(), "ESCAPE_HATCH");
                } else {
                    requireNonNull(change, handler, "ESCAPE_HATCH", "input", escape.getInput());
                }
                break;
            }
            default:
                throw invalidStatement(change, handler, String.valueOf(statement.getKind()),
                        "unknown statement kind");
        }
    }

    private static void requireSql(DbChangeModel change, IMigrationChangeHandler handler,
                                   String sql, String kind) {
        requireNonBlank(change, handler, kind, "sql", sql);
    }

    private static void requireNonBlank(DbChangeModel change, IMigrationChangeHandler handler,
                                        String kind, String field, String value) {
        if (StringHelper.isBlank(value)) {
            throw invalidStatement(change, handler, kind, field + " is blank");
        }
    }

    private static void requireNonNull(DbChangeModel change, IMigrationChangeHandler handler,
                                       String kind, String field, Object value) {
        if (value == null) {
            throw invalidStatement(change, handler, kind, field + " is null");
        }
    }

    private static NopException invalidStatement(DbChangeModel change, IMigrationChangeHandler handler,
                                                 String statementKind, String detail) {
        return new NopException(ERR_DB_MIGRATION_INVALID_STATEMENT)
                .param(ARG_CHANGE_ID, change == null ? null : change.getId())
                .param(ARG_CHANGE_TYPE, change == null ? null : change.getType())
                .param(ARG_STATEMENT_KIND, statementKind)
                .param(ARG_DETAIL, detail + " (handler " + handler.getClass().getName() + ")");
    }
}
