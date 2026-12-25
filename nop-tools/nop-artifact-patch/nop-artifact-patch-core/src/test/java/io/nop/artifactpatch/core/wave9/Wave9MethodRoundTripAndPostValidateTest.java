package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.container.PatchContainerWriter;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 3: method round-trips (replace keeps the target/base DEFLATED;
 * unchanged entries are copied byte-for-byte with their original method),
 * §5.8 add-default table at the container level, nested target-method
 * precedence, the {@code --stored} forcing, and the apply-side rebuild
 * layout re-validation ({@code NAP-LAYOUT-INVALID}).
 */
class Wave9MethodRoundTripAndPostValidateTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-content".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-content".getBytes(StandardCharsets.UTF_8);

    interface JarWriter {
        void write(ZipOutputStream zos) throws java.io.IOException;
    }

    private Path jar(String name, JarWriter writer) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            writer.write(zos);
        }
        return p;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data, int method,
            long time) throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(method);
        e.setTime(time);
        if (method == ZipEntry.STORED) {
            e.setSize(data == null ? 0 : data.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            if (data != null)
                crc.update(data);
            e.setCrc(crc.getValue());
        }
        zos.putNextEntry(e);
        if (data != null)
            zos.write(data);
        zos.closeEntry();
    }

    private int methodOf(Path file, String entry) throws Exception {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            return zip.getEntry(entry).getMethod();
        }
    }

    private byte[] bytesOf(Path file, String entry) throws Exception {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            return zip.getInputStream(zip.getEntry(entry)).readAllBytes();
        }
    }

    private Path create(Path base, Path target, String patchName,
            PatchCreator.Options options) throws Exception {
        Path patch = tmp.resolve(patchName);
        new PatchCreator().create(base, target, patch, options);
        return patch;
    }

    private Path apply(Path patch, Path base, String outName) throws Exception {
        Path out = tmp.resolve(outName);
        new PatchApplier().applySingle(patch, base, out, PatchApplier.Options.logical());
        return out;
    }

    @Test
    void replaceKeepsDeflatedMethodRoundTrip() throws Exception {
        Path base = jar("r-base.jar", z -> put(z, "a.txt", A, ZipEntry.DEFLATED, 1000L));
        Path target = jar("r-target.jar", z -> put(z, "a.txt", C, ZipEntry.DEFLATED, 1000L));
        Path patch = create(base, target, "r.nap", PatchCreator.Options.defaults());
        Path out = apply(patch, base, "r-out.jar");
        assertEquals(ZipEntry.DEFLATED, methodOf(out, "a.txt"),
                "replaced DEFLATED entry stays DEFLATED (§5.8 v1 replace rule)");
    }

    @Test
    void unchangedEntriesKeepOriginalMethodAndBytes() throws Exception {
        Path base = jar("u-base.jar", z -> {
            put(z, "s.bin", A, ZipEntry.STORED, 1000L);
            put(z, "d.txt", A, ZipEntry.DEFLATED, 2000L);
        });
        Path target = jar("u-target.jar", z -> {
            put(z, "s.bin", A, ZipEntry.STORED, 1000L);
            put(z, "d.txt", C, ZipEntry.DEFLATED, 2000L);
        });
        Path patch = create(base, target, "u.nap", PatchCreator.Options.defaults());
        Path out = apply(patch, base, "u-out.jar");
        assertEquals(ZipEntry.STORED, methodOf(out, "s.bin"));
        assertEquals(ZipEntry.DEFLATED, methodOf(out, "d.txt"));
        assertTrue(java.util.Arrays.equals(A, bytesOf(out, "s.bin")),
                "unchanged entry copied byte-for-byte");
    }

    @Test
    void addDefaultsFollowAlreadyCompressedTable() throws Exception {
        byte[] png = new byte[] {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4};
        Path base = jar("d-base.jar", z -> {
            put(z, "big.dat", big(), ZipEntry.DEFLATED, 1000L);
        });
        Path target = jar("d-target.jar", z -> {
            put(z, "big.dat", big(), ZipEntry.DEFLATED, 1000L);
            put(z, "notes.txt", A, ZipEntry.DEFLATED, 1000L);
            put(z, "img.png", png, ZipEntry.DEFLATED, 1000L);
        });
        Path patch = create(base, target, "d.nap", PatchCreator.Options.defaults());
        Path out = apply(patch, base, "d-out.jar");
        assertEquals(ZipEntry.DEFLATED, methodOf(out, "notes.txt"),
                "plain text add defaults DEFLATED");
        assertEquals(ZipEntry.STORED, methodOf(out, "img.png"),
                "already-compressed media extension defaults STORED");
        // NOTE: adds of NESTED entries are not representable in the v1 manifest
        // contract (add target must be FILE); the NESTED-add default STORED
        // decision is covered by WriteMethodPolicyTest at the decision level
    }

    @Test
    void nestedOpEncodesTargetEntryMethodPrecedence() throws Exception {
        // base carries the nested zip DEFLATED; the target carrier entry is
        // STORED — the parent-level target entry's method takes precedence
        // and is recorded in op.stored so apply reproduces the write
        // large unchanged inner payload keeps the nested patch cheaper than
        // the whole-entry replace (§6.4 cost rule) so the nested op is chosen
        Path base = jar("n-base.jar", z -> put(z, "payload.bin", nested(),
                ZipEntry.DEFLATED, 1000L));
        Path target = jar("n-target.jar", z -> put(z, "payload.bin", nestedChanged(),
                ZipEntry.STORED, 1000L));
        Path patch = create(base, target, "n.nap", PatchCreator.Options.defaults());
        var container = new ArtifactPatchContainerReader().read(patch);
        assertEquals(Boolean.TRUE, container.manifest().artifacts().get(0)
                .ops().get(0).stored(), "nested op records the target method");
        Path out = apply(patch, base, "n-out.jar");
        assertEquals(ZipEntry.STORED, methodOf(out, "payload.bin"));
    }

    @Test
    void storedForcingWritesPatchEntriesStored() throws Exception {
        Path base = jar("f-base.jar", z -> {
            put(z, "keep.txt", A, ZipEntry.DEFLATED, 1000L);
            put(z, "s.bin", A, ZipEntry.STORED, 1000L);
            put(z, "big.dat", big(), ZipEntry.DEFLATED, 1000L);
        });
        Path target = jar("f-target.jar", z -> {
            put(z, "keep.txt", A, ZipEntry.DEFLATED, 1000L);
            put(z, "s.bin", A, ZipEntry.STORED, 1000L);
            put(z, "big.dat", big(), ZipEntry.DEFLATED, 1000L);
            put(z, "new.txt", C, ZipEntry.DEFLATED, 1000L);
        });
        // --stored: entries written by the patch are forced STORED; unchanged
        // entries still keep their original method (recorded adjudication)
        PatchCreator.Options options = new PatchCreator.Options(false, false, false,
                false, false, false, false, false, true);
        Path patch = create(base, target, "f.nap", options);
        Path out = apply(patch, base, "f-out.jar");
        assertEquals(ZipEntry.STORED, methodOf(out, "new.txt"), "--stored forces add STORED");
        assertEquals(ZipEntry.STORED, methodOf(out, "s.bin"));
        assertEquals(ZipEntry.DEFLATED, methodOf(out, "keep.txt"),
                "unchanged entry keeps its original method under --stored");
    }

    /**
     * Apply post-verification (§7.4 rebuild layout re-validation): a
     * replace-all blob whose embedded Boot lib jar is DEFLATED passes the
     * logical digest checks but must fail with NAP-LAYOUT-INVALID before the
     * artifact is committed.
     */
    @Test
    void applyFailsLayoutInvalidWhenRebuiltOutputViolatesLayout() throws Exception {
        // valid Boot base (lib jar STORED)
        Path base = jar("pv-base.jar", z -> {
            manifest(z);
            put(z, "BOOT-INF/classes/app.txt", A, ZipEntry.DEFLATED, 1000L);
            put(z, "BOOT-INF/lib/lib.jar", nested(), ZipEntry.STORED, 1000L);
        });
        // invalid replace-all blob: same layout shape, lib jar DEFLATED, extra entry
        byte[] blob;
        try (ByteArrayOutputStream bos = new ByteArrayOutputStream();
             ZipOutputStream zos = new ZipOutputStream(bos)) {
            manifest(zos);
            put(zos, "BOOT-INF/classes/app.txt", A, ZipEntry.DEFLATED, 1000L);
            put(zos, "BOOT-INF/lib/lib.jar", nested(), ZipEntry.DEFLATED, 1000L);
            put(zos, "BOOT-INF/classes/extra.txt", C, ZipEntry.DEFLATED, 1000L);
            zos.finish();
            blob = bos.toByteArray();
        }
        Path patch = buildReplaceAllContainer(base, blob, "pv.nap");
        Path out = tmp.resolve("pv-out.jar");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchApplier().applySingle(patch, base, out,
                        PatchApplier.Options.logical()));
        assertEquals(ArtifactPatchErrors.LAYOUT_INVALID, e.getErrorCode(),
                "rebuilt output violating the Boot lib STORED policy must be rejected");
    }

    private static void manifest(ZipOutputStream zos) throws java.io.IOException {
        String m = "Manifest-Version: 1.0\r\nSpring-Boot-Version: 3.2.0\r\n"
                + "Spring-Boot-Lib: BOOT-INF/lib/\r\nStart-Class: demo.App\r\n\r\n";
        put(zos, "META-INF/MANIFEST.MF", m.getBytes(StandardCharsets.UTF_8),
                ZipEntry.DEFLATED, 1000L);
    }

    private byte[] nested() {
        return nestedWith("i.txt", A);
    }

    private byte[] nestedChanged() {
        return nestedWith("i.txt", C);
    }

    /** Large random payload keeps the entry-level diff cheaper than replace-all. */
    private byte[] big() {
        byte[] big = new byte[50_000];
        new java.util.Random(7).nextBytes(big);
        return big;
    }

    private byte[] nestedWith(String name, byte[] content) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bos)) {
                put(zos, name, content, ZipEntry.DEFLATED, 1000L);
                put(zos, "other.txt", "other".getBytes(StandardCharsets.UTF_8),
                        ZipEntry.DEFLATED, 1000L);
                // large random payload: the child-level patch stays far cheaper
                // than the whole-entry replace (§6.4 cost rule)
                put(zos, "big.dat", big(), ZipEntry.DEFLATED, 1000L);
            }
            return bos.toByteArray();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static Map<String, Object> ref(String raw, String logical) {
        return new TreeMap<>(Map.of("raw", raw, "logical", logical));
    }

    /** Hand-builds a v1 container with a single replace-all op (no creator). */
    private Path buildReplaceAllContainer(Path base, byte[] blob, String name)
            throws Exception {
        String blobSha = sha(blob);
        ContainerView baseView = new JarScanner().scan(base);
        String baseLogical = LogicalDigester.containerLogical(baseView);
        String baseRaw = baseView.fileRawSha256();
        String targetLogical = LogicalDigester.containerLogical(
                new JarScanner().scan(writeTemp(blob, "pv-blob.jar")));

        Map<String, Object> op = new TreeMap<>();
        op.put("op", "replace-all");
        op.put("target", ref(blobSha, targetLogical));
        Map<String, Object> artifact = new TreeMap<>();
        artifact.put("id", "root");
        artifact.put("path", "app.jar");
        artifact.put("kind", "jar");
        artifact.put("baseLayout", "spring-boot-jar");
        artifact.put("targetLayout", "spring-boot-jar");
        artifact.put("parent", null);
        artifact.put("entryPath", null);
        artifact.put("base", ref(baseRaw, baseLogical));
        artifact.put("target", ref(blobSha, targetLogical));
        artifact.put("ops", new ArrayList<>(List.of(op)));
        Map<String, Object> m = new TreeMap<>();
        m.put("format", io.nop.artifactpatch.core.manifest.PatchManifest.FORMAT);
        m.put("formatVersion", 1L);
        m.put("digestAlgorithm", io.nop.artifactpatch.core.manifest.PatchManifest.DIGEST_ALGORITHM);
        m.put("logicalModel", io.nop.artifactpatch.core.manifest.PatchManifest.LOGICAL_MODEL);
        m.put("writerProfile", "nop-jar-splice-v1");
        m.put("artifacts", List.of(artifact));
        m.put("blobs", new TreeMap<>(Map.of(blobSha, (long) blob.length)));
        String baseSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", "app.jar", "jar", "spring-boot-jar", baseLogical)));
        String targetSet = LogicalDigester.setDigest(List.of(new LogicalDigester.SetMember(
                "root", "app.jar", "jar", "spring-boot-jar", targetLogical)));
        m.put("baseSet", new TreeMap<>(Map.of("count", 1L, "digest", baseSet)));
        m.put("targetSet", new TreeMap<>(Map.of("count", 1L, "digest", targetSet)));

        byte[] manifestBytes = io.nop.artifactpatch.core.json.CanonicalJson.write(m);
        byte[] njp = new PatchContainerWriter().write(manifestBytes, null,
                Map.of(blobSha, blob));
        Path patch = tmp.resolve(name);
        Files.write(patch, njp);
        return patch;
    }

    private Path writeTemp(byte[] data, String name) throws Exception {
        Path p = tmp.resolve(name);
        Files.write(p, data);
        return p;
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }
}
