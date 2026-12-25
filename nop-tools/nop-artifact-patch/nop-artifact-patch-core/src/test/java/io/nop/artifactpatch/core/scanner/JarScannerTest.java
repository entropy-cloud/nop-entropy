package io.nop.artifactpatch.core.scanner;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JarScannerTest {
    @TempDir
    Path tmp;

    private Path jar(String name, JarWriter w) throws IOException {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            w.write(zos);
        }
        return p;
    }

    interface JarWriter {
        void write(ZipOutputStream zos) throws IOException;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data, int method, long time)
            throws IOException {
        ZipEntry e = new ZipEntry(name);
        if (time >= 0)
            e.setTime(time);
        if (data == null && name.endsWith("/")) {
            zos.putNextEntry(e); // directory entry: default method, no payload
            zos.closeEntry();
            return;
        }
        e.setMethod(method);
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

    private static final byte[] A = "alpha-content".getBytes(StandardCharsets.UTF_8);
    private static final byte[] B = "bravo-content-1234567890".getBytes(StandardCharsets.UTF_8);

    @Test
    void scansEntriesWithRawDigests() throws IOException {
        Path p = jar("a.jar", zos -> {
            put(zos, "a.txt", A, ZipEntry.DEFLATED, -1);
            put(zos, "dir/b.txt", B, ZipEntry.DEFLATED, -1);
        });
        ContainerView v = new JarScanner().scan(p);
        assertEquals(2, v.entries().size());
        EntryRecord a = v.entry("a.txt");
        assertEquals(A.length, a.size());
        assertEquals(a.rawSha256(), a.logical()); // FILE: logical == raw
        assertTrue(v.uncompressedTotal() > 0);
        assertEquals(64, v.fileRawSha256().length());
    }

    @Test
    void logicalIdentitySurvivesReorderRecompressRetimeAndDirectories() throws IOException {
        Path p1 = jar("v1.jar", zos -> {
            put(zos, "a.txt", A, ZipEntry.DEFLATED, 1_000_000_000L);
            put(zos, "b.txt", B, ZipEntry.DEFLATED, 1_000_000_000L);
        });
        Path p2 = jar("v2.jar", zos -> { // different order, method, time, extra dir entry
            put(zos, "b.txt", B, ZipEntry.STORED, 999L);
            put(zos, "zz-dir/", null, ZipEntry.STORED, 999L);
            put(zos, "a.txt", A, ZipEntry.STORED, 999L);
        });
        ContainerView v1 = new JarScanner().scan(p1);
        ContainerView v2 = new JarScanner().scan(p2);
        assertEquals(LogicalDigester.containerLogical(v1), LogicalDigester.containerLogical(v2));
        // but raw file bytes differ, so fileRaw must differ
        assertNotEquals(v1.fileRawSha256(), v2.fileRawSha256());
    }

    @Test
    void contentChangeChangesLogical() throws IOException {
        Path p1 = jar("x.jar", zos -> put(zos, "a.txt", A, ZipEntry.DEFLATED, -1));
        Path p2 = jar("y.jar", zos -> put(zos, "a.txt", B, ZipEntry.DEFLATED, -1));
        assertNotEquals(LogicalDigester.containerLogical(new JarScanner().scan(p1)),
                LogicalDigester.containerLogical(new JarScanner().scan(p2)));
    }

    @Test
    void duplicateEntryRejected() throws IOException {
        // ZipOutputStream forbids duplicates, so the jar with a duplicate entry
        // is written manually (two local headers + central directory, STORED).
        Path p = tmp.resolve("dup.jar");
        writeZipRaw(p, List.of(
                Map.entry("a.txt", A),
                Map.entry("a.txt", B)));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> new JarScanner().scan(p));
        assertEquals(ArtifactPatchErrors.ENTRY_DUPLICATE, e.getErrorCode());
    }

    /** Minimal STORED-only zip writer (little-endian fields) that allows duplicate names. */
    private static void writeZipRaw(Path target, List<Map.Entry<String, byte[]>> entries)
            throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream central = new java.io.ByteArrayOutputStream();
        int[] off = {0};
        int[] centralStart = {0};
        int n = entries.size();
        int[] idx = {0};
        java.util.Map<Integer, Integer> offsets = new java.util.HashMap<>();
        for (Map.Entry<String, byte[]> en : entries) {
            byte[] name = en.getKey().getBytes(StandardCharsets.UTF_8);
            byte[] data = en.getValue();
            long crc = crc32(data);
            offsets.put(idx[0], off[0]);
            w32(out, 0x04034b50); w16(out, 20); w16(out, 0); w16(out, 0);
            w16(out, 0); w16(out, 0);
            w32(out, crc); w32(out, data.length); w32(out, data.length);
            w16(out, name.length); w16(out, 0);
            out.write(name); out.write(data);
            off[0] += 30 + name.length + data.length;
            idx[0]++;
        }
        centralStart[0] = off[0];
        for (int i = 0; i < n; i++) {
            byte[] name = entries.get(i).getKey().getBytes(StandardCharsets.UTF_8);
            byte[] data = entries.get(i).getValue();
            long crc = crc32(data);
            w32(central, 0x02014b50); w16(central, 20); w16(central, 20); w16(central, 0); w16(central, 0);
            w16(central, 0); w16(central, 0);
            w32(central, crc); w32(central, data.length); w32(central, data.length);
            w16(central, name.length); w16(central, 0); w16(central, 0); w16(central, 0);
            w16(central, 0); w32(central, 0); w32(central, offsets.get(i));
            central.write(name);
        }
        out.write(central.toByteArray());
        w32(out, 0x06054b50); w16(out, 0); w16(out, 0); w16(out, n); w16(out, n);
        w32(out, central.size()); w32(out, centralStart[0]); w16(out, 0);
        Files.write(target, out.toByteArray());
    }

    private static long crc32(byte[] data) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data);
        return crc.getValue();
    }

    private static void w16(java.io.ByteArrayOutputStream out, int v) {
        out.write(v & 0xff);
        out.write((v >>> 8) & 0xff);
    }

    private static void w32(java.io.ByteArrayOutputStream out, long v) {
        out.write((int) (v & 0xff));
        out.write((int) ((v >>> 8) & 0xff));
        out.write((int) ((v >>> 16) & 0xff));
        out.write((int) ((v >>> 24) & 0xff));
    }

    @Test
    void unsafePathsRejected() throws Exception {
        for (String bad : new String[]{"../evil.txt", "/abs.txt", "back\\slash.txt",
                "a/../b.txt", "a//b.txt"}) {
            Path p = tmp.resolve("bad-" + Integer.toHexString(bad.hashCode()) + ".jar");
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
                put(zos, bad, A, ZipEntry.DEFLATED, -1);
            }
            ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                    () -> new JarScanner().scan(p), "expected rejection for " + bad);
            assertEquals(ArtifactPatchErrors.ENTRY_PATH_UNSAFE, e.getErrorCode(), bad);
        }
    }

    @Test
    void nestedJarIdentityIsRecursive() throws IOException {
        Path inner1 = jar("inner1.jar", zos -> put(zos, "i.txt", A, ZipEntry.DEFLATED, -1));
        Path inner2 = jar("inner2.jar", zos -> put(zos, "i.txt", A, ZipEntry.DEFLATED, 42L));
        // two parents embedding byte-different but logically-equal inner jars
        Path outer1 = jar("outer1.jar", zos -> put(zos, "lib/inner.jar",
                Files.readAllBytes(inner1), ZipEntry.DEFLATED, -1));
        Path outer2 = jar("outer2.jar", zos -> put(zos, "lib/inner.jar",
                Files.readAllBytes(inner2), ZipEntry.DEFLATED, -1));
        ContainerView v1 = new JarScanner().scan(outer1);
        ContainerView v2 = new JarScanner().scan(outer2);
        assertEquals(LogicalDigester.containerLogical(v1), LogicalDigester.containerLogical(v2));
        EntryRecord nested = v1.entry("lib/inner.jar");
        assertTrue(nested.isNested());
        assertNotEquals(nested.rawSha256(), nested.logical());
        // child logical digest equals the inner jar's own containerLogical
        assertEquals(LogicalDigester.containerLogical(new JarScanner().scan(inner1)),
                nested.logical());
    }

    @Test
    void depthLimitRejected() throws IOException {
        Path deepest = jar("l0.jar", zos -> put(zos, "f.txt", A, ZipEntry.DEFLATED, -1));
        Path cur = deepest;
        for (int i = 0; i < 6; i++) {
            final Path inner = cur;
            cur = jar("l" + (i + 1) + ".jar", zos -> put(zos, "n.jar",
                    Files.readAllBytes(inner), ZipEntry.DEFLATED, -1));
        }
        final Path target = cur;
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new JarScanner().scan(target));
        assertEquals(ArtifactPatchErrors.LIMIT_DEPTH, e.getErrorCode());
    }

    @Test
    void corruptedNestedRejected() throws IOException {
        // a recognized nested container (PK magic) that cannot be parsed
        Path valid = jar("valid.jar", zos -> {
            put(zos, "x.txt", B, ZipEntry.DEFLATED, -1);
            put(zos, "y.txt", A, ZipEntry.DEFLATED, -1);
        });
        byte[] bytes = Files.readAllBytes(valid);
        byte[] truncated = java.util.Arrays.copyOf(bytes, bytes.length - 40); // cuts central directory
        Path p = jar("bad-nested.jar", zos -> put(zos, "lib/x.jar", truncated, ZipEntry.DEFLATED, -1));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> new JarScanner().scan(p));
        assertEquals(ArtifactPatchErrors.NESTED_INVALID, e.getErrorCode());
    }

    @Test
    void emptyZipHasEmptyLogicalDomain() throws IOException {
        Path p = jar("empty.jar", zos -> {
        });
        ContainerView v = new JarScanner().scan(p);
        assertEquals(0, v.entries().size());
        assertEquals(64, LogicalDigester.containerLogical(v).length());
    }

    @Test
    void compressionRatioBombRejected() throws IOException {
        // 2 MiB of zeros deflates to ~2 KiB: ratio far over the 1000:1 budget
        byte[] zeros = new byte[2 << 20];
        Path p = jar("bomb.jar", zos -> put(zos, "zero.bin", zeros, ZipEntry.DEFLATED, -1));
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class, () -> new JarScanner().scan(p));
        assertEquals(ArtifactPatchErrors.LIMIT_RATIO, e.getErrorCode());
    }

    @Test
    void nestedDetectedByContentWithoutArchiveSuffix() throws IOException {
        // design §3.3: content decides nesting, not the name — a renamed nested
        // container (payload.bin) and a .zip-suffixed one both become NESTED
        Path inner = jar("inner.jar", zos -> put(zos, "i.txt", A, ZipEntry.DEFLATED, -1));
        Path p = jar("outer.jar", zos -> {
            put(zos, "data/payload.bin", Files.readAllBytes(inner), ZipEntry.DEFLATED, -1);
            put(zos, "lib/x.zip", Files.readAllBytes(inner), ZipEntry.DEFLATED, -1);
            put(zos, "notes.txt", B, ZipEntry.DEFLATED, -1);
        });
        ContainerView v = new JarScanner().scan(p);
        assertTrue(v.entry("data/payload.bin").isNested());
        assertTrue(v.entry("lib/x.zip").isNested());
        assertEquals(LogicalDigester.containerLogical(new JarScanner().scan(inner)),
                v.entry("data/payload.bin").logical());
        assertEquals(v.entry("notes.txt").rawSha256(), v.entry("notes.txt").logical());
    }

    @Test
    void archiveSuffixWithoutZipMagicRejected() throws IOException {
        // any archive suffix (.jar/.war/.zip/.ear/.jmod) without zip magic is
        // NJP-NESTED-INVALID, not a plain file (design §3.3)
        Path p = jar("fake.jar", zos -> {
            put(zos, "lib/fake.jar", "definitely not a zip".getBytes(StandardCharsets.UTF_8),
                    ZipEntry.DEFLATED, -1);
            put(zos, "weird.ear", "also not a zip".getBytes(StandardCharsets.UTF_8),
                    ZipEntry.DEFLATED, -1);
        });
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new JarScanner().scan(p));
        assertEquals(ArtifactPatchErrors.NESTED_INVALID, e.getErrorCode());
    }

    @Test
    void realSampleRegressionWhenPresent() throws IOException {
        Path sample = Path.of("_tmp/jar-patch-samples/artifacts/plain-picocli.jar");
        if (!Files.isRegularFile(sample))
            return; // machine-local census sample; skip when absent
        ContainerView v = new JarScanner().scan(sample);
        assertEquals(234, v.entries().size());
        assertTrue(v.uncompressedTotal() == 938_603L);
        List<EntryRecord> all = v.entries();
        assertEquals("META-INF/MANIFEST.MF", all.get(0).path()); // CD order preserved
    }
}
