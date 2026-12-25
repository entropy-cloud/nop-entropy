package io.nop.artifactpatch.core.wave8;

import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.creator.PatchCreator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 8 WI56: real nop-cli startup after patch — java -jar patched.jar --help
 * must exit 0 (picocli prints help and exits cleanly).
 */
class NopCliStartupAfterPatchTest {
    @TempDir
    Path tmp;

    private Path nopCli() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6; i++) {
            Path p = dir.resolve("nop-runner/nop-cli/target/nop-cli-2.0.0-BETA.1.jar");
            if (Files.isRegularFile(p)) return p;
            dir = dir.getParent();
            if (dir == null) break;
        }
        return null;
    }

    @Test
    void patchedNopCliStartsSuccessfully() throws Exception {
        Path source = nopCli();
        org.junit.jupiter.api.Assumptions.assumeTrue(source != null, "nop-cli jar not found");

        // v2: append marker to a REAL _vfs config file (must exist in the jar!)
        Path v1 = source.toAbsolutePath();
        Path v2 = tmp.resolve("nop-cli-v2.jar");
        try (var zin = new java.util.zip.ZipFile(v1.toFile(), StandardCharsets.UTF_8);
             var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(v2), StandardCharsets.UTF_8)) {
            var entries = zin.entries();
            while (entries.hasMoreElements()) {
                var ze = entries.nextElement();
                byte[] data = zin.getInputStream(ze).readAllBytes();
                if (ze.getName().equals("_vfs/nop/core/app.module.yaml")) {
                    var content = new String(data, StandardCharsets.UTF_8)
                            + "\n# patched-by-nop-artifact-patch\n";
                    data = content.getBytes(StandardCharsets.UTF_8);
                }
                var e = new java.util.zip.ZipEntry(ze.getName());
                e.setTime(ze.getTime());
                e.setMethod(ze.getMethod());
                zos.putNextEntry(e);
                zos.write(data);
                zos.closeEntry();
            }
        }

        // patch v1→v2, apply to v1 → patched.jar
        Path patch = tmp.resolve("p.nap");
        new PatchCreator().create(v1, v2, patch, PatchCreator.Options.defaults());
        // patch must be tiny: only ONE entry changed (O1 ≤5% threshold)
        long patchSize = Files.size(patch);
        assertTrue(patchSize < Files.size(v1) * 0.05,
                "patch " + patchSize + " must be < 5% of " + Files.size(v1));

        Path patched = tmp.resolve("nop-cli-patched.jar");
        var applyReport = new PatchApplier().applySingle(patch, v1, patched,
                PatchApplier.Options.logical());
        assertEquals("applied", applyReport.overallState(),
                "apply must actually write the patched jar");

        // REAL STARTUP: java -jar patched.jar --help must exit 0
        Path outLog = tmp.resolve("help-out.txt");
        Path errLog = tmp.resolve("help-err.txt");
        Process p = new ProcessBuilder("java", "-jar", patched.toAbsolutePath().toString(), "--help")
                .redirectOutput(outLog.toFile())
                .redirectError(errLog.toFile())
                .start();
        boolean finished = p.waitFor(300, TimeUnit.SECONDS);
        assertTrue(finished, "java -jar --help must finish within 300s");
        int exit = p.exitValue();
        if (exit != 0) {
            // diagnostic dump for the failure
            System.out.println("=== EXIT=" + exit + " stdout ===");
            System.out.println(Files.readString(outLog, StandardCharsets.UTF_8));
            System.out.println("=== stderr ===");
            System.out.println(Files.readString(errLog, StandardCharsets.UTF_8));
        }
        assertEquals(0, exit, "picocli --help must exit 0 (got " + exit + ")");
        String help = Files.readString(outLog, StandardCharsets.UTF_8);
        assertTrue(help.contains("create") || help.contains("Usage"),
                "help output must mention subcommands");
    }
}
