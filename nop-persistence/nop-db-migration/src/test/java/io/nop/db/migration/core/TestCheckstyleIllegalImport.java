/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import com.puppycrawl.tools.checkstyle.Checker;
import com.puppycrawl.tools.checkstyle.ConfigurationLoader;
import com.puppycrawl.tools.checkstyle.PropertiesExpander;
import com.puppycrawl.tools.checkstyle.api.AuditEvent;
import com.puppycrawl.tools.checkstyle.api.AuditListener;
import com.puppycrawl.tools.checkstyle.api.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Zero-bare-JDBC gate (Checkstyle half).
 *
 * <p>Loads the module-local {@code config/checkstyle/checkstyle.xml} (only
 * {@code IllegalImport} for {@code java.sql}/{@code javax.sql}) and runs Checkstyle
 * as a library over {@code src/main/java}, including {@code _gen}.
 *
 * <p>Red proof: pointing {@code -Dnop.db.migration.gate.root=.../zero-jdbc-violation}
 * at the fixture makes {@link #testRealSourceTreePassesGate()} fail on
 * {@code ImportOnly.java:1}.
 */
class TestCheckstyleIllegalImport {
    static final String ROOT_PROPERTY = "nop.db.migration.gate.root";

    @Test
    void testRealSourceTreePassesGate() throws Exception {
        GateResult result = runGate(gateRoot());

        assertEquals(List.of(), result.exceptions, "Checkstyle could not process a real source file");
        assertNoViolations(result);
        assertCoverage(result);
    }

    @Test
    void testViolationFixtureFailsGateWithExpectedRuleAndLine() throws Exception {
        GateResult result = runGate(fixtureRoot());

        assertEquals(List.of(), result.exceptions, "Checkstyle could not process a fixture file");
        Map<String, Set<String>> actual = groupByFile(result);

        Map<String, Set<String>> expected = new TreeMap<>();
        expected.put("ImportOnly.java", Set.of("IllegalImport:1"));
        expected.put("CallOnly.java", Set.of());
        expected.put("FqnOnly.java", Set.of());
        expected.put("LambdaParameter.java", Set.of());
        expected.put("CommentOnly.java", Set.of());
        expected.put("StringOnly.java", Set.of());

        assertEquals(expected, actual);
    }

    @Test
    void testRuleFileEnablesOnlyIllegalImportForJdbcPackages() throws Exception {
        Configuration checker = loadConfig();

        assertEquals("Checker", checker.getName());
        Configuration[] children = checker.getChildren();
        assertEquals(1, children.length);
        assertEquals("TreeWalker", children[0].getName());

        Configuration[] treeWalkerChildren = children[0].getChildren();
        assertEquals(1, treeWalkerChildren.length);
        Configuration illegalImport = treeWalkerChildren[0];
        assertEquals("IllegalImport", illegalImport.getName());
        assertEquals("java.sql, javax.sql", illegalImport.getProperty("illegalPkgs"));
    }

    @Test
    void testCoverageAssertionFailsForEmptyOrFixtureTrees(@TempDir Path emptyDir) throws Exception {
        GateResult empty = runGate(emptyDir);
        assertEquals(0, empty.files.size());
        assertThrows(AssertionError.class, () -> assertCoverage(empty));

        GateResult fixture = runGate(fixtureRoot());
        assertFalse(fixture.files.isEmpty());
        assertThrows(AssertionError.class, () -> assertCoverage(fixture));
    }

    @Test
    void testWiringTargetsTheRealModuleSourceRoot() {
        Path real = realSourceRoot();

        assertTrue(Files.isDirectory(real), real.toString());
        assertTrue(real.endsWith(Paths.get("nop-persistence", "nop-db-migration", "src", "main", "java")),
                real.toString());
        assertTrue(Files.isRegularFile(checkstyleConfig()), checkstyleConfig().toString());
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

    static Path checkstyleConfig() {
        return moduleRoot().resolve(Paths.get("config", "checkstyle", "checkstyle.xml"))
                .toAbsolutePath().normalize();
    }

    static Path gateRoot() {
        String override = System.getProperty(ROOT_PROPERTY);
        return override == null ? realSourceRoot() : Paths.get(override).toAbsolutePath().normalize();
    }

    static GateResult runGate(Path root) throws Exception {
        List<Path> files;
        try (Stream<Path> stream = Files.walk(root)) {
            files = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        }

        Checker checker = new Checker();
        checker.setModuleClassLoader(TestCheckstyleIllegalImport.class.getClassLoader());
        checker.setBasedir(root.toString());
        checker.configure(loadConfig());

        CollectingListener listener = new CollectingListener();
        checker.addListener(listener);
        try {
            checker.process(files.stream().map(Path::toFile).collect(Collectors.toList()));
        } finally {
            checker.destroy();
        }
        return new GateResult(root, files, listener.violations, listener.exceptions);
    }

    static Configuration loadConfig() throws Exception {
        return ConfigurationLoader.loadConfiguration(checkstyleConfig().toString(),
                new PropertiesExpander(new Properties()));
    }

    static void assertNoViolations(GateResult result) {
        if (!result.violations.isEmpty()) {
            fail("Checkstyle IllegalImport gate found " + result.violations.size() + " violation(s) under "
                    + result.root + ":\n" + format(result.violations));
        }
    }

    static void assertCoverage(GateResult result) {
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

    static Map<String, Set<String>> groupByFile(GateResult result) {
        Map<String, Set<String>> grouped = new TreeMap<>();
        for (Violation violation : result.violations) {
            Path path = violation.file();
            if (!path.isAbsolute()) {
                path = result.root.resolve(path);
            }
            String file = result.root.relativize(path.normalize()).toString().replace('\\', '/');
            grouped.computeIfAbsent(file, key -> new TreeSet<>())
                    .add(simpleModuleName(violation.sourceName()) + ":" + violation.line());
        }
        // Fixture files without violations must still be asserted as empty.
        for (Path file : result.files) {
            grouped.computeIfAbsent(result.root.relativize(file).toString().replace('\\', '/'),
                    key -> new TreeSet<>());
        }
        return grouped;
    }

    private static String simpleModuleName(String sourceName) {
        String name = sourceName == null ? "" : sourceName;
        int index = name.lastIndexOf('.');
        String simple = index < 0 ? name : name.substring(index + 1);
        return simple.endsWith("Check") ? simple.substring(0, simple.length() - "Check".length()) : simple;
    }

    static String format(List<Violation> violations) {
        return violations.stream()
                .map(v -> v.file().getFileName() + ":" + v.line() + " " + v.sourceName())
                .collect(Collectors.joining("\n"));
    }

    record Violation(Path file, int line, String sourceName, String message) {
    }

    static final class GateResult {
        final Path root;
        final List<Path> files;
        final List<Violation> violations;
        final List<String> exceptions;

        GateResult(Path root, List<Path> files, List<Violation> violations, List<String> exceptions) {
            this.root = root;
            this.files = files;
            this.violations = violations;
            this.exceptions = exceptions;
        }
    }

    static final class CollectingListener implements AuditListener {
        final List<Violation> violations = new ArrayList<>();
        final List<String> exceptions = new ArrayList<>();

        @Override
        public void auditStarted(AuditEvent event) {
        }

        @Override
        public void auditFinished(AuditEvent event) {
        }

        @Override
        public void fileStarted(AuditEvent event) {
        }

        @Override
        public void fileFinished(AuditEvent event) {
        }

        @Override
        public void addError(AuditEvent event) {
            violations.add(new Violation(Paths.get(event.getFileName()), event.getLine(),
                    event.getSourceName(), event.getMessage()));
        }

        @Override
        public void addException(AuditEvent event, Throwable throwable) {
            exceptions.add(event.getFileName() + ": " + throwable);
        }
    }
}
