package io.nop.artifactpatch.core.wave4;

import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Wave 4 applySet + journal + recover single-artifact e2e (roadmap WI32/WI38 subset). */
class Wave4ApplySetTest {
    @TempDir
    Path tmp;

    static final byte[] A = "content-a-1234567890".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "content-c-modified".getBytes(StandardCharsets.UTF_8);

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

    private String logicalOf(Path jar) throws Exception {
        return LogicalDigester.containerLogical(new JarScanner().scan(jar));
    }

    @Test
    void applySetSingleArtifactEndToEnd() throws Exception {
        Path base = jar("base.jar", A);
        Path target = jar("target.jar", C);
        Path patch = tmp.resolve("p.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());

        Path output = tmp.resolve("output.jar");
        var report = new PatchApplier().applySingle(patch, base, output,
                PatchApplier.Options.logical());
        assertEquals("applied", report.overallState());

        // logical equality
        assertEquals(logicalOf(target), logicalOf(output));

        // idempotent re-apply
        var report2 = new PatchApplier().applySingle(patch, output,
                tmp.resolve("out2.jar"), PatchApplier.Options.logical());
        assertEquals("already-applied", report2.overallState());
    }

    @Test
    void applySetDryRunDoesNotWrite() throws Exception {
        Path base = jar("b.jar", A);
        Path target = jar("t.jar", C);
        Path patch = tmp.resolve("d.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());

        Path output = tmp.resolve("dry-out.jar");
        var report = new PatchApplier().applySingle(patch, base, output,
                PatchApplier.Options.dryRun(PatchApplier.Mode.LOGICAL));
        assertTrue(report.dryRun());
        assertFalse(Files.exists(output));
    }
}
