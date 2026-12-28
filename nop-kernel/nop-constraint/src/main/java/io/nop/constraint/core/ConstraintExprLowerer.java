/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Conservative lowerer for {@code <when>}/{@code <expr>} source text (the xpl-fn authoring domain).
 *
 * <p>Decision table (pinned by {@code TestConstraintExprLowering}):</p>
 * <ul>
 *   <li>Lowered to canonical nodes: boolean literals ({@code true}/{@code false}); string and
 *       number literals; the six comparison operators ({@code == != > >= < <=}) with
 *       {@code null} on either side lowering to {@code IsNull}/{@code Not(IsNull)}; boolean
 *       {@code && || !}; parenthesized boolean groups; dot-navigation chains on identifiers
 *       ({@code $this}/{@code $root}, params, let/forEach variables, derived properties, or
 *       properties of the current focus).</li>
 *   <li>Lowered to {@code OpaqueExpr} (runtime-only, proof returns UNPROVABLE): everything else —
 *       method calls ({@code a.b()}), arithmetic ({@code + - * / %}), indexing, ternary
 *       expressions, collection literals, unparseable text.</li>
 * </ul>
 *
 * <p>The lowerer is purely syntactic: it never evaluates and never compiles XLang; runtime
 * evaluation of lowered or opaque expressions is roadmap WI3.</p>
 */
public final class ConstraintExprLowerer {

    private ConstraintExprLowerer() {
    }

    /**
     * Name resolution scope for identifier chains.
     */
    public static final class Scope {
        private final Set<String> names;
        private final TypeRef thisType;

        public Scope(Set<String> names, TypeRef thisType) {
            this.names = names == null ? Set.of() : names;
            this.thisType = thisType == null ? TypeRef.DYNAMIC : thisType;
        }

        public Set<String> names() {
            return names;
        }

        public TypeRef thisType() {
            return thisType;
        }
    }

    /**
     * Lowers the source in boolean position; returns null when the source is outside the
     * conservative set (caller lowers to OpaqueExpr).
     */
    public static BoolExpr lowerBool(String source, Scope scope) {
        if (source == null)
            return null;
        Parser parser = new Parser(source, scope);
        BoolExpr expr = parser.parseBool();
        if (expr == null || !parser.atEnd())
            return null;
        return expr;
    }

    /**
     * Lowers the source in value position; returns null when the source is outside the
     * conservative set (caller lowers to OpaqueExpr).
     */
    public static ValueExpr lowerValue(String source, Scope scope) {
        if (source == null)
            return null;
        Parser parser = new Parser(source, scope);
        ValueExpr expr = parser.parseValue();
        if (expr == null || !parser.atEnd())
            return null;
        return expr;
    }

    /**
     * Conservative static type of a lowered value expression; TypeRef.DYNAMIC when unknown.
     */
    public static TypeRef inferType(ValueExpr expr, Scope scope) {
        if (expr instanceof ValueExpr.Literal) {
            Object value = ((ValueExpr.Literal) expr).value();
            if (value instanceof Boolean)
                return TypeRef.of("boolean");
            if (value instanceof String)
                return TypeRef.of("string");
            if (value instanceof Integer || value instanceof Long)
                return TypeRef.of("int");
            if (value instanceof Double || value instanceof Float)
                return TypeRef.of("double");
            return TypeRef.DYNAMIC;
        }
        if (expr instanceof ValueExpr.Var) {
            String name = ((ValueExpr.Var) expr).name();
            if ("$this".equals(name))
                return scope.thisType();
            if ("$root".equals(name))
                return TypeRef.DYNAMIC;
            return TypeRef.DYNAMIC;
        }
        if (expr instanceof ValueExpr.Derived)
            return TypeRef.DYNAMIC;
        if (expr instanceof ValueExpr.Aggregate) {
            return "count".equalsIgnoreCase(String.valueOf(((ValueExpr.Aggregate) expr).kind()))
                    ? TypeRef.of("int") : TypeRef.DYNAMIC;
        }
        return TypeRef.DYNAMIC;
    }

    /**
     * True when the type name denotes a scalar primitive on which a focus move is illegal.
     */
    public static boolean isScalarType(TypeRef type) {
        if (type == null || type.dynamic())
            return false;
        return SCALAR_TYPES.contains(type.name());
    }

    private static final Set<String> SCALAR_TYPES = Set.of("boolean", "string", "int", "long",
            "double", "float", "byte", "short", "decimal", "date", "datetime", "time");

    private static final class Parser {
        private final String source;
        private final Scope scope;
        private int pos;

        Parser(String source, Scope scope) {
            this.source = source;
            this.scope = scope;
        }

        boolean atEnd() {
            skipWhitespace();
            return pos >= source.length();
        }

        BoolExpr parseBool() {
            return parseOr();
        }

        private BoolExpr parseOr() {
            BoolExpr left = parseAnd();
            if (left == null)
                return null;
            while (true) {
                skipWhitespace();
                if (!match("||"))
                    return left;
                BoolExpr right = parseAnd();
                if (right == null)
                    return null;
                List<BoolExpr> terms = new ArrayList<>(2);
                if (left instanceof BoolExpr.Or)
                    terms.addAll(((BoolExpr.Or) left).terms());
                else
                    terms.add(left);
                if (right instanceof BoolExpr.Or)
                    terms.addAll(((BoolExpr.Or) right).terms());
                else
                    terms.add(right);
                left = ConstraintModelBuilder.or(terms);
            }
        }

        private BoolExpr parseAnd() {
            BoolExpr left = parseNot();
            if (left == null)
                return null;
            while (true) {
                skipWhitespace();
                if (!match("&&"))
                    return left;
                BoolExpr right = parseNot();
                if (right == null)
                    return null;
                List<BoolExpr> terms = new ArrayList<>(2);
                if (left instanceof BoolExpr.And)
                    terms.addAll(((BoolExpr.And) left).terms());
                else
                    terms.add(left);
                if (right instanceof BoolExpr.And)
                    terms.addAll(((BoolExpr.And) right).terms());
                else
                    terms.add(right);
                left = ConstraintModelBuilder.and(terms);
            }
        }

        private BoolExpr parseNot() {
            skipWhitespace();
            if (match("!")) {
                BoolExpr operand = parseNot();
                return operand == null ? null : ConstraintModelBuilder.not(operand);
            }
            if (match("(")) {
                BoolExpr inner = parseOr();
                if (inner == null || !match(")"))
                    return null;
                return inner;
            }
            return parseComparison();
        }

        private BoolExpr parseComparison() {
            int mark = pos;
            ValueExpr left = parseValue();
            if (left == null) {
                pos = mark;
                return null;
            }
            skipWhitespace();
            CompareOp op = matchCompareOp();
            if (op == null) {
                // bare boolean literal in boolean position
                if (left instanceof ValueExpr.Literal
                        && ((ValueExpr.Literal) left).value() instanceof Boolean) {
                    return ConstraintModelBuilder.boolLit((Boolean) ((ValueExpr.Literal) left).value());
                }
                // bare navigation in boolean position
                if (left instanceof ValueExpr.Nav) {
                    ValueExpr.Nav nav = (ValueExpr.Nav) left;
                    return ConstraintModelBuilder.boolNav(nav.target(), nav.segment());
                }
                pos = mark;
                return null;
            }
            skipWhitespace();
            if (isNullLiteral()) {
                if (op == CompareOp.EQ)
                    return ConstraintModelBuilder.isNull(left);
                if (op == CompareOp.NE)
                    return ConstraintModelBuilder.not(ConstraintModelBuilder.isNull(left));
                pos = mark;
                return null;
            }
            ValueExpr right = parseValue();
            if (right == null) {
                pos = mark;
                return null;
            }
            return ConstraintModelBuilder.compare(op, left, right);
        }

        private ValueExpr parseValue() {
            skipWhitespace();
            if (match("(")) {
                ValueExpr inner = parseValue();
                if (inner == null || !match(")"))
                    return null;
                return inner;
            }
            String literal = matchLiteral();
            if (literal != null || isNumberLiteral()) {
                Object value = literal != null ? literal : readNumber();
                return value == null ? null : ConstraintModelBuilder.lit(value);
            }
            String dotted = matchDottedIdentifier();
            if (dotted == null)
                return null;
            if ("true".equals(dotted) || "false".equals(dotted))
                return ConstraintModelBuilder.lit(Boolean.parseBoolean(dotted));
            if ("null".equals(dotted))
                return null;
            return buildChain(dotted);
        }

        private boolean isNumberLiteral() {
            char c = peek();
            return c >= '0' && c <= '9';
        }

        private Object readNumber() {
            int start = pos;
            while (pos < source.length() && (Character.isDigit(source.charAt(pos)) || source.charAt(pos) == '.'
                    || source.charAt(pos) == 'L' || source.charAt(pos) == 'l')) {
                pos++;
            }
            String text = source.substring(start, pos);
            try {
                if (text.endsWith("L") || text.endsWith("l"))
                    return Long.parseLong(text.substring(0, text.length() - 1));
                if (text.indexOf('.') >= 0)
                    return Double.parseDouble(text);
                return Long.parseLong(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private String matchLiteral() {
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

        private CompareOp matchCompareOp() {
            if (match("=="))
                return CompareOp.EQ;
            if (match("!="))
                return CompareOp.NE;
            if (match(">="))
                return CompareOp.GE;
            if (match("<="))
                return CompareOp.LE;
            if (match(">"))
                return CompareOp.GT;
            if (match("<"))
                return CompareOp.LT;
            return null;
        }

        private boolean isNullLiteral() {
            skipWhitespace();
            return match("null");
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

        private ValueExpr buildChain(String dotted) {
            String[] parts = dotted.split("\\.");
            ValueExpr base;
            if (parts[0].startsWith("$")) {
                base = ConstraintModelBuilder.valVar(parts[0]);
            } else if (scope.names().contains(parts[0])) {
                base = ConstraintModelBuilder.valVar(parts[0]);
            } else {
                base = ConstraintModelBuilder.valNav(ConstraintModelBuilder.valVar("$this"), ConstraintModelBuilder.prop(parts[0]));
            }
            for (int i = 1; i < parts.length; i++) {
                base = ConstraintModelBuilder.valNav(base, ConstraintModelBuilder.prop(parts[i]));
            }
            return base;
        }
    }
}
