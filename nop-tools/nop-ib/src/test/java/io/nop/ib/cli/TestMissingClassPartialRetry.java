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
 * pre-2601 behavior). These pins cover the gate's local-change semantics.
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
        Files.writeString(td.resolve("io/Executed.class"), "v1");
        Files.writeString(td.resolve("io/Missing.class"), "absent");
        Map<String, String> before = TestCommand.snapshotTestClassHashes(moduleWithTestDir(td.getParent().getParent()));

        // Maven test-compile generated the missing class only
        Files.writeString(td.resolve("io/Missing.class"), "compiled");
        assertTrue(TestCommand.testClassesChangedOnlyFor(
                moduleWithTestDir(td.getParent().getParent()), before, List.of("io.Missing")));
    }

    @Test
    void gateTrue_whenNestedClassOfMissingChanged() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("io/Executed.class"), "v1");
        Map<String, String> before = TestCommand.snapshotTestClassHashes(moduleWithTestDir(td.getParent().getParent()));

        // nested class of the missing top-level class appears
        Files.writeString(td.resolve("io/Missing$Nested.class"), "compiled");
        assertTrue(TestCommand.testClassesChangedOnlyFor(
                moduleWithTestDir(td.getParent().getParent()), before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenExecutedClassBytecodeChanged() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("io/Executed.class"), "v1");
        Files.writeString(td.resolve("io/Missing.class"), "absent");
        IbModule mod = moduleWithTestDir(td.getParent().getParent());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        // annotation processors re-ran and changed an ALREADY-EXECUTED class:
        // first-fork results are stale → must fall back to full rerun
        Files.writeString(td.resolve("io/Missing.class"), "compiled");
        Files.writeString(td.resolve("io/Executed.class"), "v2");
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenExecutedClassDeleted() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        Files.writeString(td.resolve("io/Executed.class"), "v1");
        Files.writeString(td.resolve("io/Missing.class"), "absent");
        IbModule mod = moduleWithTestDir(td.getParent().getParent());
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);

        Files.delete(td.resolve("io/Executed.class"));
        Files.writeString(td.resolve("io/Missing.class"), "compiled");
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of("io.Missing")));
    }

    @Test
    void gateFalse_whenNoSnapshotOrNoMissing() throws Exception {
        Path td = Files.createDirectories(dir.resolve("test-classes/io"));
        IbModule mod = moduleWithTestDir(td.getParent().getParent());
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, null, List.of("io.Missing")));
        Map<String, String> before = TestCommand.snapshotTestClassHashes(mod);
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, List.of()));
        assertFalse(TestCommand.testClassesChangedOnlyFor(mod, before, null));
    }

    @Test
    void snapshotNull_whenNoTestOutputDir() {
        assertNull(TestCommand.snapshotTestClassHashes(new IbModule()));
    }
}
