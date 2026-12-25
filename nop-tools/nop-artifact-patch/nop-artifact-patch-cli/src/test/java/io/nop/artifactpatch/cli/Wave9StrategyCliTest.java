package io.nop.artifactpatch.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 4 CLI wiring (plan 2669 exit criteria): {@code --strategy-config}
 * and {@code --mode=upgrade} reach the core creators. Delete deny fails create
 * (policy violation); upgrade mode creates the patch and prints explicit
 * deletion warnings to stderr (WI55: deletions are never silent).
 */
class Wave9StrategyCliTest {
    @TempDir
    Path tmp;

    private static void put(ZipOutputStream zos, String name, byte[] data) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private Path jar(String name, boolean withGone) throws Exception {
        Path p = tmp.resolve(name);
        byte[] a = "alpha".getBytes(StandardCharsets.UTF_8);
        byte[] c = "charlie-gone".getBytes(StandardCharsets.UTF_8);
        // large unchanged payload keeps the §6.5 artifact-level cost decision
        // on the diff strategy (upgrade mode must not fall into replace-all)
        byte[] big = new byte[50_000];
        new java.util.Random(13).nextBytes(big);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            put(zos, "keep.txt", a);
            put(zos, "big.bin", big);
            if (withGone)
                put(zos, "gone.txt", c);
        }
        return p;
    }

    private Path config(String name, String json) throws Exception {
        Path p = tmp.resolve(name);
        Files.write(p, json.getBytes(StandardCharsets.UTF_8));
        return p;
    }

    @Test
    void strategyConfigDeleteDenyFailsCreate() throws Exception {
        Path base = jar("base.jar", true);
        Path target = jar("target.jar", false);
        Path cfg = config("deny.json",
                "{\"rules\": [{\"match\": \"gone.txt\", \"delete\": \"deny\"}]}");
        Path patch = tmp.resolve("patch.njp");
        int code = NopArtifactPatchMain.run(new String[]{
                "create", "--base", base.toString(), "--target", target.toString(),
                "-o", patch.toString(), "--strategy-config", cfg.toString()});
        assertNotEquals(0, code, "delete-deny create must fail");
        assertFalse(Files.exists(patch), "no partial output on policy violation");
    }

    @Test
    void upgradeModeCreatesPatchAndWarnsAboutDeletion() throws Exception {
        Path base = jar("up-base.jar", true);
        Path target = jar("up-target.jar", false);
        Path patch = tmp.resolve("up.njp");
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = NopArtifactPatchMain.run(new String[]{
                "create", "--base", base.toString(), "--target", target.toString(),
                "-o", patch.toString(), "--mode", "upgrade"},
                new java.io.PrintStream(new ByteArrayOutputStream()),
                new java.io.PrintStream(errBuf));
        assertEquals(0, code, "upgrade create must succeed");
        assertTrue(Files.exists(patch));
        String errText = errBuf.toString(StandardCharsets.UTF_8);
        assertTrue(errText.contains("WARNING") && errText.contains("gone.txt"),
                "stderr must carry the deletion warning: " + errText);

        // upgrade patch applies cleanly without any config (self-describing ops)
        Path out = tmp.resolve("up-out.jar");
        int applyCode = NopArtifactPatchMain.run(new String[]{
                "apply", "--patch", patch.toString(), "--base", base.toString(),
                "--output", out.toString()});
        assertEquals(0, applyCode, "apply must exit 0");
        try (var zip = new java.util.zip.ZipFile(out.toFile(), StandardCharsets.UTF_8)) {
            assertTrue(zip.getEntry("keep.txt") != null);
            assertTrue(zip.getEntry("gone.txt") == null, "deletion must be applied");
        }
    }

    @Test
    void upgradeModeRejectsReplaceAll() throws Exception {
        Path base = jar("ra-base.jar", false);
        Path target = jar("ra-target.jar", true);
        Path patch = tmp.resolve("ra.njp");
        int code = NopArtifactPatchMain.run(new String[]{
                "create", "--base", base.toString(), "--target", target.toString(),
                "-o", patch.toString(), "--mode", "upgrade", "--prefer-replace-all"});
        assertNotEquals(0, code, "upgrade mode must reject replace-all");
        assertFalse(Files.exists(patch));
    }
}
