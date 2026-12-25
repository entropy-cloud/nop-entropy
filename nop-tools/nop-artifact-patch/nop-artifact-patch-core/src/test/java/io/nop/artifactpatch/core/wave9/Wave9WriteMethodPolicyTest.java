package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.splice.JarSplicer;
import io.nop.artifactpatch.core.splice.WriteMethods;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 3: the §5.8 write-time method decision table lives in exactly
 * one place ({@link WriteMethods}) and the writer's STORED path is strictly
 * two-pass: local header carries size/CRC32 before the data and no data
 * descriptor is emitted (design §7.4).
 */
class Wave9WriteMethodPolicyTest {
    @TempDir
    Path tmp;

    private static final List<String> BOOT_LIB = List.of("BOOT-INF/lib");
    private static final List<String> WAR_LIBS = List.of("WEB-INF/lib", "WEB-INF/lib-provided");

    // ---- §5.8 decision table (single function, plan 2669 Phase 3 item b) ----

    @Test
    void addDefaultsDeflatedExceptAlreadyCompressed() {
        assertEquals(ZipEntry.DEFLATED, WriteMethods.decideMethod(
                "add", "notes.txt", ZipEntry.DEFLATED, false, false, List.of()));
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "add", "logo.png", ZipEntry.DEFLATED, false, false, List.of()));
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "add", "dump.gz", ZipEntry.DEFLATED, false, false, List.of()));
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "add", "font.woff2", ZipEntry.DEFLATED, false, false, List.of()));
        // any NESTED-identified entry (zip content) defaults STORED
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "add", "payload.bin", ZipEntry.DEFLATED, false, true, List.of()));
    }

    @Test
    void replaceKeepsBaseMethodAndNestedUsesRecordedDecision() {
        assertEquals(ZipEntry.DEFLATED, WriteMethods.decideMethod(
                "replace", "a.txt", ZipEntry.DEFLATED, false, false, List.of()));
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "replace", "s.bin", ZipEntry.STORED, false, false, List.of()));
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "nested", "lib/x.jar", ZipEntry.DEFLATED, true, true, List.of()));
        assertEquals(ZipEntry.DEFLATED, WriteMethods.decideMethod(
                "nested", "lib/x.jar", ZipEntry.DEFLATED, false, true, List.of()));
        // recorded stored flag (--stored forcing, v1 op field) overrides
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "replace", "a.txt", ZipEntry.DEFLATED, true, false, List.of()));
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "add", "notes.txt", ZipEntry.DEFLATED, true, false, List.of()));
    }

    @Test
    void libRootEnforcementWinsInEveryOpForm() {
        for (String kind : new String[] {"add", "replace", "nested"})
            assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                    kind, "BOOT-INF/lib/new.jar", ZipEntry.DEFLATED, false, true, BOOT_LIB),
                    "lib-root enforcement must force STORED for " + kind);
        // war: second lib root WEB-INF/lib-provided is enforced too
        assertEquals(ZipEntry.STORED, WriteMethods.decideMethod(
                "add", "WEB-INF/lib-provided/new.jar", ZipEntry.DEFLATED, false, true,
                WAR_LIBS));
        // constraint applies only to direct children of the lib root
        assertEquals(ZipEntry.DEFLATED, WriteMethods.decideMethod(
                "add", "notes.txt", ZipEntry.DEFLATED, false, false, BOOT_LIB));
        assertFalse(WriteMethods.directlyUnderLibRoot("BOOT-INF/lib/sub/x.jar", BOOT_LIB));
        assertTrue(WriteMethods.directlyUnderLibRoot("BOOT-INF/lib/x.jar", BOOT_LIB));
        assertTrue(WriteMethods.directlyUnderLibRoot("WEB-INF/lib-provided/x.jar", WAR_LIBS));
    }

    // ---- STORED two-pass write: local header size/CRC, no data descriptor ----

    @Test
    void storedWriteCarriesSizeCrcInLocalHeaderWithoutDataDescriptor() throws Exception {
        byte[] payload = "stored-payload-0123456789".getBytes(StandardCharsets.UTF_8);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(payload);

        Path out = tmp.resolve("stored.jar");
        try (var zos = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(out), StandardCharsets.UTF_8)) {
            JarSplicer.writeEntry(zos, "s.bin", 1000L, ZipEntry.STORED,
                    () -> new java.io.ByteArrayInputStream(payload));
            zos.finish();
        }

        // ZipFile contract: method STORED, size and CRC correct
        try (ZipFile zip = new ZipFile(out.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8)) {
            ZipEntry e = zip.getEntry("s.bin");
            assertEquals(ZipEntry.STORED, e.getMethod());
            assertEquals(payload.length, e.getSize());
            assertEquals(crc.getValue(), e.getCrc());
        }

        // raw local header: method 0, data-descriptor flag (bit 3) clear,
        // size/CRC written BEFORE the data (two-pass §7.4 contract)
        byte[] raw = Files.readAllBytes(out);
        assertEquals(0x04034b50, intAt(raw, 0), "local header signature");
        assertEquals(ZipEntry.STORED, shortAt(raw, 8), "local header method");
        assertEquals(0, shortAt(raw, 6) & 0x8, "no data descriptor flag");
        assertEquals(crc.getValue(), intAt(raw, 14) & 0xFFFFFFFFL, "local header crc");
        assertEquals(payload.length, intAt(raw, 18), "local header compressed size");
        assertEquals(payload.length, intAt(raw, 22), "local header uncompressed size");
    }

    @Test
    void canonicalStoredProfileProducesAllStoredEntries() throws Exception {
        Path out = JarSplicer.canonical(Map.of(
                "a.txt", "alpha".getBytes(StandardCharsets.UTF_8),
                "b.bin", new byte[] {1, 2, 3, 4}), true);
        try (ZipFile zip = new ZipFile(out.toFile(), ZipFile.OPEN_READ, StandardCharsets.UTF_8)) {
            assertEquals(ZipEntry.STORED, zip.getEntry("a.txt").getMethod());
            assertEquals(ZipEntry.STORED, zip.getEntry("b.bin").getMethod());
        }
    }

    private static int shortAt(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int intAt(byte[] b, int off) {
        int v = 0;
        for (int i = 3; i >= 0; i--)
            v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }
}
