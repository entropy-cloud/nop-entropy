/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical-entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration;

import io.nop.api.core.exceptions.ErrorCode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ErrorCode.define(errorCode, message, argNames...) has exactly one varargs
 * overload. Most constants in DbMigrationErrors were previously written in a
 * three-argument form that bound the module name as errorCode, the constant
 * name as message and the human-readable description as argNames[0], so every
 * error degenerated to the same error code "io.nop.db.migration".
 */
class TestDbMigrationErrors {

    @Test
    void testAllErrorCodesUseDistinctMachineReadableCodes() throws Exception {
        List<String> violations = new ArrayList<>();
        List<String> seenCodes = new ArrayList<>();

        for (Field field : DbMigrationErrors.class.getDeclaredFields()) {
            if (field.getType() != ErrorCode.class) {
                continue;
            }
            ErrorCode code = (ErrorCode) field.get(null);

            // the legacy misdefinition used the module name as the error code
            if (!code.getErrorCode().startsWith("nop.err.db-migration.")) {
                violations.add(field.getName() + " has errorCode=" + code.getErrorCode());
            }
            // the legacy misdefinition bound the constant name as the description
            if (code.getDescription() == null || code.getDescription().equals(field.getName())) {
                violations.add(field.getName() + " has no human-readable description");
            }
            seenCodes.add(code.getErrorCode());
        }

        assertTrue(violations.isEmpty(), "all error codes must be defined properly: " + violations);
        assertTrue(seenCodes.stream().distinct().count() == seenCodes.size(),
            "error codes must be distinct so failures can be located by code: " + seenCodes);
    }

    @Test
    void testArgNamesAreDeclaredParamsNotDescriptions() throws Exception {
        for (Field field : DbMigrationErrors.class.getDeclaredFields()) {
            if (field.getType() != ErrorCode.class) {
                continue;
            }
            // the legacy three-arg form leaked description sentences into argNames
            for (String argName : ((ErrorCode) field.get(null)).getArgNames()) {
                assertFalse(argName.contains(" ") || argName.contains(":"),
                    field.getName() + " has a non-identifier arg name: " + argName);
            }
        }
    }

    // ------------------------------------------------------------------
    // A-ERRORCODE: constant name <-> code suffix, placeholders <-> argNames
    // ------------------------------------------------------------------

    static final String CODE_PREFIX = "nop.err.db-migration.";
    static final String CONSTANT_PREFIX = "ERR_DB_MIGRATION_";

    /**
     * The only ErrorCodes whose argNames are inline string literals instead of ARG_*
     * constants. Exactly frozen: every other code must use ARG_* constants, and the
     * three literal occurrences (declaredType, derivedType, detail) may only decrease.
     */
    static final Set<String> INLINE_ARG_NAME_EXCEPTION_CODES =
            Set.of("ERR_DB_MIGRATION_TYPE_MISMATCH", "ERR_DB_MIGRATION_INVALID_EQL");

    static final Map<String, Set<String>> EXPECTED_INLINE_ARG_NAMES = Map.of(
            "ERR_DB_MIGRATION_TYPE_MISMATCH", Set.of("declaredType", "derivedType"),
            "ERR_DB_MIGRATION_INVALID_EQL", Set.of("detail"));

    @Test
    void testConstantNamesMatchCodeSuffix() throws Exception {
        List<String> violations = new ArrayList<>();
        for (Field field : errorCodeFields()) {
            violations.addAll(checkConstantName(field.getName(), (ErrorCode) field.get(null)));
        }
        assertTrue(violations.isEmpty(),
                "constant name and error code suffix must agree: " + violations);
    }

    @Test
    void testPlaceholdersMatchDeclaredArgNames() throws Exception {
        Map<String, ArgDeclaration> declarations = parseDeclarations(
                Files.readString(sourceFile(), StandardCharsets.UTF_8));

        List<String> violations = new ArrayList<>();
        Set<String> codesWithInlineLiterals = new TreeSet<>();
        int inlineLiteralCount = 0;
        for (Field field : errorCodeFields()) {
            ErrorCode code = (ErrorCode) field.get(null);
            ArgDeclaration declaration = declarations.get(field.getName());
            assertNotNull(declaration, "no source declaration for " + field.getName());
            violations.addAll(checkErrorCode(field.getName(), code, declaration));
            List<String> inline = declaration.inlineLiterals();
            if (!inline.isEmpty()) {
                codesWithInlineLiterals.add(field.getName());
                inlineLiteralCount += inline.size();
            }
        }

        assertTrue(violations.isEmpty(),
                "error code shape violated: " + violations);
        assertEquals(new TreeSet<>(INLINE_ARG_NAME_EXCEPTION_CODES), codesWithInlineLiterals,
                "the inline argName exception is exact: only these codes may use literals");
        assertEquals(new TreeSet<>(INLINE_ARG_NAME_EXCEPTION_CODES),
                new TreeSet<>(EXPECTED_INLINE_ARG_NAMES.keySet()),
                "every frozen exception code needs its frozen literal set");
        assertEquals(3, inlineLiteralCount,
                "exactly three inline argName literals (declaredType, derivedType, detail) are frozen");
    }

    @Test
    void testErrorCodeCheckersAreNotVacuous() {
        ErrorCode wrongSuffix = ErrorCode.define("nop.err.db-migration.other-name", "x");
        assertFalse(checkConstantName("ERR_DB_MIGRATION_SYNTHETIC", wrongSuffix).isEmpty());
        ErrorCode rightSuffix = ErrorCode.define("nop.err.db-migration.synthetic", "x");
        assertTrue(checkConstantName("ERR_DB_MIGRATION_SYNTHETIC", rightSuffix).isEmpty());

        ErrorCode placeholderMismatch = ErrorCode.define(
                "nop.err.db-migration.synthetic-placeholder", "value {expected}", "actual");
        ArgDeclaration declared = new ArgDeclaration(
                List.of(new ArgExpression("ARG_ACTUAL", "actual", false)));
        List<String> placeholderProblems = checkErrorCode(
                "ERR_DB_MIGRATION_SYNTHETIC", placeholderMismatch, declared);
        assertTrue(placeholderProblems.stream().anyMatch(problem -> problem.contains("placeholders")),
                placeholderProblems.toString());

        ErrorCode inlineLiteral = ErrorCode.define(
                "nop.err.db-migration.synthetic-inline", "detail {detail}", "detail");
        ArgDeclaration inline = new ArgDeclaration(
                List.of(new ArgExpression("\"detail\"", "detail", true)));
        List<String> inlineProblems = checkErrorCode(
                "ERR_DB_MIGRATION_SYNTHETIC", inlineLiteral, inline);
        assertTrue(inlineProblems.stream().anyMatch(problem -> problem.contains("ARG_*")),
                inlineProblems.toString());
    }

    static List<String> checkConstantName(String constantName, ErrorCode code) {
        List<String> problems = new ArrayList<>();
        String suffix = constantName.substring(CONSTANT_PREFIX.length())
                .toLowerCase(Locale.ROOT).replace('_', '-');
        String expected = CODE_PREFIX + suffix;
        if (!expected.equals(code.getErrorCode())) {
            problems.add(constantName + ": expected error code " + expected
                    + " but was " + code.getErrorCode());
        }
        return problems;
    }

    static List<String> checkErrorCode(String constantName, ErrorCode code,
                                       ArgDeclaration declaration) {
        List<String> problems = new ArrayList<>();
        Set<String> placeholders = placeholders(code.getDescription());
        List<String> declared = List.of(code.getArgNames());
        if (!placeholders.equals(new LinkedHashSet<>(declared))) {
            problems.add(constantName + ": description placeholders " + placeholders
                    + " != declared argNames " + declared);
        }
        List<String> resolved = declaration.resolvedArgNames();
        if (!resolved.equals(declared)) {
            problems.add(constantName + ": source arg expressions " + resolved
                    + " != declared argNames " + declared);
        }
        List<String> unresolved = declaration.unresolved();
        if (!unresolved.isEmpty()) {
            problems.add(constantName + ": cannot resolve arg expressions " + unresolved);
        }
        Set<String> inline = new TreeSet<>(declaration.inlineLiterals());
        if (INLINE_ARG_NAME_EXCEPTION_CODES.contains(constantName)) {
            Set<String> expected = EXPECTED_INLINE_ARG_NAMES.getOrDefault(constantName, Set.of());
            if (!inline.equals(expected)) {
                problems.add(constantName + ": inline argNames " + inline
                        + " != frozen exception " + expected);
            }
        } else if (!inline.isEmpty()) {
            problems.add(constantName + ": argNames must come from ARG_* constants, found inline "
                    + "literals " + inline);
        }
        return problems;
    }

    static Set<String> placeholders(String description) {
        Set<String> result = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("\\{(\\w+)}").matcher(description == null ? "" : description);
        while (matcher.find()) {
            result.add(matcher.group(1));
        }
        return result;
    }

    static List<Field> errorCodeFields() {
        List<Field> fields = new ArrayList<>();
        for (Field field : DbMigrationErrors.class.getDeclaredFields()) {
            if (field.getType() == ErrorCode.class) {
                fields.add(field);
            }
        }
        fields.sort(Comparator.comparing(Field::getName));
        return fields;
    }

    static Map<String, ArgDeclaration> parseDeclarations(String source) {
        Map<String, String> argConstants = new LinkedHashMap<>();
        Matcher arg = Pattern.compile("String\\s+(ARG_\\w+)\\s*=\\s*\"([^\"]*)\"\\s*;").matcher(source);
        while (arg.find()) {
            argConstants.put(arg.group(1), arg.group(2));
        }

        Map<String, ArgDeclaration> declarations = new LinkedHashMap<>();
        Matcher define = Pattern.compile(
                "ErrorCode\\s+(ERR_\\w+)\\s*=\\s*ErrorCode\\.define\\s*\\(").matcher(source);
        while (define.find()) {
            int open = source.indexOf('(', define.start());
            int close = matchingCloseParen(source, open);
            List<String> parts = splitTopLevel(source.substring(open + 1, close));
            List<ArgExpression> expressions = new ArrayList<>();
            for (String part : parts.subList(2, parts.size())) {
                String expression = part.trim();
                if (expression.matches("ARG_\\w+")) {
                    expressions.add(new ArgExpression(expression, argConstants.get(expression), false));
                } else if (expression.startsWith("\"")) {
                    expressions.add(new ArgExpression(expression, stringLiteral(expression), true));
                } else {
                    expressions.add(new ArgExpression(expression, null, false));
                }
            }
            declarations.put(define.group(1), new ArgDeclaration(expressions));
        }
        return declarations;
    }

    static int matchingCloseParen(String text, int open) {
        int depth = 0;
        boolean inString = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new IllegalStateException("unbalanced parentheses from " + open);
    }

    static List<String> splitTopLevel(String body) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        boolean inString = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (inString) {
                current.append(c);
                if (c == '\\' && i + 1 < body.length()) {
                    current.append(body.charAt(++i));
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
                current.append(c);
            } else if (c == '(' || c == '[' || c == '{') {
                depth++;
                current.append(c);
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
                current.append(c);
            } else if (c == ',' && depth == 0) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (current.toString().trim().isEmpty() && parts.size() >= 2) {
            return parts;
        }
        parts.add(current.toString());
        return parts;
    }

    static String stringLiteral(String expression) {
        StringBuilder value = new StringBuilder();
        int i = expression.indexOf('"');
        for (i++; i < expression.length(); i++) {
            char c = expression.charAt(i);
            if (c == '\\' && i + 1 < expression.length()) {
                char escaped = expression.charAt(++i);
                switch (escaped) {
                    case 'n':
                        value.append('\n');
                        break;
                    case 't':
                        value.append('\t');
                        break;
                    default:
                        value.append(escaped);
                }
            } else if (c == '"') {
                break;
            } else {
                value.append(c);
            }
        }
        return value.toString();
    }

    static Path sourceFile() {
        Path dir = Paths.get("").toAbsolutePath().normalize();
        while (dir != null) {
            Path nested = dir.resolve(Paths.get("nop-persistence", "nop-db-migration"));
            Path nestedFile = nested.resolve("src/main/java/io/nop/db/migration/DbMigrationErrors.java");
            if (Files.isRegularFile(nestedFile)) {
                return nestedFile;
            }
            Path file = dir.resolve("src/main/java/io/nop/db/migration/DbMigrationErrors.java");
            if (Files.isRegularFile(file)) {
                return file;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot locate DbMigrationErrors.java from "
                + Paths.get("").toAbsolutePath());
    }

    record ArgExpression(String text, String resolvedValue, boolean inline) {
    }

    record ArgDeclaration(List<ArgExpression> expressions) {
        List<String> resolvedArgNames() {
            List<String> names = new ArrayList<>();
            for (ArgExpression expression : expressions) {
                names.add(expression.resolvedValue());
            }
            return names;
        }

        List<String> inlineLiterals() {
            List<String> literals = new ArrayList<>();
            for (ArgExpression expression : expressions) {
                if (expression.inline()) {
                    literals.add(expression.resolvedValue());
                }
            }
            return literals;
        }

        List<String> unresolved() {
            List<String> unresolved = new ArrayList<>();
            for (ArgExpression expression : expressions) {
                if (expression.resolvedValue() == null) {
                    unresolved.add(expression.text());
                }
            }
            return unresolved;
        }
    }
}
