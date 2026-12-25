package io.nop.artifactpatch.core.wave10;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.json.CanonicalJson;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import io.nop.artifactpatch.core.manifest.PatchManifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 10 (plan 2670 Phase 2) line-format identity: writers emit
 * {@code format: "nop-artifact-patch"}, {@code formatVersion: 2} and op
 * {@code method} fields; the legacy v1 name/flag stays read-only; unknown
 * format names fail closed; old patches (rewritten manifest) still apply.
 */
class Wave10IdentityAndV2WriteTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-entry".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-new-entry-42".getBytes(StandardCharsets.UTF_8);
    /** Deterministic incompressible payload forces the diff strategy over
     * replace-all (small-jar cost heuristic would pin the whole artifact). */
    static final byte[] BIG = pseudoRandom(100_000);

    static byte[] pseudoRandom(int n) {
        byte[] out = new byte[n];
        new java.util.Random(42).nextBytes(out);
        return out;
    }

    private Path jar(String name, byte[] aContent, byte[] cContent) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            zos.putNextEntry(entry("a.txt"));
            zos.write(aContent);
            zos.closeEntry();
            zos.putNextEntry(entry("big.bin"));
            zos.write(BIG);
            zos.closeEntry();
            if (cContent != null) {
                zos.putNextEntry(entry("c.txt"));
                zos.write(cContent);
                zos.closeEntry();
            }
        }
        return p;
    }

    private static ZipEntry entry(String name) {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        return e;
    }

    private Path createPatch(Path base, Path target, String name) throws Exception {
        Path patch = tmp.resolve(name);
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());
        return patch;
    }

    @Test
    void formatIdentityConstants() {
        assertEquals("nop-artifact-patch", PatchManifest.FORMAT);
        assertEquals(2, PatchManifest.CURRENT_VERSION);
        assertEquals(1, PatchManifest.MIN_READ_VERSION);
        assertEquals(2, PatchManifest.MAX_READ_VERSION);
        assertTrue(PatchManifest.READ_FORMATS.contains("nop-jar-patch"));
        assertEquals(2, PatchManifest.READ_FORMATS.size());
    }

    @Test
    void writerEmitsV2WithMethodAndNeverLegacyName() throws Exception {
        Path base = jar("base.jar", A, null);
        Path target = jar("target.jar", C, C);
        Path patch = createPatch(base, target, "p.nap");
        try (ArtifactPatchContainerReader.PatchContainer c =
                     new ArtifactPatchContainerReader().read(patch)) {
            PatchManifest m = c.manifest();
            assertEquals(2, m.formatVersion());
            String raw = new String(c.manifestBytes(), StandardCharsets.UTF_8);
            assertTrue(raw.contains("\"format\":\"nop-artifact-patch\""));
            assertFalse(raw.contains("nop-jar-patch"),
                    "writers must never emit the legacy format name");
            assertFalse(raw.contains("\"stored\""),
                    "v2 manifests must never contain the v1 stored flag");
            int methodOps = 0;
            for (var a : m.artifacts())
                for (var op : a.ops()) {
                    if ("remove".equals(op.op()))
                        continue;
                    Object method = op.rawMap().get("method");
                    assertTrue("STORED".equals(method) || "DEFLATED".equals(method),
                            "v2 op must carry a method enum: " + op.op());
                    methodOps++;
                }
            assertTrue(methodOps >= 2, "add+replace ops must be present");
        }
    }

    @Test
    void createdManifestMatchesCommittedGolden() throws Exception {
        Path base = jar("base.jar", A, null);
        Path target = jar("target.jar", C, C);
        Path patch = createPatch(base, target, "g.nap");
        byte[] created;
        try (ArtifactPatchContainerReader.PatchContainer c =
                     new ArtifactPatchContainerReader().read(patch)) {
            created = c.manifestBytes();
        }
        byte[] golden;
        try (InputStream in = getClass().getResourceAsStream(
                "/fixtures/ok/v2-write-golden/manifest.json")) {
            golden = in.readAllBytes();
        }
        ManifestParser.parse(golden);
        assertEquals(new String(golden, StandardCharsets.UTF_8),
                new String(created, StandardCharsets.UTF_8),
                "writer output drifted from the committed v2 golden fixture");
    }

    @Test
    void createApplyVerifyRoundTripOnNewFormat() throws Exception {
        Path base = jar("base.jar", A, null);
        Path target = jar("target.jar", C, C);
        Path patch = createPatch(base, target, "rt.nap");
        Path out = tmp.resolve("out.jar");
        new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(patch, base, out,
                io.nop.artifactpatch.core.applier.PatchApplier.Options.logical());
        // verify: re-diffing applied output -> target must be an empty diff
        Path empty = tmp.resolve("empty.nap");
        var r = new PatchCreator().create(out, target, empty, PatchCreator.Options.defaults());
        assertEquals(0, r.addCount());
        assertEquals(0, r.removeCount());
        assertEquals(0, r.replaceCount());
    }

    /** Legacy-name v1 patch (rewritten manifest) still reads and applies. */
    @Test
    void legacyV1NamedPatchReadsAndApplies() throws Exception {
        Path base = jar("base.jar", A, null);
        Path target = jar("target.jar", C, C);
        Path patch = createPatch(base, target, "v2.nap");
        Path legacy = rewriteManifestIdentity(patch, "legacy.njp",
                "nop-jar-patch", 1L, true);
        try (ArtifactPatchContainerReader.PatchContainer c =
                     new ArtifactPatchContainerReader().read(legacy)) {
            assertEquals(1, c.manifest().formatVersion());
            assertEquals("nop-jar-patch", c.manifest().rawMap().get("format"));
        }
        Path out = tmp.resolve("legacy-out.jar");
        new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(legacy, base, out,
                io.nop.artifactpatch.core.applier.PatchApplier.Options.logical());
        assertEntry(out, "a.txt", C);
        assertEntry(out, "c.txt", C);
    }

    @Test
    void unknownFormatNameFailsClosed() throws Exception {
        Path base = jar("base.jar", A, null);
        Path target = jar("target.jar", C, C);
        Path patch = createPatch(base, target, "u.nap");
        Path bad = rewriteManifestIdentity(patch, "bad.nap", "nop-jar-patch-v3", 2L, false);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new ArtifactPatchContainerReader().read(bad));
        assertEquals(ArtifactPatchErrors.SCHEMA_INVALID, e.getErrorCode());
    }

    /** Extension is a pure convention: applying a `.njp`-named v2 patch works. */
    @Test
    void njpExtensionStillAcceptedOnApply() throws Exception {
        Path base = jar("base.jar", A, null);
        Path target = jar("target.jar", C, C);
        Path patch = createPatch(base, target, "convention.njp");
        Path out = tmp.resolve("conv-out.jar");
        new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(patch, base, out,
                io.nop.artifactpatch.core.applier.PatchApplier.Options.logical());
        var sc = new io.nop.artifactpatch.core.scanner.JarScanner();
        assertEquals(
                io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(sc.scan(target)),
                io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(sc.scan(out)));
    }

    /**
     * Copies the container zip, rewriting the manifest's format identity.
     * With {@code v1} the v2 op {@code method} fields are translated back to
     * the legacy {@code stored} flag.
     */
    @SuppressWarnings("unchecked")
    private Path rewriteManifestIdentity(Path patch, String outName, String format,
            long version, boolean v1) throws Exception {
        Map<String, Object> root = null;
        Map<String, byte[]> entries = new TreeMap<>();
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(patch))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                byte[] data = zin.readAllBytes();
                if (e.getName().equals("META-INF/patch-manifest.json")) {
                    root = (Map<String, Object>) CanonicalJson.parse(data);
                    transform(root, v1);
                    root.put("format", format);
                    root.put("formatVersion", version);
                    data = CanonicalJson.write(root);
                }
                entries.put(e.getName(), data);
            }
        }
        Path out = tmp.resolve(outName);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out))) {
            for (var en : entries.entrySet()) {
                // container contract: manifest/signature entries must be STORED
                ZipEntry e = new ZipEntry(en.getKey());
                byte[] data = en.getValue();
                e.setMethod(ZipEntry.STORED);
                e.setSize(data.length);
                e.setCompressedSize(data.length);
                java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                crc.update(data);
                e.setCrc(crc.getValue());
                zos.putNextEntry(e);
                zos.write(data);
                zos.closeEntry();
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static byte[] transform(Map<String, Object> root, boolean v1) {
        for (Object ao : (List<Object>) root.get("artifacts")) {
            Map<String, Object> a = (Map<String, Object>) ao;
            List<Object> ops = new ArrayList<>();
            for (Object oo : (List<Object>) a.get("ops")) {
                Map<String, Object> op = new TreeMap<>((Map<String, Object>) oo);
                if (v1 && "STORED".equals(op.remove("method")))
                    op.put("stored", true);
                if (!v1)
                    op.remove("stored");
                ops.add(op);
            }
            a.put("ops", ops);
        }
        return CanonicalJson.write(root);
    }

    private static void assertEntry(Path jar, String name, byte[] expected)
            throws Exception {
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(jar))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null)
                if (e.getName().equals(name)) {
                    assertEquals(-1L, java.util.Arrays.mismatch(
                            zin.readAllBytes(), expected));
                    return;
                }
            throw new AssertionError("entry missing: " + name);
        }
    }
}
