package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.json.CanonicalJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wave 4 RecoveryJournal round-trip, checksum tolerance, and lock tests. */
class RecoveryJournalTest {
    @TempDir
    Path tmp;

    @Test
    void writeAndReadRoundTrip() throws Exception {
        Path jf = tmp.resolve("test.jsonl");
        RecoveryJournal journal = new RecoveryJournal(jf);
        journal.writeHeader(RecoveryJournal.header("run-1", "aa", "bb", "cc"));
        journal.appendRecord(RecoveryJournal.record("run-1", "resource",
                RecoveryJournal.PLANNED, "artifact", "root", "app.jar", "old", "new"));
        journal.appendRecord(RecoveryJournal.record("run-1", "resource",
                RecoveryJournal.COMMITTED, "artifact", "root", "app.jar", "old", "new"));

        List<Map<String, Object>> lines = RecoveryJournal.readLines(jf);
        assertEquals(3, lines.size());
        assertEquals("header", lines.get(0).get("type"));
        assertEquals(RecoveryJournal.PLANNED, lines.get(1).get("state"));
        assertEquals(RecoveryJournal.COMMITTED, lines.get(2).get("state"));
    }

    @Test
    void tailCorruptionTolerated() throws Exception {
        Path jf = tmp.resolve("test.jsonl");
        RecoveryJournal journal = new RecoveryJournal(jf);
        journal.writeHeader(RecoveryJournal.header("run-1", "aa", "bb", "cc"));
        journal.appendRecord(RecoveryJournal.record("run-1", "resource",
                RecoveryJournal.PLANNED, "artifact", "root", "app.jar", "old", "new"));
        // corrupt the tail by appending garbage
        Files.writeString(jf, "BROKEN-LINE-NOT-JSON\n", java.nio.charset.StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);
        List<Map<String, Object>> lines = RecoveryJournal.readLines(jf);
        assertEquals(2, lines.size()); // garbage line dropped
    }

    @Test
    void missingFileThrows() {
        assertThrows(ArtifactPatchException.class,
                () -> RecoveryJournal.readLines(tmp.resolve("nonexistent.jsonl")));
    }

    @Test
    void fileLockAcquireAndRelease() throws Exception {
        Path root = tmp.resolve("dest");
        Files.createDirectories(root);
        try (var guard = FileLockGuard.acquire(root)) {
            assertTrue(Files.exists(guard.lockFile()));
        }
        // after release, re-acquire should succeed
        try (var guard2 = FileLockGuard.acquire(root)) {
            assertTrue(Files.exists(guard2.lockFile()));
        }
    }

    @Test
    void ownershipTableConflicts() {
        List<String> paths = List.of("app.jar", ".nop-artifact-patch/apply.lock");
        assertThrows(Exception.class, () -> OwnershipTable.validate(tmp, paths));
    }

    private static void assertEquals(int expected, int actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }

    private static void assertEquals(String expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
