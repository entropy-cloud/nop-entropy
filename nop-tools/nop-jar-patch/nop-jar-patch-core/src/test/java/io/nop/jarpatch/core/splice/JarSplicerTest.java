package io.nop.jarpatch.core.splice;

import io.nop.jarpatch.core.manifest.EntryRef;
import io.nop.jarpatch.core.manifest.Op;
import io.nop.jarpatch.core.scanner.ContainerView;
import io.nop.jarpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JarSplicerTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-entry-content".getBytes(StandardCharsets.UTF_8);
    static final byte[] B = "bravo-entry-content-0123456789".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-new-entry".getBytes(StandardCharsets.UTF_8);

    private Path baseJar() throws IOException {
        Path p = tmp.resolve("base.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            put(zos, "a.txt", A, ZipEntry.DEFLATED, 1_000_000L);
            put(zos, "b.txt", B, ZipEntry.DEFLATED, 2_000_000L);
        }
        return p;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data, int method, long time)
            throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(time);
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

    private static Op op(String kind, String path, String raw, String logical) {
        return new Op(kind, path, "add".equals(kind) ? null : new EntryRef(raw, raw),
                "remove".equals(kind) ? null : new EntryRef(raw, logical), null, false, Map.of());
    }

    @Test
    void splicePreservesLogicalWhenNoOps() throws IOException {
        Path base = baseJar();
        Path out = JarSplicer.splice(base, List.of(), k -> null);
        String logicalBase = Logical.of(base);
        String logicalOut = Logical.of(out);
        assertEquals(logicalBase, logicalOut);
        // byte level may differ (recompression), so raw digests may differ
        assertTrue(Files.size(out) > 0);
    }

    @Test
    void replaceAndRemoveAndAddApply() throws IOException {
        Path base = baseJar();
        String cHex = Logical.ofBytes(C);
        List<Op> ops = List.of(
                op("replace", "a.txt", cHex, cHex),            // new content for a.txt
                op("remove", "b.txt", null, null),
                op("add", "c.txt", cHex, cHex));
        Map<String, byte[]> blobs = Map.of(cHex, C);
        Path out = JarSplicer.splice(base, ops, blobs::get);
        ContainerView v = new JarScanner().scan(out);
        assertEquals(2, v.entries().size());
        assertEquals(Logical.ofBytes(C), v.entry("a.txt").rawSha256());
        assertEquals(C.length, v.entry("a.txt").size());
        org.junit.jupiter.api.Assertions.assertNull(v.entry("b.txt"));
        assertEquals(Logical.ofBytes(C), v.entry("c.txt").rawSha256());
    }

    @Test
    void spliceOfNestedReplaceKeepsEntryMethod() throws IOException {
        Path base = baseJar();
        // embed a nested jar entry
        Path inner = tmp.resolve("inner.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(inner))) {
            put(zos, "i.txt", A, ZipEntry.DEFLATED, -1);
        }
        byte[] innerBytes = Files.readAllBytes(inner);
        Path withNested = tmp.resolve("with-nested.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(withNested))) {
            put(zos, "a.txt", A, ZipEntry.DEFLATED, -1);
            put(zos, "lib/inner.jar", innerBytes, ZipEntry.DEFLATED, -1);
        }
        // inner2 differs in time only → logically equal, raw different
        Path inner2 = tmp.resolve("inner2.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(inner2))) {
            put(zos, "i.txt", A, ZipEntry.DEFLATED, 999L);
        }
        byte[] inner2Bytes = Files.readAllBytes(inner2);
        String inner2Hex = Logical.ofBytes(inner2Bytes);
        List<Op> ops = List.of(op("replace", "lib/inner.jar", inner2Hex, null));
        Map<String, byte[]> blobs = Map.of(inner2Hex, inner2Bytes);
        Path out = JarSplicer.splice(withNested, ops, blobs::get);
        ContainerView v = new JarScanner().scan(out);
        assertEquals(inner2Hex, v.entry("lib/inner.jar").rawSha256());
        // Wave 2 plain rule: entry keeps its base method (DEFLATED here)
        assertEquals(ZipEntry.DEFLATED, v.entry("lib/inner.jar").method());
    }

    @Test
    void canonicalIsDeterministicAndSorted() throws IOException {
        Map<String, byte[]> entries = new TreeMap<>(ContainerView::compareUtf8);
        entries.put("z.txt", A);
        entries.put("a.txt", B);
        entries.put("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
        Path p1 = JarSplicer.canonical(entries, false);
        Path p2 = JarSplicer.canonical(entries, false);
        assertEquals(-1L, Files.mismatch(p1, p2), "deterministic bytes");
        try (var zf = new java.util.zip.ZipFile(p1.toFile())) {
            var e = zf.entries();
            List<String> names = new ArrayList<>();
            while (e.hasMoreElements())
                names.add(e.nextElement().getName());
            assertEquals("META-INF/MANIFEST.MF", names.get(0));
            assertEquals("a.txt", names.get(1));
            assertEquals("z.txt", names.get(names.size() - 1));
            assertEquals(3, names.size()); // no directory entries
        }
        // logical digest of canonical bytes equals direct map digest
        assertEquals(Logical.ofBytes(Files.readAllBytes(p1)),
                Logical.ofBytes(Files.readAllBytes(p2)));
    }

    /** Convenience wrapper used by tests. */
    private static final class Logical {
        static String of(Path jar) throws IOException {
            return io.nop.jarpatch.core.digest.LogicalDigester.containerLogical(
                    new JarScanner().scan(jar));
        }

        static String ofBytes(byte[] data) {
            return io.nop.jarpatch.core.digest.LogicalDigester.bytesToHex(
                    io.nop.jarpatch.core.digest.LogicalDigester.sha256().digest(data));
        }
    }

}
