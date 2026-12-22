/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Zero-bare-JDBC gate (source scan half).
 *
 * <p>Scans {@code src/main/java} (including {@code _gen}) for forbidden JDBC imports,
 * fully-qualified type names, simple type names and calls. The scanner strips comments
 * and masks string/char literals with a small state machine, so a {@code //} inside a
 * JDBC URL is not treated as a comment and a type name inside a string is content.
 *
 * <p>The red proof runs against {@code src/test/resources/zero-jdbc-violation/}; the
 * shared workspace source tree is never mutated. Setting
 * {@code -Dnop.db.migration.gate.root=<fixture>} points {@link #testRealSourceTreePassesGate()}
 * at the fixture, which makes the gate fail (documented red-proof command).
 */
class TestZeroBareJdbcSourceScan {
    static final String ROOT_PROPERTY = "nop.db.migration.gate.root";

    private static final Pattern IMPORT = Pattern.compile(
            "^\\s*import\\s+(?:static\\s+)?([\\w.$*]+)\\s*;");
    private static final Pattern FORBIDDEN_FQN = Pattern.compile(
            "(?<![\\w.])(?:java|javax)\\.sql\\.[A-Za-z_$][\\w$]*");
    private static final Pattern FORBIDDEN_TYPE_NAME = Pattern.compile(
            "(?<![\\w.])(?:Connection|Statement|PreparedStatement|CallableStatement|ResultSet"
                    + "|DatabaseMetaData|DriverManager|DataSource|SQLException|Timestamp|RowSet|Savepoint)"
                    + "(?![\\w])");
    private static final Pattern FORBIDDEN_CALL = Pattern.compile(
            "\\b(?:runWithConnection|jdbcGet\\w*|jdbcSet\\w*)\\s*\\(");

    @Test
    void testRealSourceTreePassesGate() throws IOException {
        ScanResult result = scan(gateRoot());

        assertNoViolations(result);
        assertCoverage(result);
    }

    @Test
    void testViolationFixtureFailsGateWithExpectedRulesAndLines() throws IOException {
        ScanResult result = scan(fixtureRoot());

        Map<String, Set<String>> expected = new TreeMap<>();
        expected.put("CallOnly.java", Set.of("FORBIDDEN_CALL:3"));
        expected.put("FqnOnly.java", Set.of("FORBIDDEN_FQN:3", "FORBIDDEN_FQN:4"));
        expected.put("ImportOnly.java", Set.of("FORBIDDEN_IMPORT:1"));
        expected.put("LambdaParameter.java", Set.of("FORBIDDEN_TYPE_NAME:3"));
        expected.put("CommentOnly.java", Set.of());
        expected.put("StringOnly.java", Set.of());

        assertEquals(expected, groupByFile(result));
        assertEquals(5, result.violations.size(), format(result.violations));
    }

    @Test
    void testCoverageAssertionFailsForEmptyOrFixtureTrees(@TempDir Path emptyDir) throws IOException {
        ScanResult empty = scan(emptyDir);
        assertEquals(0, empty.files.size());
        assertThrows(AssertionError.class, () -> assertCoverage(empty));

        // The fixture tree has files, but none of the production packages: coverage
        // is asserted only for the real source tree.
        ScanResult fixture = scan(fixtureRoot());
        assertFalse(fixture.files.isEmpty());
        assertThrows(AssertionError.class, () -> assertCoverage(fixture));
    }

    @Test
    void testWiringTargetsTheRealModuleSourceRoot() {
        Path real = realSourceRoot();

        assertTrue(Files.isDirectory(real), real.toString());
        assertTrue(real.endsWith(Paths.get("nop-persistence", "nop-db-migration", "src", "main", "java")),
                real.toString());
        assertTrue(real.toAbsolutePath().normalize().equals(real));
    }

    // ------------------------------------------------------------------
    // Gate plumbing
    // ------------------------------------------------------------------

    static Path moduleRoot() {
        Path dir = Paths.get("").toAbsolutePath().normalize();
        while (dir != null) {
            if (isModuleRoot(dir)) {
                return dir;
            }
            Path nested = dir.resolve(Paths.get("nop-persistence", "nop-db-migration"));
            if (isModuleRoot(nested)) {
                return nested;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot locate nop-db-migration module root from "
                + Paths.get("").toAbsolutePath());
    }

    private static boolean isModuleRoot(Path dir) {
        return Files.isRegularFile(dir.resolve("pom.xml")) && Files.isDirectory(dir.resolve("src/main/java"));
    }

    static Path realSourceRoot() {
        return moduleRoot().resolve(Paths.get("src", "main", "java")).toAbsolutePath().normalize();
    }

    static Path fixtureRoot() {
        return moduleRoot().resolve(Paths.get("src", "test", "resources", "zero-jdbc-violation"))
                .toAbsolutePath().normalize();
    }

    static Path gateRoot() {
        String override = System.getProperty(ROOT_PROPERTY);
        return override == null ? realSourceRoot() : Paths.get(override).toAbsolutePath().normalize();
    }

    static void assertNoViolations(ScanResult result) {
        if (!result.violations.isEmpty()) {
            fail("Zero-bare-JDBC gate found " + result.violations.size() + " violation(s) under "
                    + result.root + ":\n" + format(result.violations));
        }
    }

    static void assertCoverage(ScanResult result) {
        assertFalse(result.files.isEmpty(), "gate scanned no files under " + result.root);
        Set<String> relative = result.files.stream()
                .map(p -> result.root.relativize(p).toString().replace('\\', '/'))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (String pkg : List.of("io/nop/db/migration/core/", "io/nop/db/migration/ledger/",
                "io/nop/db/migration/precondition/")) {
            assertTrue(relative.stream().anyMatch(p -> p.startsWith(pkg)),
                    "gate did not scan " + pkg + " under " + result.root);
        }
        assertTrue(relative.stream().anyMatch(p -> p.contains("/_gen/")),
                "generated _gen sources must not be exempt from the gate");
    }

    // ------------------------------------------------------------------
    // Scanner
    // ------------------------------------------------------------------

    static ScanResult scan(Path root) throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.walk(root)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }

        List<Violation> violations = new ArrayList<>();
        for (Path file : files) {
            violations.addAll(scanFile(file));
        }
        return new ScanResult(root, files, violations);
    }

    static List<Violation> scanFile(Path file) throws IOException {
        String masked = mask(Files.readString(file, StandardCharsets.UTF_8));
        String[] lines = masked.split("\n", -1);
        Set<String> seen = new LinkedHashSet<>();
        List<Violation> violations = new ArrayList<>();

        for (int i = 0; i < lines.length; i++) {
            int lineNo = i + 1;
            String line = lines[i];

            Matcher importMatcher = IMPORT.matcher(line);
            boolean importLine = importMatcher.find();
            if (importLine && isForbiddenImport(importMatcher.group(1))) {
                add(violations, seen, file, "FORBIDDEN_IMPORT", lineNo);
            }
            if (!importLine) {
                if (FORBIDDEN_FQN.matcher(line).find()) {
                    add(violations, seen, file, "FORBIDDEN_FQN", lineNo);
                }
                if (FORBIDDEN_TYPE_NAME.matcher(line).find()) {
                    add(violations, seen, file, "FORBIDDEN_TYPE_NAME", lineNo);
                }
            }
            if (FORBIDDEN_CALL.matcher(line).find()) {
                add(violations, seen, file, "FORBIDDEN_CALL", lineNo);
            }
        }
        return violations;
    }

    private static void add(List<Violation> violations, Set<String> seen, Path file, String rule, int line) {
        if (seen.add(rule + ":" + line)) {
            violations.add(new Violation(file, rule, line));
        }
    }

    private static boolean isForbiddenImport(String name) {
        return name.equals("java.sql") || name.startsWith("java.sql.")
                || name.equals("javax.sql") || name.startsWith("javax.sql.");
    }

    /**
     * Replaces comments with spaces and masks string/char/text-block contents while
     * preserving newlines and overall length, so line numbers stay valid.
     */
    static String mask(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            char next = i + 1 < n ? source.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                out.append("  ");
                i += 2;
                while (i < n && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && next == '*') {
                out.append("  ");
                i += 2;
                while (i < n) {
                    char d = source.charAt(i);
                    if (d == '*' && i + 1 < n && source.charAt(i + 1) == '/') {
                        out.append("  ");
                        i += 2;
                        break;
                    }
                    out.append(d == '\n' ? '\n' : ' ');
                    i++;
                }
            } else if (c == '"' && next == '"' && i + 2 < n && source.charAt(i + 2) == '"') {
                out.append("\"\"\"");
                i += 3;
                while (i < n) {
                    char d = source.charAt(i);
                    if (d == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                    } else if (d == '"' && i + 2 < n && source.charAt(i + 1) == '"'
                            && source.charAt(i + 2) == '"') {
                        out.append("\"\"\"");
                        i += 3;
                        break;
                    } else {
                        out.append(d == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(quote);
                i++;
                while (i < n) {
                    char d = source.charAt(i);
                    if (d == '\\' && i + 1 < n) {
                        out.append("  ");
                        i += 2;
                    } else if (d == quote) {
                        out.append(quote);
                        i++;
                        break;
                    } else {
                        out.append(d == '\n' ? '\n' : ' ');
                        i++;
                    }
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    static Map<String, Set<String>> groupByFile(ScanResult result) {
        Map<String, Set<String>> grouped = new TreeMap<>();
        for (Violation violation : result.violations) {
            String file = result.root.relativize(violation.file()).toString().replace('\\', '/');
            grouped.computeIfAbsent(file, key -> new TreeSet<>()).add(violation.rule() + ":" + violation.line());
        }
        // Negative fixture files must still be asserted as empty, not silently absent.
        for (Path file : result.files) {
            grouped.computeIfAbsent(result.root.relativize(file).toString().replace('\\', '/'),
                    key -> new TreeSet<>());
        }
        return grouped;
    }

    static String format(List<Violation> violations) {
        return violations.stream()
                .map(v -> v.file().getFileName() + ":" + v.line() + " " + v.rule())
                .collect(Collectors.joining("\n"));
    }

    record Violation(Path file, String rule, int line) {
    }

    static final class ScanResult {
        final Path root;
        final List<Path> files;
        final List<Violation> violations;

        ScanResult(Path root, List<Path> files, List<Violation> violations) {
            this.root = root;
            this.files = files;
            this.violations = violations;
        }
    }
}
