package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;

import java.util.Set;
import java.util.function.Predicate;

import static io.nop.db.migration.DbMigrationErrors.ARG_EXPRESSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_CONTEXT_EXPRESSION;

/**
 * Runtime selection expression for {@code contexts} and {@code labels} (design 02 §9).
 *
 * <p>Grammar: comma or {@code or} is OR, {@code and} is AND, {@code !} is NOT,
 * parentheses group, and an identifier matches when it is present in the active set.
 * Empty text matches everything. There is no implicit precedence surprise: AND binds
 * tighter than OR, and parentheses override.
 */
public final class ContextExpression {
    private final Predicate<Set<String>> predicate;

    private ContextExpression(Predicate<Set<String>> predicate) {
        this.predicate = predicate;
    }

    public boolean matches(Set<String> active) {
        return predicate.test(active == null ? Set.of() : active);
    }

    public static ContextExpression parse(String text) {
        if (text == null || text.trim().isEmpty()) {
            return new ContextExpression(active -> true);
        }
        return new ContextExpression(new Parser(text).parseAll());
    }

    private static final class Parser {
        private final String text;
        private int pos;

        Parser(String text) {
            this.text = text;
        }

        Predicate<Set<String>> parseAll() {
            Predicate<Set<String>> expr = parseOr();
            skipWs();
            if (pos < text.length()) {
                throw invalid();
            }
            return expr;
        }

        private Predicate<Set<String>> parseOr() {
            Predicate<Set<String>> left = parseAnd();
            while (true) {
                skipWs();
                if (tryConsume(',')) {
                    left = left.or(parseAnd());
                } else if (tryKeyword("or")) {
                    left = left.or(parseAnd());
                } else {
                    return left;
                }
            }
        }

        private Predicate<Set<String>> parseAnd() {
            Predicate<Set<String>> left = parseUnary();
            while (tryKeyword("and")) {
                left = left.and(parseUnary());
            }
            return left;
        }

        private Predicate<Set<String>> parseUnary() {
            skipWs();
            if (tryConsume('!')) {
                return parseUnary().negate();
            }
            if (tryConsume('(')) {
                Predicate<Set<String>> inner = parseOr();
                skipWs();
                if (!tryConsume(')')) {
                    throw invalid();
                }
                return inner;
            }
            String ident = readIdent();
            if (ident == null) {
                throw invalid();
            }
            return active -> active.contains(ident);
        }

        private String readIdent() {
            skipWs();
            int start = pos;
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.') {
                    pos++;
                } else {
                    break;
                }
            }
            return pos == start ? null : text.substring(start, pos);
        }

        private boolean tryKeyword(String keyword) {
            skipWs();
            int end = pos + keyword.length();
            if (end > text.length() || !text.regionMatches(true, pos, keyword, 0, keyword.length())) {
                return false;
            }
            if (end < text.length()) {
                char next = text.charAt(end);
                if (Character.isLetterOrDigit(next) || next == '_' || next == '-' || next == '.') {
                    return false;
                }
            }
            pos = end;
            return true;
        }

        private boolean tryConsume(char c) {
            skipWs();
            if (pos < text.length() && text.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        private void skipWs() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private NopException invalid() {
            return new NopException(ERR_DB_MIGRATION_INVALID_CONTEXT_EXPRESSION)
                .param(ARG_EXPRESSION, text);
        }
    }
}
