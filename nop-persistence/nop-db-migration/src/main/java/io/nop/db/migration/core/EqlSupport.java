/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.orm.eql.ast.EqlASTVisitor;
import io.nop.orm.eql.ast.SqlParameterMarker;
import io.nop.orm.eql.ast.SqlProgram;
import io.nop.orm.eql.ast.SqlStatement;
import io.nop.orm.eql.ast.SqlStatementKind;
import io.nop.orm.eql.parse.EqlASTParser;
import io.nop.orm.eql.parse.EqlExprASTParser;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;

/**
 * Syntax-level EQL validation shared by the model validator and the change
 * handlers: parse, statement count and statement kind.
 *
 * <p>This is not the EQL data plane: entity/column resolution, predicate
 * compilation and dialect SQL generation belong to WI18. It only guarantees
 * that a model never carries EQL that is not exactly one statement of the
 * allowed kind (DML for {@code eql}, a SELECT for view bodies, a boolean
 * expression for {@code <where>}).</p>
 */
public final class EqlSupport {
    private EqlSupport() {
    }

    public static SqlProgram parseProgram(String text, String changeId) {
        if (text == null || text.trim().isEmpty()) {
            throw invalid(changeId, "empty EQL body", text);
        }
        try {
            return new EqlASTParser().parseFromText(null, text);
        } catch (NopException e) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_EQL, text)
                    .param("detail", "EQL parse failed: " + e.getMessage());
        }
    }

    /**
     * The text is exactly one DML statement (INSERT / UPSERT / UPDATE / DELETE).
     */
    public static void requireSingleDml(String text, String changeId) {
        SqlStatement statement = requireSingleStatement(text, changeId);
        SqlStatementKind kind = statement.getStatementKind();
        boolean allowed = kind == SqlStatementKind.INSERT || kind == SqlStatementKind.UPSERT
                || kind == SqlStatementKind.UPDATE || kind == SqlStatementKind.DELETE;
        if (!allowed) {
            throw invalid(changeId, "statement kind " + kind + " is not allowed here"
                    + " (expected INSERT/UPSERT/UPDATE/DELETE)", text);
        }
    }

    /**
     * The text is exactly one SELECT statement.
     */
    public static void requireSingleSelect(String text, String changeId) {
        SqlStatement statement = requireSingleStatement(text, changeId);
        if (statement.getStatementKind() != SqlStatementKind.SELECT) {
            throw invalid(changeId, "statement kind " + statement.getStatementKind()
                    + " is not allowed here (expected SELECT)", text);
        }
    }

    /**
     * The text is a boolean EQL expression (a legal {@code <where>} predicate).
     */
    public static void requireBooleanExpr(String text, String changeId) {
        if (text == null || text.trim().isEmpty()) {
            throw invalid(changeId, "empty EQL predicate", text);
        }
        try {
            new EqlExprASTParser().parseFromText(null, text);
        } catch (NopException e) {
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_EQL, text)
                    .param("detail", "EQL predicate parse failed: " + e.getMessage());
        }
    }

    /**
     * The EQL text must not contain runtime parameter markers ({@code ?}). Callers that
     * have no parameter values (the read-only {@code eqlCheck} in this version) reject
     * them at model/plan time instead of failing while binding.
     */
    public static void requireNoParameters(String text, String changeId) {
        SqlProgram program = parseProgram(text, changeId);
        final boolean[] found = {false};
        new EqlASTVisitor() {
            @Override
            public void visitSqlParameterMarker(SqlParameterMarker node) {
                found[0] = true;
            }
        }.visit(program);
        if (found[0]) {
            throw invalid(changeId, "runtime parameters are not supported here", text);
        }
    }

    public static NopException invalid(String changeId, String detail, String eql) {
        return new NopException(ERR_DB_MIGRATION_INVALID_EQL)
                .param(ARG_CHANGE_ID, changeId)
                .param("detail", detail)
                .param(ARG_EQL, eql);
    }

    private static SqlStatement requireSingleStatement(String text, String changeId) {
        SqlProgram program = parseProgram(text, changeId);
        if (program.getStatements().size() != 1) {
            throw invalid(changeId, "exactly one statement is required, found "
                    + program.getStatements().size(), text);
        }
        return program.getStatements().get(0);
    }
}
