package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.orm.eql.ast.SqlProgram;
import io.nop.orm.eql.ast.SqlStatement;
import io.nop.orm.eql.ast.SqlStatementKind;
import io.nop.orm.eql.parse.EqlASTParser;

import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;

/**
 * Syntax-level validation of EQL-bearing fields: statement count and statement kind.
 *
 * <p>This is not the EQL data plane: entity/column resolution against the ORM model,
 * predicate compilation and dialect SQL generation belong to the EQL execution work.
 * It only guarantees that a model never carries EQL that is not exactly one statement of
 * the allowed kind (DML for {@code eql}, a SELECT for view bodies).
 */
public final class MigrationModelValidator {
    private MigrationModelValidator() {
    }

    public static void validate(DbMigrationModel model) {
        if (model == null) {
            return;
        }
        validateChangeList(model.getChangeset());
        if (model.getRollback() != null) {
            validateChangeList(model.getRollback().getChanges());
        }
    }

    private static void validateChangeList(List<?> changes) {
        if (changes == null) {
            return;
        }
        for (Object item : changes) {
            if (!(item instanceof DbChangeModel)) {
                continue;
            }
            DbChangeModel change = (DbChangeModel) item;
            if (change instanceof EqlChange) {
                checkStatement(((EqlChange) change).getBody(), change.getId(), true);
            } else if (change instanceof CreateViewChange) {
                CreateViewChange view = (CreateViewChange) change;
                if (view.getBody() != null) {
                    checkStatement(view.getBody(), change.getId(), false);
                }
            } else if (change instanceof DbTypeFilterChange) {
                validateChangeList(((DbTypeFilterChange) change).getChanges());
            }
        }
    }

    private static void checkStatement(String text, String changeId, boolean dmlOnly) {
        if (text == null || text.trim().isEmpty()) {
            throw invalid(changeId, "empty EQL body", text);
        }

        SqlProgram program;
        try {
            program = new EqlASTParser().parseFromText(null, text);
        } catch (NopException e) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                .param(ARG_CHANGE_ID, changeId)
                .param(ARG_EQL, text)
                .param("detail", "EQL parse failed: " + e.getMessage());
        }

        if (program.getStatements().size() != 1) {
            throw invalid(changeId, "exactly one statement is required, found "
                + program.getStatements().size(), text);
        }

        SqlStatement statement = program.getStatements().get(0);
        SqlStatementKind kind = statement.getStatementKind();

        boolean allowed = dmlOnly
            ? kind == SqlStatementKind.INSERT || kind == SqlStatementKind.UPSERT
                || kind == SqlStatementKind.UPDATE || kind == SqlStatementKind.DELETE
            : kind == SqlStatementKind.SELECT;
        if (!allowed) {
            throw invalid(changeId, "statement kind " + kind + " is not allowed here"
                + (dmlOnly ? " (expected INSERT/UPSERT/UPDATE/DELETE)" : " (expected SELECT)"), text);
        }
    }

    private static NopException invalid(String changeId, String detail, String eql) {
        return new NopException(ERR_DB_MIGRATION_INVALID_EQL)
            .param(ARG_CHANGE_ID, changeId)
            .param("detail", detail)
            .param(ARG_EQL, eql);
    }
}
