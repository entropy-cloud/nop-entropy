package io.nop.artifactpatch.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Wave 9 Phase 3 CLI wiring (plan 2669 exit criterion): the {@code --stored}
 * create flag reaches the core writer and forces entries written by the patch
 * to STORED (§5.8 write-time method policy).
 */
class Wave9StoredCliTest {
    @TempDir
    Path tmp;

    private static void put(ZipOutputStream zos, String name, byte[] data, int method)
            throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(method);
        e.setTime(1000L);
        if (method == ZipEntry.STORED) {
            e.setSize(data.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(data);
            e.setCrc(crc.getValue());
        }
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private Path jar(String name, boolean withNew) throws Exception {
        Path p = tmp.resolve(name);
        byte[] a = "alpha".getBytes(StandardCharsets.UTF_8);
        byte[] c = "charlie".getBytes(StandardCharsets.UTF_8);
        // large unchanged payload keeps the entry-level diff cheaper than the
        // whole-jar replace (§6.5) so the add op path is exercised
        byte[] big = new byte[50_000];
        new java.util.Random(7).nextBytes(big);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            put(zos, "keep.txt", a, ZipEntry.DEFLATED);
            put(zos, "big.dat", big, ZipEntry.DEFLATED);
            if (withNew)
                put(zos, "new.txt", c, ZipEntry.DEFLATED);
        }
        return p;
    }

    @Test
    void createStoredFlagForcesPatchEntriesStoredEndToEnd() throws Exception {
        Path base = jar("base.jar", false);
        Path target = jar("target.jar", true);
        Path patch = tmp.resolve("patch.njp");
        int code = NopArtifactPatchMain.run(new String[]{
                "create", "--base", base.toString(), "--target", target.toString(),
                "-o", patch.toString(), "--stored"});
        assertEquals(0, code, "create --stored must exit 0");

        Path out = tmp.resolve("out.jar");
        int applyCode = NopArtifactPatchMain.run(new String[]{
                "apply", "--patch", patch.toString(), "--base", base.toString(),
                "--output", out.toString()});
        assertEquals(0, applyCode, "apply must exit 0");
        try (ZipFile zip = new ZipFile(out.toFile(), StandardCharsets.UTF_8)) {
            assertEquals(ZipEntry.STORED, zip.getEntry("new.txt").getMethod(),
                    "--stored forces the added entry STORED");
            assertEquals(ZipEntry.DEFLATED, zip.getEntry("keep.txt").getMethod(),
                    "unchanged entries keep their original method");
        }
    }
}
