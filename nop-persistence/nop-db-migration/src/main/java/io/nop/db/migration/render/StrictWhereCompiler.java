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
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.api.MigrationRenderContext;
import io.nop.db.migration.core.EqlSupport;
import io.nop.db.migration.core.MigrationContext;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.eql.ICompiledSql;
import io.nop.orm.eql.ast.EqlASTVisitor;
import io.nop.orm.eql.parse.EqlExprASTParser;
import io.nop.orm.eql.sql.AstToEqlGenerator;
import io.nop.orm.eql.ast.SqlAllProjection;
import io.nop.orm.eql.ast.SqlAlias;
import io.nop.orm.eql.ast.SqlAndExpr;
import io.nop.orm.eql.ast.SqlOrExpr;
import io.nop.orm.eql.ast.SqlFrom;
import io.nop.orm.eql.ast.SqlQualifiedName;
import io.nop.orm.eql.ast.SqlSingleTableSource;
import io.nop.orm.eql.ast.SqlTableName;
import io.nop.orm.eql.ast.SqlWhere;
import io.nop.orm.eql.param.ISqlParamBuilder;
import io.nop.orm.eql.IEqlAstTransformer;
import io.nop.orm.eql.ast.SqlBetweenExpr;
import io.nop.orm.eql.ast.SqlBinaryExpr;
import io.nop.orm.eql.ast.SqlCaseExpr;
import io.nop.orm.eql.ast.SqlCaseWhenItem;
import io.nop.orm.eql.ast.SqlCastExpr;
import io.nop.orm.eql.ast.SqlColumnName;
import io.nop.orm.eql.ast.SqlCompareWithQueryExpr;
import io.nop.orm.eql.ast.SqlExpr;
import io.nop.orm.eql.ast.SqlInQueryExpr;
import io.nop.orm.eql.ast.SqlInValuesExpr;
import io.nop.orm.eql.ast.SqlIsNullExpr;
import io.nop.orm.eql.ast.SqlLikeExpr;
import io.nop.orm.eql.ast.SqlLiteral;
import io.nop.orm.eql.ast.SqlNotExpr;
import io.nop.orm.eql.ast.SqlNullLiteral;
import io.nop.orm.eql.ast.SqlParameterMarker;
import io.nop.orm.eql.ast.SqlProgram;
import io.nop.orm.eql.ast.SqlQuerySelect;
import io.nop.orm.eql.ast.SqlRegularFunction;
import io.nop.orm.eql.ast.SqlSelect;
import io.nop.orm.eql.ast.SqlSelectWithCte;
import io.nop.orm.eql.ast.SqlStatement;
import io.nop.orm.model.IEntityModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_EQL;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;

/**
 * Compiler of the STRICT {@code <where>} EQL predicate of {@code updateData} /
 * {@code deleteData} (WI18 Phase 2 / D2).
 *
 * <p>The predicate is authored against ORM property names (design 02 §4.2). It is
 * validated at the shared {@link EqlSupport} seam, resolved and compiled to dialect SQL
 * by the platform EQL compiler only ({@code IOrmSessionFactory#compileSql} with the
 * official {@link IEqlAstTransformer} hook converting the predicate's literals into
 * bound {@code ?} parameters - design 02 §五: values are bound, never concatenated).
 * A synthetic {@code select} over the entity mapped to the change's {@code tableName}
 * drives the compilation; only the generated WHERE fragment and the ordered parameter
 * values are consumed by the caller, so the rendered {@code DmlStatement} keeps its
 * literal SET rendering (D2) while the predicate is compiled, not concatenated.</p>
 *
 * <p>Without an ORM runtime the compilation can not resolve entities, so the render
 * (plan) phase fails with the same typed error as {@code eqlCheck} and the {@code eql}
 * change (D4): never a fallback to raw SQL, never a deferred execution-time failure,
 * never a silent degradation to a full-table operation.</p>
 */
final class StrictWhereCompiler {
    private StrictWhereCompiler() {
    }

    /**
     * The compiled WHERE fragment (dialect SQL with {@code ?} markers) and its ordered
     * binding values.
     */
    record CompiledWhere(String sql, List<Object> params) {
    }

    static CompiledWhere compile(MigrationRenderContext context, DbChangeModel change,
                                 String tableName, String where) {
        String changeId = change.getId();
        MigrationContext migrationContext = context.getMigrationContext();
        IOrmTemplate ormTemplate = migrationContext == null ? null : migrationContext.getOrmTemplate();
        if (ormTemplate == null) {
            // D4: plan-time typed rejection, the eqlCheck / eql-change precedent - there is
            // no raw SQL fallback and no deferred execution-time failure
            throw new NopException(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, migrationContext == null ? null : migrationContext.getQuerySpace())
                    .param(ARG_CHANGE_ID, changeId);
        }

        IEntityModel entityModel = ormTemplate.getOrmModel().getEntityModelByTableName(tableName);
        if (entityModel == null) {
            throw EqlSupport.invalid(changeId,
                    "no ORM entity is mapped to table '" + tableName + "': the STRICT <where>"
                            + " predicate is resolved as entity property names against the ORM model",
                    where);
        }

        // the same syntax seam as the model validator: a boolean expression without
        // runtime parameter markers, before any compilation
        EqlSupport.requireBooleanExpr(where, changeId);

        // the EQL statement grammar requires alias-qualified property references while the
        // expression grammar accepts bare property names: parse the predicate as an
        // expression, reject runtime parameter markers on it, qualify bare property names
        // with the synthetic alias, and rebuild the statement text with the platform echo
        // generator - no second SQL generation path
        String eql = syntheticSelectEql(entityModel.getName(), tableName, where, changeId);
        LiteralBinder binder = new LiteralBinder(changeId, where);
        ICompiledSql compiled;
        try {
            compiled = ormTemplate.getSessionFactory().compileSql("migrationPredicate:" + changeId,
                    eql, true, binder, false, false, false);
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_INVALID_EQL.getErrorCode().equals(e.getErrorCode())) {
                throw e;
            }
            throw new NopException(ERR_DB_MIGRATION_INVALID_EQL, e)
                    .param(ARG_CHANGE_ID, changeId)
                    .param(ARG_EQL, where)
                    .param("detail", "EQL predicate entity/column resolution failed: " + e.getMessage());
        }

        String fragment = extractWhereFragment(compiled.getSql().getText());
        if (StringHelper.isBlank(fragment)) {
            throw EqlSupport.invalid(changeId,
                    "the compiled predicate produced no WHERE fragment", where);
        }
        return new CompiledWhere(fragment, compiled.buildParams(Collections.emptyList()));
    }

    /**
     * Builds the synthetic {@code select} statement text that drives the platform
     * compiler. The predicate is parsed as an EQL <em>expression</em> (the same
     * {@code EqlExprASTParser} as {@code EqlSupport.requireBooleanExpr}), bare property
     * references are qualified with the synthetic alias (the physical table name, so the
     * generated predicate stays unqualified-safe inside an UPDATE/DELETE over the same
     * table), and the statement text is echoed by the platform EQL echo generator.
     */
    /**
     * The expression-level counterpart of {@code EqlSupport.requireNoParameters}: a
     * {@code <where>} predicate is an expression, not a statement program, so the runtime
     * parameter markers are rejected on the parsed expression itself.
     */
    private static void rejectParameterMarkers(SqlExpr expr, String where, String changeId) {
        final boolean[] found = {false};
        new EqlASTVisitor() {
            @Override
            public void visitSqlParameterMarker(SqlParameterMarker node) {
                found[0] = true;
            }
        }.visit(expr);
        if (found[0]) {
            throw EqlSupport.invalid(changeId, "runtime parameters are not supported here", where);
        }
    }

    private static String syntheticSelectEql(String entityName, String tableName, String where,
                                             String changeId) {
        SqlExpr predicate = new EqlExprASTParser().parseFromText(null, where);
        rejectParameterMarkers(predicate, where, changeId);
        qualifyBareNames(predicate, tableName, where, changeId);

        SqlQualifiedName alias = new SqlQualifiedName();
        alias.setName(tableName);

        SqlAllProjection projection = new SqlAllProjection();
        projection.setOwner(alias);

        SqlTableName table = new SqlTableName();
        table.setName(entityName);
        SqlAlias tableAlias = new SqlAlias();
        tableAlias.setAlias(tableName);
        SqlSingleTableSource source = new SqlSingleTableSource();
        source.setTableName(table);
        source.setAlias(tableAlias);
        SqlFrom from = new SqlFrom();
        from.setTableSources(List.of(source));

        SqlWhere whereNode = new SqlWhere();
        whereNode.setExpr(predicate);
        SqlQuerySelect query = new SqlQuerySelect();
        query.setProjections(List.of(projection));
        query.setFrom(from);
        query.setWhere(whereNode);

        SqlSelectWithCte select = new SqlSelectWithCte();
        select.setSelect(query);
        SqlProgram program = new SqlProgram();
        program.setStatements(List.of(select));

        AstToEqlGenerator echo = new AstToEqlGenerator();
        echo.visit(program);
        return echo.getSql().end().getText();
    }

    /**
     * Qualifies every bare property reference with the synthetic alias. A property name
     * that is already qualified keeps its owner; the compiler resolves the property
     * against the ORM model and any unknown name is a typed compilation failure.
     */
    private static void qualifyBareNames(SqlExpr expr, String tableName, String where,
                                         String changeId) {
        if (expr instanceof SqlColumnName) {
            SqlColumnName column = (SqlColumnName) expr;
            if (column.getOwner() == null) {
                SqlQualifiedName owner = new SqlQualifiedName();
                owner.setName(tableName);
                column.setOwner(owner);
            }
            return;
        }
        for (SqlExpr child : LiteralBinder.children(expr)) {
            qualifyBareNames(child, tableName, where, changeId);
        }
    }

    /**
     * Extracts the generated predicate: the first top-level {@code where} keyword outside
     * any quoted region. The synthetic select has no WHERE-bearing construct before the
     * predicate itself, so the first match is the predicate; anything ambiguous fails the
     * compilation instead of being guessed.
     */
    private static String extractWhereFragment(String sql) {        int index = topWhereIndex(sql);
        return index < 0 ? null : sql.substring(index + "where".length()).trim();
    }

    private static int topWhereIndex(String sql) {
        char quote = 0;
        int length = sql.length();
        for (int i = 0; i < length; i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    if (quote == '\'' && i + 1 < length && sql.charAt(i + 1) == '\'') {
                        i++; // an escaped single quote stays inside the literal
                        continue;
                    }
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
                continue;
            }
            if ((c == 'w' || c == 'W') && (i == 0 || isWordBoundary(sql.charAt(i - 1)))
                    && matchesWhere(sql, i) && (i + 5 >= length || isWordBoundary(sql.charAt(i + 5)))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matchesWhere(String sql, int start) {
        return (sql.charAt(start + 1) == 'h' || sql.charAt(start + 1) == 'H')
                && (sql.charAt(start + 2) == 'e' || sql.charAt(start + 2) == 'E')
                && (sql.charAt(start + 3) == 'r' || sql.charAt(start + 3) == 'R')
                && (sql.charAt(start + 4) == 'e' || sql.charAt(start + 4) == 'E');
    }

    private static boolean isWordBoundary(char c) {
        return !Character.isJavaIdentifierPart(c);
    }

    /**
     * The official compile hook ({@code IEqlAstTransformer}) that turns the predicate's
     * literals into bound {@code ?} parameters: the values travel in the statement's
     * parameter list, never concatenated into the SQL text (design 02 §五). Unsupported
     * expression shapes keep their literals only when none is present; a literal that
     * can not be bound is a typed failure, never a silent concatenation.
     */
    private static final class LiteralBinder implements IEqlAstTransformer {
        private final String changeId;
        private final String where;
        private final List<Object> values = new ArrayList<>();

        LiteralBinder(String changeId, String where) {
            this.changeId = changeId;
            this.where = where;
        }

        @Override
        public void transformBeforeAnalyze(SqlProgram ast, String name, String sql,
                                           io.nop.orm.eql.compile.ISqlCompileContext context) {
            SqlStatement statement = ast.getStatements().get(0);
            SqlSelect select = statement instanceof SqlSelectWithCte
                    ? ((SqlSelectWithCte) statement).getSelect()
                    : (statement instanceof SqlSelect ? (SqlSelect) statement : null);
            if (!(select instanceof SqlQuerySelect querySelect) || querySelect.getWhere() == null
                    || querySelect.getWhere().getExpr() == null) {
                throw unbindable("statement kind " + statement.getStatementKind()
                        + " is not the synthetic select");
            }
            SqlExpr bound = bind(querySelect.getWhere().getExpr());
            if (containsLiteral(bound)) {
                throw unbindable("the predicate contains a literal that can not be bound");
            }
            querySelect.getWhere().setExpr(bound);
        }

        @Override
        public void transformAfterAnalyze(SqlProgram ast, String name, String sql,
                                          io.nop.orm.eql.compile.ISqlCompileContext context) {
            // no post-analysis rewrite
        }

        private NopException unbindable(String detail) {
            return EqlSupport.invalid(changeId,
                    "STRICT <where> literal binding failed: " + detail, where);
        }

        private SqlExpr bind(SqlExpr expr) {
            if (expr instanceof SqlLiteral) {
                if (expr instanceof SqlNullLiteral) {
                    return expr; // NULL keeps its inline semantics
                }
                Object value = ((SqlLiteral) expr).getLiteralValue();
                SqlParameterMarker marker = new SqlParameterMarker();
                marker.setSqlParamBuilder(new ConstantParamBuilder(value));
                values.add(value);
                return marker;
            }
            if (expr instanceof SqlBinaryExpr) {
                SqlBinaryExpr binary = (SqlBinaryExpr) expr;
                binary.setLeft(bind(binary.getLeft()));
                binary.setRight(bind(binary.getRight()));
                return binary;
            }
            if (expr instanceof SqlAndExpr) {
                SqlAndExpr andExpr = (SqlAndExpr) expr;
                andExpr.setLeft(bind(andExpr.getLeft()));
                andExpr.setRight(bind(andExpr.getRight()));
                return andExpr;
            }
            if (expr instanceof SqlOrExpr) {
                SqlOrExpr orExpr = (SqlOrExpr) expr;
                orExpr.setLeft(bind(orExpr.getLeft()));
                orExpr.setRight(bind(orExpr.getRight()));
                return orExpr;
            }
            if (expr instanceof SqlNotExpr) {
                SqlNotExpr notExpr = (SqlNotExpr) expr;
                notExpr.setExpr(bind(notExpr.getExpr()));
                return notExpr;
            }
            if (expr instanceof SqlIsNullExpr) {
                SqlIsNullExpr isNull = (SqlIsNullExpr) expr;
                isNull.setExpr(bind(isNull.getExpr()));
                return isNull;
            }
            if (expr instanceof SqlInValuesExpr) {
                SqlInValuesExpr inValues = (SqlInValuesExpr) expr;
                inValues.setExpr(bind(inValues.getExpr()));
                inValues.setValues(bindAll(inValues.getValues()));
                return inValues;
            }
            if (expr instanceof SqlBetweenExpr) {
                SqlBetweenExpr between = (SqlBetweenExpr) expr;
                between.setTest(bind(between.getTest()));
                between.setBegin(bind(between.getBegin()));
                between.setEnd(bind(between.getEnd()));
                return between;
            }
            if (expr instanceof SqlLikeExpr) {
                SqlLikeExpr like = (SqlLikeExpr) expr;
                like.setExpr(bind(like.getExpr()));
                like.setValue(bind(like.getValue()));
                if (like.getEscape() != null) {
                    like.setEscape(bind(like.getEscape()));
                }
                return like;
            }
            if (expr instanceof SqlCompareWithQueryExpr) {
                SqlCompareWithQueryExpr compare = (SqlCompareWithQueryExpr) expr;
                compare.setExpr(bind(compare.getExpr()));
                return compare;
            }
            if (expr instanceof SqlInQueryExpr) {
                SqlInQueryExpr inQuery = (SqlInQueryExpr) expr;
                inQuery.setExpr(bind(inQuery.getExpr()));
                return inQuery;
            }
            if (expr instanceof SqlCaseExpr) {
                SqlCaseExpr caseExpr = (SqlCaseExpr) expr;
                if (caseExpr.getTest() != null) {
                    caseExpr.setTest(bind(caseExpr.getTest()));
                }
                for (SqlCaseWhenItem item : caseExpr.getCaseWhens()) {
                    item.setWhen(bind(item.getWhen()));
                    item.setThen(bind(item.getThen()));
                }
                if (caseExpr.getElseExpr() != null) {
                    caseExpr.setElseExpr(bind(caseExpr.getElseExpr()));
                }
                return caseExpr;
            }
            if (expr instanceof SqlRegularFunction) {
                SqlRegularFunction function = (SqlRegularFunction) expr;
                if (function.getArgs() != null) {
                    function.setArgs(bindAll(function.getArgs()));
                }
                return function;
            }
            if (expr instanceof SqlCastExpr) {
                SqlCastExpr cast = (SqlCastExpr) expr;
                cast.setExpr(bind(cast.getExpr()));
                return cast;
            }
            return expr; // SqlColumnName / markers / subquery roots: nothing to bind here
        }

        private List<SqlExpr> bindAll(List<SqlExpr> exprs) {
            List<SqlExpr> bound = new ArrayList<>(exprs.size());
            for (SqlExpr expr : exprs) {
                bound.add(bind(expr));
            }
            return bound;
        }

        private boolean containsLiteral(SqlExpr expr) {
            if (expr instanceof SqlLiteral && !(expr instanceof SqlNullLiteral)) {
                return true;
            }
            for (SqlExpr child : LiteralBinder.children(expr)) {
                if (containsLiteral(child)) {
                    return true;
                }
            }
            return false;
        }

        private static List<SqlExpr> children(SqlExpr expr) {
            List<SqlExpr> children = new ArrayList<>(2);
            if (expr instanceof SqlBinaryExpr) {
                children.add(((SqlBinaryExpr) expr).getLeft());
                children.add(((SqlBinaryExpr) expr).getRight());
            } else if (expr instanceof SqlAndExpr) {
                children.add(((SqlAndExpr) expr).getLeft());
                children.add(((SqlAndExpr) expr).getRight());
            } else if (expr instanceof SqlOrExpr) {
                children.add(((SqlOrExpr) expr).getLeft());
                children.add(((SqlOrExpr) expr).getRight());
            } else if (expr instanceof SqlNotExpr) {
                children.add(((SqlNotExpr) expr).getExpr());
            } else if (expr instanceof SqlIsNullExpr) {
                children.add(((SqlIsNullExpr) expr).getExpr());
            } else if (expr instanceof SqlInValuesExpr) {
                children.addAll(((SqlInValuesExpr) expr).getValues());
            } else if (expr instanceof SqlBetweenExpr) {
                children.add(((SqlBetweenExpr) expr).getTest());
                children.add(((SqlBetweenExpr) expr).getBegin());
                children.add(((SqlBetweenExpr) expr).getEnd());
            } else if (expr instanceof SqlLikeExpr) {
                children.add(((SqlLikeExpr) expr).getExpr());
                children.add(((SqlLikeExpr) expr).getValue());
            } else if (expr instanceof SqlCompareWithQueryExpr) {
                children.add(((SqlCompareWithQueryExpr) expr).getExpr());
            } else if (expr instanceof SqlInQueryExpr) {
                children.add(((SqlInQueryExpr) expr).getExpr());
            } else if (expr instanceof SqlCaseExpr) {
                children.add(((SqlCaseExpr) expr).getTest());
                for (SqlCaseWhenItem item : ((SqlCaseExpr) expr).getCaseWhens()) {
                    children.add(item.getWhen());
                    children.add(item.getThen());
                }
                children.add(((SqlCaseExpr) expr).getElseExpr());
            } else if (expr instanceof SqlRegularFunction) {
                children.addAll(((SqlRegularFunction) expr).getArgs());
            } else if (expr instanceof SqlCastExpr) {
                children.add(((SqlCastExpr) expr).getExpr());
            }
            return children;
        }
    }

    /**
     * A compile-time constant binding: the value is known at plan time, so the compiled
     * statement's parameter list materializes without any runtime input.
     */
    private record ConstantParamBuilder(Object value) implements ISqlParamBuilder {
        @Override
        public void buildParams(List<Object> input, List<Object> params) {
            params.add(value);
        }
    }
}
