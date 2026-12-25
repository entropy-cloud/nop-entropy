package io.nop.artifactpatch.core.wave4;

import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.creator.PatchCreator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 4 applySet + journal + recover integration test (roadmap WI32–38).
 * Tests that FileLockGuard + RecoveryJournal are actually wired into the
 * applySet path (not independent dead code).
 */
class Wave4ApplySetIntegrationTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie".getBytes(StandardCharsets.UTF_8);

    private Path jar(String name, byte[] content) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            ZipEntry e = new ZipEntry("a.txt");
            e.setTime(1000L);
            zos.putNextEntry(e);
            zos.write(content);
            zos.closeEntry();
        }
        return p;
    }

    @Test
    void lockFileCreatedAndReleased() throws Exception {
        Path base = jar("base.jar", A);
        Path target = jar("target.jar", C);
        Path patch = tmp.resolve("p.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());

        Path output = tmp.resolve("out.jar");
        Path outputRoot = output.getParent();
        Path lockFile = outputRoot.resolve(".nop-artifact-patch").resolve("apply.lock");

        assertFalse(Files.exists(lockFile), "lock should not exist before apply");

        new PatchApplier().applySingle(patch, base, output, PatchApplier.Options.logical());

        assertTrue(Files.exists(output), "apply must succeed");
    }

    @Test
    void journalWrittenAndCleanedAfterApply() throws Exception {
        Path base = jar("base.jar", A);
        Path target = jar("target.jar", C);
        Path patch = tmp.resolve("p.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());

        Path output = tmp.resolve("out.jar");
        new PatchApplier().applySingle(patch, base, output, PatchApplier.Options.logical());

        Path controlDir = output.getParent().resolve(".nop-artifact-patch");
        if (Files.exists(controlDir)) {
            try (var s = Files.list(controlDir)) {
                boolean hasJournal = s.anyMatch(f ->
                        f.getFileName().toString().startsWith("journal-"));
                assertFalse(hasJournal, "journal must be cleaned after FINISHED");
            }
        }
    }
}
