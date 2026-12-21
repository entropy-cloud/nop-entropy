/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.sql.compile;

import io.nop.orm.eql.ast.SqlAggregateFunction;
import io.nop.orm.eql.ast.SqlAndExpr;
import io.nop.orm.eql.ast.SqlBetweenExpr;
import io.nop.orm.eql.ast.SqlBinaryExpr;
import io.nop.orm.eql.ast.SqlBooleanLiteral;
import io.nop.orm.eql.ast.SqlColumnName;
import io.nop.orm.eql.ast.SqlExpr;
import io.nop.orm.eql.ast.SqlInValuesExpr;
import io.nop.orm.eql.ast.SqlIsNullExpr;
import io.nop.orm.eql.ast.SqlNotExpr;
import io.nop.orm.eql.ast.SqlNullLiteral;
import io.nop.orm.eql.ast.SqlNumberLiteral;
import io.nop.orm.eql.ast.SqlOrExpr;
import io.nop.orm.eql.ast.SqlStringLiteral;
import io.nop.orm.eql.ast.SqlUnaryExpr;
import io.nop.orm.eql.enums.SqlOperator;

import java.util.List;
import java.util.function.Function;

/**
 * WI17: prints the WI9 scalar-expression subset from an EQL AST into an XLang
 * (xpl-fn) expression text for the compiled model's inline map/filter bodies.
 *
 * <p><b>Null-semantics pinning</b> — XLang's native operators diverge from the WI9
 * evaluator on nulls (comparison with null yields false, arithmetic yields NaN, NOT
 * yields true, AND with a null and a true side yields null). Every binary/unary form
 * below therefore emits an explicit three-valued guard so the compiled body is
 * semantically EQUAL to the WI9 evaluator — verified by the equivalence pin test
 * (same record matrix through both engines: null propagation, double division,
 * three-valued logic). XLang division is already double division (5/2 → 2.5), matching
 * the WI9 rule.
 *
 * <p>Anything outside the scalar subset (subqueries, CASE, CAST, window expressions,
 * regular function calls, ...) fails fast with the stream-side invalid-arg code — the
 * EQL-side unsupported-eval-expr code is never surfaced (same contract as WI9).
 */
public final class SqlScalarXplPrinter {

    /**
     * Resolves a column reference to its xpl text, e.g. {@code event['amount']} for the
     * single-input form or {@code event.left['id']} / {@code event.right['id']} after a
     * join. Returning null means the reference cannot be resolved (fail fast).
     */
    public interface ColumnResolver {
        String ref(SqlColumnName col);
    }

    /**
     * Receives every aggregate function node encountered (projection scan); its result
     * replaces the node when non-null (the aggregate-over-row reference, e.g.
     * {@code event[1]}).
     */
    public interface AggregateRef {
        String ref(SqlAggregateFunction agg);
    }

    private final ColumnResolver columns;
    private final AggregateRef aggregates;

    public SqlScalarXplPrinter(ColumnResolver columns, AggregateRef aggregates) {
        this.columns = columns;
        this.aggregates = aggregates;
    }

    /**
     * Prints {@code expr} as an XLang expression; fails fast outside the scalar subset.
     */
    public String print(SqlExpr expr) {
        StringBuilder sb = new StringBuilder(64);
        printTo(expr, sb);
        return sb.toString();
    }

    /**
     * WI29: imports hoisted by CAST branches — the body assembler (projectionNode /
     * filter builders) must prepend these as xpl import statements before the body
     * (XLang 静态调用需 import 前置，SqlRowAggregateOps 先例).
     */
    private final java.util.Set<String> requiredImports = new java.util.LinkedHashSet<>();

    /** xpl import statements that must be prepended to the enclosing body. */
    public java.util.Set<String> getRequiredImports() {
        return requiredImports;
    }

    // ---- AR-4(c) fix (2026-12-01 audit): O(AST) linear codegen ----
    // Each operand is bound ONCE to a temp `let` local; the 3VL ternaries
    // reference the locals. The previous emission duplicated operand text
    // 2x-4x per level, giving exponential blow-up (15 ANDs ~ 3^14 copies,
    // multi-GB generated text + repeated subexpression evaluation).

    /** One emitted temp binding: the local's name and its defining code. */
    private record TempBinding(String name, String code) {
    }

    private final java.util.List<TempBinding> bindings = new java.util.ArrayList<>();
    private int tempCounter = 0;

    /** Binds {@code code} once to a temp local and returns the local's name. */
    private String bind(String code) {
        String name = "__e" + (tempCounter++);
        bindings.add(new TempBinding(name, code));
        return name;
    }

    /**
     * Emits the accumulated {@code let} bindings (insertion order = dependency
     * order: children bind before parents) and clears them. The body assembler
     * must place this AFTER the imports and BEFORE the return statement.
     */
    public String drainBindings() {
        if (bindings.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (TempBinding binding : bindings) {
            sb.append("let ").append(binding.name()).append(" = ")
                    .append(binding.code()).append(";\n");
        }
        bindings.clear();
        return sb.toString();
    }

    /**
     * REG-1 fix: inlines the accumulated {@code let} bindings into {@code body} and
     * returns a self-contained <em>pure expression</em> — no {@code let}/{@code import}
     * statements. Required by assembly points whose text is compiled via
     * {@code compileSimpleExpr} (keyBy keyExpr), which rejects statement-level bindings.
     * Bindings are emitted in dependency order (a binding's code only references lower
     * temp indices), so one ascending substitution pass fully expands every temp.
     * Note: three-valued guards reference each operand twice, so inlining duplicates
     * operand text per guard level — acceptable for the shallow key expressions this
     * path serves (deep WHERE/HAVING chains keep using {@link #drainBindings()}).
     */
    public String drainBindingsInline(String body) {
        if (bindings.isEmpty()) {
            return body;
        }
        List<TempBinding> codes = new java.util.ArrayList<>(bindings);
        bindings.clear();
        String out = body;
        for (int i = 0; i < codes.size(); i++) {
            TempBinding binding = codes.get(i);
            String code = binding.code();
            for (int j = 0; j < i; j++) {
                code = replaceTemp(code, codes.get(j).name(), codes.get(j).code());
            }
            codes.set(i, new TempBinding(binding.name(), code));
            out = replaceTemp(out, binding.name(), code);
        }
        return out;
    }

    /** Precompiled per-name temp patterns (names are bounded per printer lifetime). */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.regex.Pattern> TEMP_PATTERNS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static String replaceTemp(String text, String name, String code) {
        java.util.regex.Pattern pattern = TEMP_PATTERNS.computeIfAbsent(name,
                n -> java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(n) + "\\b"));
        return pattern.matcher(text).replaceAll(
                java.util.regex.Matcher.quoteReplacement("(" + code + ")"));
    }

    public void printTo(SqlExpr expr, StringBuilder sb) {
        if (expr == null) {
            throw CompileErrors.invalidArg("expression is blank");
        }
        switch (expr.getASTKind()) {
            case SqlColumnName: {
                String ref = columns.ref((SqlColumnName) expr);
                if (ref == null) {
                    throw CompileErrors.invalidArg("unresolvable column reference '"
                            + ((SqlColumnName) expr).getName() + "'");
                }
                sb.append(ref);
                break;
            }
            case SqlNumberLiteral:
                sb.append(((SqlNumberLiteral) expr).getValue());
                break;
            case SqlStringLiteral:
                sb.append(xlangString(((SqlStringLiteral) expr).getValue()));
                break;
            case SqlBooleanLiteral:
                sb.append(((SqlBooleanLiteral) expr).getValue());
                break;
            case SqlNullLiteral:
                sb.append("null");
                break;
            case SqlBinaryExpr:
                printBinary((SqlBinaryExpr) expr, sb);
                break;
            case SqlAndExpr:
                printAnd((SqlAndExpr) expr, sb);
                break;
            case SqlOrExpr:
                printOr((SqlOrExpr) expr, sb);
                break;
            case SqlNotExpr:
                printNot((SqlNotExpr) expr, sb);
                break;
            case SqlUnaryExpr: {
                SqlUnaryExpr unary = (SqlUnaryExpr) expr;
                if (unary.getOperator() != SqlOperator.MINUS) {
                    throw CompileErrors.unsupported(expr);
                }
                String operand = bind(print(unary.getExpr()));
                sb.append("(((").append(operand).append(") == null) ? null : -(")
                        .append(operand).append("))");
                break;
            }
            case SqlIsNullExpr: {
                SqlIsNullExpr isNull = (SqlIsNullExpr) expr;
                sb.append("((").append(print(isNull.getExpr())).append(") == null");
                if (isNull.getNot()) {
                    // NOT NULL: total (no third value) — mirrors the WI9 evaluator
                    sb.append(" ? false : true");
                } else {
                    sb.append(" ? true : false");
                }
                sb.append(')');
                break;
            }
            case SqlBetweenExpr:
                printBetween((SqlBetweenExpr) expr, sb);
                break;
            case SqlInValuesExpr:
                printIn((SqlInValuesExpr) expr, sb);
                break;
            case SqlAggregateFunction: {
                SqlAggregateFunction agg = (SqlAggregateFunction) expr;
                String ref = aggregates == null ? null : aggregates.ref(agg);
                if (ref == null) {
                    throw CompileErrors.invalidArg("aggregate '" + agg.getName()
                            + "' is not part of the compiled aggregate set");
                }
                sb.append(ref);
                break;
            }
            case SqlCastExpr: {
                io.nop.orm.eql.ast.SqlCastExpr cast = (io.nop.orm.eql.ast.SqlCastExpr) expr;
                String inner = print(cast.getExpr());
                // WI29: static helper call (SqlRowAggregateOps precedent — XLang 裸
                // FQN 调用不可用，import + 静态调用)；null 透传在 helper 内
                requiredImports.add(io.nop.stream.sql.eval.SqlCastHelper.class.getName());
                sb.append("SqlCastHelper.cast((").append(inner).append("), \"")
                        .append(cast.getDataType().getName()).append("\")");
                break;
            }
            case SqlCaseExpr: {
                io.nop.orm.eql.ast.SqlCaseExpr caseExpr = (io.nop.orm.eql.ast.SqlCaseExpr) expr;
                printCase(caseExpr, sb);
                break;
            }
            case SqlRegularFunction: {
                // WI30: UDF call — static helper call with import hoisting
                // (SqlCastHelper/SqlRowAggregateOps precedent: XLang 裸 FQN 不可用)
                io.nop.orm.eql.ast.SqlRegularFunction fn = (io.nop.orm.eql.ast.SqlRegularFunction) expr;
                requiredImports.add("io.nop.stream.sql.eval.StreamScalarFunctionResolver");
                sb.append("StreamScalarFunctionResolver.call('").append(fn.getName()).append("'");
                if (fn.getArgs() != null) {
                    for (io.nop.orm.eql.ast.SqlExpr arg : fn.getArgs()) {
                        sb.append(", ").append(print(arg));
                    }
                }
                sb.append(")");
                break;
            }
            default:
                throw CompileErrors.unsupported(expr);
        }
    }

    /**
     * WI29: CASE — printed as a nested ternary chain with explicit null guards
     * (three-valued semantics preserved through the generated xpl, mirroring the
     * printBinary pattern). Simple form: test equals when. Searched form: when is a
     * boolean predicate.
     */
    private void printCase(io.nop.orm.eql.ast.SqlCaseExpr expr, StringBuilder sb) {
        String elseText = expr.getElseExpr() == null ? "null" : bind(print(expr.getElseExpr()));
        String body = elseText;
        // build from the last branch backwards so each ternary nests the next
        java.util.List<io.nop.orm.eql.ast.SqlCaseWhenItem> whens = expr.getCaseWhens();
        boolean simple = expr.getTest() != null;
        String testText = simple ? bind(print(expr.getTest())) : null;
        // Objects.equals is the non-numeric fallback and the searched-form boolean
        // comparison; the import is hoisted like SqlCastHelper's
        requiredImports.add("java.util.Objects");
        for (int i = whens.size() - 1; i >= 0; i--) {
            io.nop.orm.eql.ast.SqlCaseWhenItem item = whens.get(i);
            String thenText = item.getThen() == null ? "null" : bind(print(item.getThen()));
            String whenText = bind(print(item.getWhen()));
            String cond;
            if (simple) {
                // numeric-aware equality matching the eval channel's valuesMatch:
                // number literals eval to long/double while record values may be
                // Integer; strings fall back to Objects.equals; null never matches
                // AR-13(e) fix: integral values compare as longs (no >2^53
                // double precision collision on snowflake-style ids).
                cond = "(((" + testText + ") == null || (" + whenText
                        + ") == null) ? false : ((((" + testText + ") instanceof Number) && (("
                        + whenText + ") instanceof Number)) ? (((((Number)(" + testText
                        + ")) instanceof Long) || ((Number)(" + testText
                        + ")) instanceof Integer) && (((Number)(" + whenText
                        + ")) instanceof Long || ((Number)(" + whenText
                        + ")) instanceof Integer) ? ((Number)(" + testText
                        + ")).longValue() == ((Number)(" + whenText
                        + ")).longValue() : (((Number)(" + testText
                        + ")).doubleValue() == ((Number)(" + whenText
                        + ")).doubleValue())) : Objects.equals((" + testText + "), ("
                        + whenText + "))))";
            } else {
                cond = "Objects.equals(true, (" + whenText + "))";
            }
            body = "((" + cond + ") ? (" + thenText + ") : (" + body + "))";
        }
        sb.append(body);
    }

    private void printBinary(SqlBinaryExpr expr, StringBuilder sb) {
        SqlOperator op = expr.getOperator();
        String xlang = xlangOp(op);
        if (xlang == null) {
            throw CompileErrors.unsupported(expr);
        }
        String l = bind(print(expr.getLeft()));
        String r = bind(print(expr.getRight()));
        boolean comparison = isComparison(op);
        if (comparison) {
            // three-valued comparison: any null operand → null
            sb.append("(((").append(l).append(") == null || (").append(r)
                    .append(") == null) ? null : ((").append(l).append(") ").append(xlang)
                    .append(" (").append(r).append(")))");
        } else {
            // arithmetic: null propagation (XLang would yield NaN for null+1)
            sb.append("(((").append(l).append(") == null || (").append(r)
                    .append(") == null) ? null : ((").append(l).append(") ").append(xlang)
                    .append(" (").append(r).append(")))");
        }
    }

    private void printAnd(SqlAndExpr expr, StringBuilder sb) {
        String l = bind(print(expr.getLeft()));
        // AR-5 fix (plan 2026-12-02 Phase 4): short-circuit parity with the eval
        // channel (StreamSqlExprCompiler.compileAnd). The right operand is bound
        // CONDITIONALLY — the binding's own RHS is a ternary that evaluates the
        // raw operand only when the left side is not already FALSE, so the
        // emitted xpl (statement-let AND inline forms alike) never evaluates a
        // side-effectful/throwing right operand that SQL semantics skip. When
        // skipped the binding is null; the FALSE-dominating body below never
        // consults it beyond the `== false` guard, so three-valued semantics
        // are unchanged.
        String r = bind("(" + l + ") == false ? null : (" + print(expr.getRight()) + ")");
        // three-valued AND: FALSE dominates, then null, else conjunction
        sb.append("(((").append(l).append(") == false || (").append(r)
                .append(") == false) ? false : (((").append(l).append(") == null || (")
                .append(r).append(") == null) ? null : ((").append(l).append(") && (")
                .append(r).append("))))");
    }

    private void printOr(SqlOrExpr expr, StringBuilder sb) {
        String l = bind(print(expr.getLeft()));
        // AR-5 fix: short-circuit parity with compileOr — the right operand is
        // only evaluated when the left side is not already TRUE (skipped →
        // null; the TRUE-dominating body never consults it).
        String r = bind("(" + l + ") == true ? null : (" + print(expr.getRight()) + ")");
        // three-valued OR: TRUE dominates, then null, else disjunction
        sb.append("(((").append(l).append(") == true || (").append(r)
                .append(") == true) ? true : (((").append(l).append(") == null || (")
                .append(r).append(") == null) ? null : ((").append(l).append(") || (")
                .append(r).append("))))");
    }

    private void printNot(SqlNotExpr expr, StringBuilder sb) {
        String x = bind(print(expr.getExpr()));
        sb.append("((").append(x).append(") == null ? null : !((").append(x).append(")))");
    }

    private void printBetween(SqlBetweenExpr expr, StringBuilder sb) {
        // x BETWEEN a AND b  ==  (x >= a) AND (x <= b) — composed from the three-valued
        // comparison and AND emitters, so null semantics match the WI9 evaluator.
        StringBuilder ge = new StringBuilder(64);
        printBinaryOp(expr.getTest(), SqlOperator.GE, expr.getBegin(), ge);
        StringBuilder le = new StringBuilder(64);
        printBinaryOp(expr.getTest(), SqlOperator.LE, expr.getEnd(), le);
        String and = "((" + ge + ") == false || (" + le
                + ") == false) ? false : (((" + ge + ") == null || (" + le + ") == null) ? null : ((" + ge + ") && (" + le + ")))";
        if (expr.getNot()) {
            sb.append("((").append(and).append(") == null ? null : !((").append(and).append(")))");
        } else {
            sb.append(and);
        }
    }

    private void printBinaryOp(SqlExpr left, SqlOperator op, SqlExpr right, StringBuilder sb) {
        String xlang = xlangOp(op);
        String l = bind(print(left));
        String r = bind(print(right));
        sb.append("(((").append(l).append(") == null || (").append(r)
                .append(") == null) ? null : ((").append(l).append(") ").append(xlang)
                .append(" (").append(r).append(")))");
    }

    private void printIn(SqlInValuesExpr expr, StringBuilder sb) {
        String probe = bind(print(expr.getExpr()));
        List<SqlExpr> values = expr.getValues();
        StringBuilder eqs = new StringBuilder(64);
        StringBuilder nulls = new StringBuilder(64);
        int count = values == null ? 0 : values.size();
        for (int i = 0; i < count; i++) {
            String v = bind(print(values.get(i)));
            if (i > 0) {
                eqs.append(" || ");
                nulls.append(" || ");
            }
            eqs.append("((").append(probe).append(") == (").append(v).append("))");
            nulls.append("((").append(v).append(") == null)");
        }
        sb.append("((").append(probe).append(") == null ? null : (");
        if (count == 0) {
            sb.append(expr.getNot()).append(')');
        } else {
            sb.append(eqs).append(" ? ").append(!expr.getNot()).append(" : ((")
                    .append(nulls).append(") ? null : ").append(expr.getNot()).append("))");
        }
        sb.append(')');
    }

    private static boolean isComparison(SqlOperator op) {
        switch (op) {
            case EQ:
            case NE:
            case LT:
            case LE:
            case GT:
            case GE:
                return true;
            default:
                return false;
        }
    }

    private static String xlangOp(SqlOperator op) {
        switch (op) {
            case EQ:
                return "==";
            case NE:
                return "!=";
            case LT:
                return "<";
            case LE:
                return "<=";
            case GT:
                return ">";
            case GE:
                return ">=";
            case ADD:
                return "+";
            case MINUS:
                return "-";
            case MULTIPLY:
                return "*";
            case DIVIDE:
                // XLang division is already double division (5/2 -> 2.5), matching WI9
                return "/";
            case MOD:
                return "%";
            default:
                return null;
        }
    }

    private static String xlangString(String value) {
        // XLang string literals follow Java escaping; emit double-quoted so single
        // quotes inside SQL strings need no special casing beyond the backslash.
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\')
                sb.append('\\');
            sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }
}
