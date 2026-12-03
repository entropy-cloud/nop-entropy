package io.nop.ib.cli;

import io.nop.ib.model.IbModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2601 Phase 4: the exit-2 missing-class retry may re-execute ONLY the
 * missing classes when it can prove Maven test-compile changed nothing outside
 * their bytecode — otherwise it must fall back to the full-list retry (the
 * pre-2601 behavior). Pins cover the gate's local-change semantics AND the
 * partial-retry merge semantics (counts add, raw failure details preserved).
 */
class TestMissingClassPartialRetry {

    @TempDir
    Path dir;

    private IbModule moduleWithTestDir(Path testDir) {
        IbModule m = new IbModule();
        m.setTestOutputDir(testDir.toString());
        return m;
    }

    /** missingClassesOf extracts from the fork summary; null when absent/empty. */
    @Test
    void missingClassesOfExtractsList() {
        assertEquals(List.of("a.b.C", "a.b.D"),
                TestCommand.missingClassesOf(Map.of("missingClasses", List.of("a.b.C", "a.b.D"))));
        assertNull(TestCommand.missingClassesOf(Map.of("tests", 3)));
        assertNull(TestCommand.missingClassesOf(Map.of("missingClasses", List.of())));
    }

    @Test
    void gateTrue_whenOnlyMissingClassBytecodeChanged() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("Executed.class"), "v1");
        Files.writeString(td.resolve("Missing.class"), "absent");
        IbModule mod = moduleWithTestDir(td.getParent());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        // Maven test-compile generated the missing class only
        Files.writeString(td.resolve("Missing.class"), "compiled");
        assertTrue(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateTrue_whenNestedClassOfMissingChanged() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("Executed.class"), "v1");
        IbModule mod = moduleWithTestDir(td.getParent());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        // nested class of the missing top-level class appears
        Files.writeString(td.resolve("Missing$Nested.class"), "compiled");
        assertTrue(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenExecutedClassBytecodeChanged() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("Executed.class"), "v1");
        Files.writeString(td.resolve("Missing.class"), "absent");
        IbModule mod = moduleWithTestDir(td.getParent());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        // annotation processors re-ran and changed an ALREADY-EXECUTED class:
        // first-fork results are stale → must fall back to full rerun
        Files.writeString(td.resolve("Missing.class"), "compiled");
        Files.writeString(td.resolve("Executed.class"), "v2");
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenExecutedClassDeleted() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("Executed.class"), "v1");
        Files.writeString(td.resolve("Missing.class"), "absent");
        IbModule mod = moduleWithTestDir(td.getParent());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        Files.delete(td.resolve("Executed.class"));
        Files.writeString(td.resolve("Missing.class"), "compiled");
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenMainClassChanged() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Path md = Files.createDirectories(dir.resolve("classes/io"));
        Files.writeString(md.resolve("Main.class"), "m1");
        Files.writeString(td.resolve("Missing.class"), "absent");
        IbModule mod = moduleWithTestDir(td.getParent());
        mod.setOutputDir(md.getParent().toString());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        // test-compile rebuilt a MAIN class — first-fork results may be stale
        Files.writeString(td.resolve("Missing.class"), "compiled");
        Files.writeString(md.resolve("Main.class"), "m2");
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));

        // and with an unchanged main class the gate stays true
        Files.writeString(md.resolve("Main.class"), "m1");
        assertTrue(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenNoSnapshotOrNoMissing() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        IbModule mod = moduleWithTestDir(td.getParent());
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, null, List.of("io.Missing")));
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of()));
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, null));
    }

    @Test
    void snapshotNull_whenNoTestOutputDir() {
        assertNull(TestCommand.snapshotTestClassHashes(new IbModule()));
    }

    // ------------------------------------------------------------------
    // partial-retry merge semantics (closure audit Finding 3): counts add,
    // raw failure entries concatenate in fork order with stackTrace intact.
    // ------------------------------------------------------------------

    @Test
    void mergedRetrySummary_addsCounts_andPreservesRawFailures() {
        Map<String, Object> first = Map.of(
                "tests", 5, "failures", 1, "skipped", 1,
                "failed", List.of(Map.of("class", "a.A", "method", "m1", "type", "t",
                        "message", "x", "stackTrace", "st1")));
        Map<String, Object> second = Map.of(
                "tests", 3, "failures", 2, "skipped", 2,
                "failed", List.of(
                        Map.of("class", "b.B", "method", "m2", "type", "t2",
                                "message", "y", "stackTrace", "st2"),
                        Map.of("class", "c.C", "method", "m3", "type", "t3",
                                "message", "z", "stackTrace", "st3")));

        Map<String, Object> merged = TestCommand.mergedRetrySummary(first, second);
        assertEquals(8, ((Number) merged.get("tests")).intValue(), "counts add: 5+3");
        assertEquals(3, ((Number) merged.get("failures")).intValue(), "1+2");
        assertEquals(3, ((Number) merged.get("skipped")).intValue(), "1+2");
        List<?> failed = (List<?>) merged.get("failed");
        assertEquals(3, failed.size(), "all raw failure entries preserved");
        assertEquals("st1", ((Map<?, ?>) failed.get(0)).get("stackTrace"),
                "stackTrace intact from the first fork");
        assertEquals("st3", ((Map<?, ?>) failed.get(2)).get("stackTrace"),
                "stackTrace intact from the retry fork, fork order kept");
    }

    @Test
    void mergedRetrySummary_emptySides_treatMissingAsZero() {
        Map<String, Object> merged = TestCommand.mergedRetrySummary(
                Map.of("tests", 4, "failures", 0, "skipped", 0),
                Map.of());
        assertEquals(4, ((Number) merged.get("tests")).intValue());
        assertEquals(0, ((Number) merged.get("failures")).intValue());
        assertEquals(0, ((Number) merged.get("skipped")).intValue());
        assertEquals(List.of(), merged.get("failed"));
    }
}
