/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.model.ArithOp;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ValueExpr;

import java.util.Set;

/**
 * Conservative projection field-expression parser (roadmap WI9): the pure, deterministic subset —
 * literals (number / 'string' / "string" / true / false / null), property navigation from the
 * source root ({@code $this}), declared params, unary minus, parentheses and the arithmetic
 * operators {@code + - * / %}. It reuses the canonical {@code ValueExpr} node factories of
 * {@link ConstraintModelBuilder} (the same closed AST the engine and the proof adapter consume), so
 * the projection layer introduces no second expression engine.
 *
 * <p>Anything outside the subset — function calls like {@code Now()}, unknown functions,
 * comparisons in value position, list literals, aggregates — returns {@code null}: the caller
 * classifies the field as non-pure (evaluator fails it explicitly; proof answers UNPROVABLE). The
 * identifier semantics mirror {@code ConstraintExprLowerer}: {@code $}-prefixed names and declared
 * param names become {@code Var} references, everything else is property navigation rooted at
 * {@code $this}.</p>
 */
final class ProjectionExprParser {

    private final String source;
    private final Set<String> paramNames;
    private int pos;

    private ProjectionExprParser(String source, Set<String> paramNames) {
        this.source = source;
        this.paramNames = paramNames == null ? Set.of() : paramNames;
    }

    /**
     * Parses the full source into a canonical value expression; null when the source is outside the
     * conservative subset or does not fully consume the input.
     */
    static ValueExpr parse(String source, Set<String> paramNames) {
        if (source == null || source.isEmpty())
            return null;
        ProjectionExprParser parser = new ProjectionExprParser(source, paramNames);
        ValueExpr expr = parser.parseSum();
        if (expr == null || !parser.atEnd())
            return null;
        return expr;
    }

    boolean atEnd() {
        skipWhitespace();
        return pos >= source.length();
    }

    // ----- precedence climbing: sum > term > unary > atom -----

    private ValueExpr parseSum() {
        ValueExpr left = parseTerm();
        if (left == null)
            return null;
        while (true) {
            ArithOp op = matchOp("+", ArithOp.ADD);
            if (op == null)
                op = matchOp("-", ArithOp.SUB);
            if (op == null)
                return left;
            ValueExpr right = parseTerm();
            if (right == null)
                return null;
            left = ConstraintModelBuilder.arith(op, left, right);
        }
    }

    private ValueExpr parseTerm() {
        ValueExpr left = parseUnary();
        if (left == null)
            return null;
        while (true) {
            ArithOp op = matchOp("*", ArithOp.MUL);
            if (op == null)
                op = matchOp("/", ArithOp.DIV);
            if (op == null)
                op = matchOp("%", ArithOp.MOD);
            if (op == null)
                return left;
            ValueExpr right = parseUnary();
            if (right == null)
                return null;
            left = ConstraintModelBuilder.arith(op, left, right);
        }
    }

    private ValueExpr parseUnary() {
        skipWhitespace();
        if (match("-")) {
            ValueExpr operand = parseUnary();
            if (operand == null)
                return null;
            return ConstraintModelBuilder.arith(ArithOp.SUB,
                    ConstraintModelBuilder.lit(0L), operand);
        }
        if (match("(")) {
            ValueExpr inner = parseSum();
            if (inner == null || !match(")"))
                return null;
            return inner;
        }
        return parseAtom();
    }

    private ValueExpr parseAtom() {
        skipWhitespace();
        String literal = matchQuotedLiteral();
        if (literal != null)
            return ConstraintModelBuilder.lit(literal);
        if (isNumberStart()) {
            Object number = readNumber();
            return number == null ? null : ConstraintModelBuilder.lit(number);
        }
        String dotted = matchDottedIdentifier();
        if (dotted == null)
            return null;
        if ("true".equals(dotted))
            return ConstraintModelBuilder.lit(Boolean.TRUE);
        if ("false".equals(dotted))
            return ConstraintModelBuilder.lit(Boolean.FALSE);
        if ("null".equals(dotted))
            return null;
        // a '(' after an identifier chain is a function call: outside the pure subset
        skipWhitespace();
        if (peek() == '(')
            return null;
        return buildChain(dotted);
    }

    // ----- token readers -----

    private ArithOp matchOp(String token, ArithOp op) {
        skipWhitespace();
        if (source.startsWith(token, pos)) {
            pos += token.length();
            return op;
        }
        return null;
    }

    private String matchQuotedLiteral() {
        skipWhitespace();
        char quote = peek();
        if (quote != '\'' && quote != '"')
            return null;
        pos++;
        StringBuilder sb = new StringBuilder();
        while (pos < source.length()) {
            char c = source.charAt(pos++);
            if (c == '\\' && pos < source.length()) {
                sb.append(source.charAt(pos++));
            } else if (c == quote) {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private boolean isNumberStart() {
        char c = peek();
        return c >= '0' && c <= '9';
    }

    private Object readNumber() {
        int start = pos;
        while (pos < source.length() && (Character.isDigit(source.charAt(pos))
                || source.charAt(pos) == '.')) {
            pos++;
        }
        String text = source.substring(start, pos);
        try {
            if (text.indexOf('.') >= 0)
                return Double.parseDouble(text);
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String matchDottedIdentifier() {
        skipWhitespace();
        int start = pos;
        if (!isIdentStart(peek()))
            return null;
        while (pos < source.length() && (Character.isLetterOrDigit(source.charAt(pos))
                || source.charAt(pos) == '_' || source.charAt(pos) == '$')) {
            pos++;
        }
        while (pos < source.length() && source.charAt(pos) == '.'
                && pos + 1 < source.length() && isIdentStart(source.charAt(pos + 1))) {
            pos++;
            while (pos < source.length() && (Character.isLetterOrDigit(source.charAt(pos))
                    || source.charAt(pos) == '_' || source.charAt(pos) == '$')) {
                pos++;
            }
        }
        return source.substring(start, pos);
    }

    private boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private boolean match(String token) {
        skipWhitespace();
        if (source.startsWith(token, pos)) {
            pos += token.length();
            return true;
        }
        return false;
    }

    private char peek() {
        skipWhitespace();
        return pos < source.length() ? source.charAt(pos) : '\0';
    }

    private void skipWhitespace() {
        while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) {
            pos++;
        }
    }

    /**
     * Identifier chain semantics mirroring {@code ConstraintExprLowerer}: {@code $}-prefixed and
     * declared param names become variable references, everything else navigates the source root.
     */
    private ValueExpr buildChain(String dotted) {
        String[] parts = dotted.split("\\.");
        ValueExpr base;
        if (parts[0].startsWith("$") || paramNames.contains(parts[0]))
            base = ConstraintModelBuilder.valVar(parts[0]);
        else
            base = ConstraintModelBuilder.valNav(ConstraintModelBuilder.valVar("$this"),
                    ConstraintModelBuilder.prop(parts[0]));
        for (int i = 1; i < parts.length; i++) {
            base = ConstraintModelBuilder.valNav(base, ConstraintModelBuilder.prop(parts[i]));
        }
        return base;
    }
}
