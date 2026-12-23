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
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Architecture gate A-HYGIENE: the test tree must be repeatable, never silently skipped and
 * never retried on failure.
 *
 * <p>Sources are masked with {@link TestZeroBareJdbcSourceScan#mask} before scanning, so the
 * detector constants in this file do not match themselves. The gate still scans this file
 * like any other test source (no self-exclusion) and asserts it has zero hits.
 *
 * <p>Checked invariants:
 * <ul>
 *   <li>no {@code assumeTrue} / {@code assumeFalse} / {@code Assumptions.*} /
 *       {@code @Disabled} / {@code @EnabledIf*} / {@code @DisabledIf*} / {@code @EnabledOnOs}
 *       and no retry annotation in {@code src/test/java};</li>
 *   <li>bounded early-return scan: an environment-conditioned {@code if} branch containing
 *       {@code return;} inside a {@code @Test} method fails;</li>
 *   <li>the module pom and the root surefire configuration contain no
 *       {@code rerunFailingTestsCount}, no {@code skipTests} and no
 *       {@code testFailureIgnore=true};</li>
 *   <li>the two subprocess tests take the child classpath from
 *       {@code surefire.test.class.path} and fail explicitly when it is missing, empty or
 *       only the surefire booter jar.</li>
 * </ul>
 *
 * <p>Red proofs run on synthetic trees in {@code @TempDir}.
 */
class TestTestSourceHygiene {

    /** This file is scanned and asserted to have zero hits; it is never excluded. */
    static final String SELF_FILE = "TestTestSourceHygiene.java";

    static final String CLASSPATH_PROPERTY = "surefire.test.class.path";

    static final List<String> SUBPROCESS_CLASSPATH_FILES = List.of(
            "io/nop/db/migration/core/TestCrashRecoveryTwoProcess.java",
            "io/nop/db/migration/core/TestMigrationLockTwoProcess.java");

    static final List<Pattern> FORBIDDEN_CONSTRUCTS = List.of(
            Pattern.compile("\\bassumeTrue\\b"),
            Pattern.compile("\\bassumeFalse\\b"),
            Pattern.compile("\\bAssumptions\\s*\\."),
            Pattern.compile("@Disabled\\b"),
            Pattern.compile("@EnabledIf\\w*"),
            Pattern.compile("@DisabledIf\\w*"),
            Pattern.compile("@EnabledOnOs\\b"),
            Pattern.compile("@RetryingTest\\b"),
            Pattern.compile("\\bRetryRule\\b"));

    static final List<String> ENVIRONMENT_TOKENS = List.of(
            "System.getenv", "System.getProperty", "Files.exists", "os.name");

    /**
     * Registered residual for the early-return scan: it is a bounded heuristic, not a
     * data-flow proof. It only inspects {@code @Test} method bodies, only {@code if}
     * conditions containing an environment token, and only a literal {@code return;} in
     * that branch. Values stored in a variable and returned elsewhere are not detected;
     * review remains the backstop.
     */
    static final String EARLY_RETURN_RESIDUAL =
            "heuristic only: @Test bodies, environment-conditioned if branches, literal return; "
                    + "no data-flow analysis";

    @Test
    void testNoSkipOrRetryConstructs() throws Exception {
        Path root = testSourceRoot();
        HygieneReport report = scan(root);

        assertCoverage(report);
        assertEquals(List.of(), report.violations, String.join("\n", report.violations));
        assertEquals(List.of(), violationsFor(report, SELF_FILE),
                "the scanner source must have zero hits without excluding itself");
        assertEquals(List.of(), checkBuildConfig(modulePom(), rootPom()), "build configuration");
        assertEquals(List.of(), checkSubprocessClasspath(root), "subprocess classpath");
        assertFalse(EARLY_RETURN_RESIDUAL.isBlank(),
                "the heuristic residual must stay registered");
    }

    @Test
    void testSyntheticSkipConstructsFail(@TempDir Path root) throws IOException {
        write(root, "io/nop/db/migration/core/TestSyntheticSkip.java",
                "package io.nop.db.migration.core;\n"
                        + "import org.junit.jupiter.api.Assumptions;\n"
                        + "import org.junit.jupiter.api.Disabled;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "class TestSyntheticSkip {\n"
                        + "    @Test\n"
                        + "    void assumed() {\n"
                        + "        Assumptions.assumeTrue(false);\n"
                        + "    }\n"
                        + "    @Disabled\n"
                        + "    @Test\n"
                        + "    void disabled() {\n"
                        + "    }\n"
                        + "}\n");

        HygieneReport report = scan(root);
        assertTrue(report.violations.stream().anyMatch(v -> v.contains("assumeTrue")),
                report.violations.toString());
        assertTrue(report.violations.stream().anyMatch(v -> v.contains("@Disabled")),
                report.violations.toString());
        assertTrue(report.violations.stream().anyMatch(v -> v.contains("Assumptions")),
                report.violations.toString());
    }

    @Test
    void testSyntheticEnvironmentEarlyReturnFails(@TempDir Path root) throws IOException {
        write(root, "io/nop/db/migration/core/TestSyntheticEarlyReturn.java",
                "package io.nop.db.migration.core;\n"
                        + "import org.junit.jupiter.api.Test;\n"
                        + "class TestSyntheticEarlyReturn {\n"
                        + "    @Test\n"
                        + "    void envReturn() {\n"
                        + "        if (System.getenv(\"CI\") != null) {\n"
                        + "            return;\n"
                        + "        }\n"
                        + "    }\n"
                        + "    @Test\n"
                        + "    void osReturn() {\n"
                        + "        if (System.getProperty(\"os.name\").startsWith(\"Windows\")) return;\n"
                        + "    }\n"
                        + "    @Test\n"
                        + "    void envBranchWithoutReturn() {\n"
                        + "        if (Files.exists(Path.of(\"x\"))) {\n"
                        + "            System.out.println(\"x\");\n"
                        + "        }\n"
                        + "    }\n"
                        + "    private void helper() {\n"
                        + "        if (System.getenv(\"CI\") != null) {\n"
                        + "            return;\n"
                        + "        }\n"
                        + "    }\n"
                        + "}\n");

        HygieneReport report = scan(root);
        assertEquals(2, report.violations.size(), report.violations.toString());
        assertTrue(report.violations.stream().allMatch(v -> v.contains("early return")),
                report.violations.toString());
    }

    @Test
    void testSyntheticRetryConfigurationFails(@TempDir Path root) throws IOException {
        Path retry = root.resolve("retry-pom.xml");
        Files.writeString(retry, "<project><build><plugins><plugin><configuration>"
                + "<rerunFailingTestsCount>2</rerunFailingTestsCount>"
                + "</configuration></plugin></plugins></build></project>", StandardCharsets.UTF_8);
        assertTrue(checkBuildConfig(retry).stream().anyMatch(v -> v.contains("rerunFailingTestsCount")),
                checkBuildConfig(retry).toString());

        Path skip = root.resolve("skip-pom.xml");
        Files.writeString(skip, "<project><properties><skipTests>true</skipTests></properties></project>",
                StandardCharsets.UTF_8);
        assertTrue(checkBuildConfig(skip).stream().anyMatch(v -> v.contains("skipTests")),
                checkBuildConfig(skip).toString());

        Path ignore = root.resolve("ignore-pom.xml");
        Files.writeString(ignore, "<project><build><plugins><plugin><configuration>"
                + "<testFailureIgnore>true</testFailureIgnore>"
                + "</configuration></plugin></plugins></build></project>", StandardCharsets.UTF_8);
        assertTrue(checkBuildConfig(ignore).stream().anyMatch(v -> v.contains("testFailureIgnore")),
                checkBuildConfig(ignore).toString());
    }

    @Test
    void testSyntheticSubprocessClasspathWithoutExplicitFailureFails(@TempDir Path root) throws IOException {
        for (String relative : SUBPROCESS_CLASSPATH_FILES) {
            write(root, relative, "package io.nop.db.migration.core;\n"
                    + "class TestSynthetic {\n"
                    + "    static String childClasspath() {\n"
                    + "        String classpath = System.getProperty(\"" + CLASSPATH_PROPERTY + "\");\n"
                    + "        return classpath;\n"
                    + "    }\n"
                    + "}\n");
        }

        List<String> missing = checkSubprocessClasspath(root);
        assertEquals(2 * 4, missing.size(), missing.toString());
        assertTrue(missing.stream().allMatch(v -> v.contains("fail explicitly")
                || v.contains("must fail explicitly")), missing.toString());

        for (String relative : SUBPROCESS_CLASSPATH_FILES) {
            write(root, relative, "package io.nop.db.migration.core;\n"
                    + "class TestSynthetic {\n"
                    + "    static String childClasspath() {\n"
                    + "        String classpath = System.getProperty(\"" + CLASSPATH_PROPERTY + "\");\n"
                    + "        assertNotNull(classpath, \"missing\");\n"
                    + "        assertTrue(!classpath.trim().isEmpty(), \"empty\");\n"
                    + "        if (classpath.contains(\"surefire\") && entries[0].contains(\"surefire\")) {\n"
                    + "            fail(\"booter only\");\n"
                    + "        }\n"
                    + "        return classpath;\n"
                    + "    }\n"
                    + "}\n");
        }
        assertEquals(List.of(), checkSubprocessClasspath(root));
    }

    @Test
    void testCoverageFailsForAnEmptyTree(@TempDir Path emptyDir) throws IOException {
        HygieneReport empty = scan(emptyDir);

        assertEquals(0, empty.files.size());
        assertThrows(AssertionError.class, () -> assertCoverage(empty));
    }

    // ------------------------------------------------------------------
    // Assertions
    // ------------------------------------------------------------------

    static void assertCoverage(HygieneReport report) {
        assertFalse(report.files.isEmpty(), "the gate scanned no test sources");
        assertTrue(report.files.size() >= 80,
                "the gate must scan the whole test tree, but saw only " + report.files.size());
        assertTrue(report.files.contains("io/nop/db/migration/core/" + SELF_FILE),
                "the gate must scan its own source");
        assertTrue(report.files.stream().anyMatch(f -> f.startsWith("io/nop/db/migration/ledger/")),
                "the gate must scan the ledger tests");
        assertTrue(report.files.containsAll(SUBPROCESS_CLASSPATH_FILES),
                "the gate must scan the subprocess tests");
    }

    static List<String> violationsFor(HygieneReport report, String fileName) {
        return report.violations.stream()
                .filter(v -> v.contains(fileName))
                .collect(Collectors.toList());
    }

    // ------------------------------------------------------------------
    // Scanner
    // ------------------------------------------------------------------

    static HygieneReport scan(Path testSourceRoot) throws IOException {
        List<Path> absolute;
        try (Stream<Path> stream = Files.walk(testSourceRoot)) {
            absolute = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }

        List<String> files = new ArrayList<>();
        List<String> violations = new ArrayList<>();
        for (Path file : absolute) {
            String relative = testSourceRoot.relativize(file).toString().replace('\\', '/');
            files.add(relative);
            String masked = TestZeroBareJdbcSourceScan.mask(
                    Files.readString(file, StandardCharsets.UTF_8));
            for (Pattern pattern : FORBIDDEN_CONSTRUCTS) {
                Matcher matcher = pattern.matcher(masked);
                while (matcher.find()) {
                    violations.add(relative + ":" + lineOf(masked, matcher.start())
                            + " forbidden test-source construct: " + pattern.pattern());
                }
            }
            violations.addAll(scanEnvironmentEarlyReturns(relative, masked));
        }
        return new HygieneReport(testSourceRoot, files, violations);
    }

    static List<String> scanEnvironmentEarlyReturns(String relative, String masked) {
        List<String> hits = new ArrayList<>();
        int searchFrom = 0;
        while (true) {
            int annotation = masked.indexOf("@Test", searchFrom);
            if (annotation < 0) {
                break;
            }
            int bodyStart = masked.indexOf('{', annotation);
            if (bodyStart < 0) {
                break;
            }
            int bodyEnd = matching(masked, bodyStart, '{', '}');
            String body = masked.substring(bodyStart + 1, bodyEnd);

            int index = 0;
            while (true) {
                Matcher ifMatcher = Pattern.compile("\\bif\\b").matcher(body);
                if (!ifMatcher.find(index)) {
                    break;
                }
                int ifIndex = ifMatcher.start();
                int open = body.indexOf('(', ifIndex);
                if (open < 0) {
                    break;
                }
                int close = matching(body, open, '(', ')');
                String condition = body.substring(open + 1, close);
                if (ENVIRONMENT_TOKENS.stream().anyMatch(condition::contains)) {
                    int branchStart = skipWhitespace(body, close + 1);
                    String branch;
                    if (branchStart < body.length() && body.charAt(branchStart) == '{') {
                        int branchEnd = matching(body, branchStart, '{', '}');
                        branch = body.substring(branchStart + 1, branchEnd);
                    } else {
                        int semicolon = body.indexOf(';', branchStart);
                        branch = semicolon < 0 ? body.substring(branchStart)
                                : body.substring(branchStart, semicolon + 1);
                    }
                    if (branch.contains("return;")) {
                        hits.add(relative + ": environment-conditioned early return in @Test: if ("
                                + condition.trim() + ") ... return;");
                    }
                }
                index = close + 1;
            }
            searchFrom = bodyEnd + 1;
        }
        return hits;
    }

    static int lineOf(String text, int index) {
        int line = 1;
        for (int i = 0; i < index && i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    static int matching(String text, int open, char openChar, char closeChar) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == openChar) {
                depth++;
            } else if (c == closeChar) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new IllegalStateException("unbalanced " + openChar + " from index " + open);
    }

    private static int skipWhitespace(String text, int from) {
        int index = from;
        while (index < text.length() && Character.isWhitespace(text.charAt(index))) {
            index++;
        }
        return index;
    }

    // ------------------------------------------------------------------
    // Build configuration
    // ------------------------------------------------------------------

    static List<String> checkBuildConfig(Path... poms) throws IOException {
        List<String> violations = new ArrayList<>();
        Pattern ignoreTrue = Pattern.compile(
                "<testFailureIgnore>\\s*true\\s*</testFailureIgnore>");
        for (Path pom : poms) {
            if (!Files.isRegularFile(pom)) {
                violations.add("pom not found: " + pom);
                continue;
            }
            String text = stripXmlComments(Files.readString(pom, StandardCharsets.UTF_8));
            if (text.contains("rerunFailingTestsCount")) {
                violations.add(pom + ": rerunFailingTestsCount is forbidden; a flaky test must be "
                        + "made deterministic, never retried");
            }
            if (text.contains("skipTests")) {
                violations.add(pom + ": skipTests is forbidden; the evidence runs must execute "
                        + "every test");
            }
            if (ignoreTrue.matcher(text).find()) {
                violations.add(pom + ": testFailureIgnore=true hides failures");
            }
        }
        return violations;
    }

    static String stripXmlComments(String text) {
        return text.replaceAll("(?s)<!--.*?-->", "");
    }

    // ------------------------------------------------------------------
    // Subprocess classpath pin
    // ------------------------------------------------------------------

    static List<String> checkSubprocessClasspath(Path testSourceRoot) throws IOException {
        List<String> violations = new ArrayList<>();
        for (String relative : SUBPROCESS_CLASSPATH_FILES) {
            Path file = testSourceRoot.resolve(relative);
            if (!Files.isRegularFile(file)) {
                violations.add("subprocess test not found: " + relative);
                continue;
            }
            String code = stripComments(Files.readString(file, StandardCharsets.UTF_8));
            require(violations, relative, code, "String childClasspath()",
                    "the classpath accessor is missing");
            require(violations, relative, code,
                    "System.getProperty(\"" + CLASSPATH_PROPERTY + "\")",
                    "the child classpath must come from " + CLASSPATH_PROPERTY);
            require(violations, relative, code, "assertNotNull(classpath",
                    "a missing classpath must fail explicitly");
            require(violations, relative, code, "assertTrue(!classpath.trim().isEmpty()",
                    "an empty classpath must fail explicitly");
            require(violations, relative, code, "entries[0].contains(\"surefire\")",
                    "a booter-only classpath must fail explicitly");
            require(violations, relative, code, "fail(",
                    "a booter-only classpath must fail explicitly");
            if (code.contains("assumeTrue") || code.contains("Assumptions")) {
                violations.add(relative + ": the classpath check must fail, never skip");
            }
        }
        return violations;
    }

    private static void require(List<String> violations, String relative, String code,
                                String needle, String reason) {
        if (!code.contains(needle)) {
            violations.add(relative + ": " + reason + " (missing `" + needle + "`)");
        }
    }

    /**
     * Removes comments while keeping string literals, so the classpath property and the
     * assertion messages stay visible but javadoc mentions do not count as code.
     */
    static String stripComments(String source) {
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
            } else if (c == '"' || c == '\'') {
                char quote = c;
                out.append(quote);
                i++;
                while (i < n) {
                    char d = source.charAt(i);
                    out.append(d);
                    i++;
                    if (d == '\\' && i < n) {
                        out.append(source.charAt(i));
                        i++;
                    } else if (d == quote) {
                        break;
                    }
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    static Path testSourceRoot() {
        return TestZeroBareJdbcSourceScan.moduleRoot().resolve("src/test/java")
                .toAbsolutePath().normalize();
    }

    static Path modulePom() {
        return TestZeroBareJdbcSourceScan.moduleRoot().resolve("pom.xml").toAbsolutePath().normalize();
    }

    static Path rootPom() {
        return TestZeroBareJdbcSourceScan.moduleRoot().getParent().getParent()
                .resolve("pom.xml").toAbsolutePath().normalize();
    }

    private static Path write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    static final class HygieneReport {
        final Path root;
        final List<String> files;
        final List<String> violations;

        HygieneReport(Path root, List<String> files, List<String> violations) {
            this.root = root;
            this.files = files;
            this.violations = violations;
        }
    }
}
