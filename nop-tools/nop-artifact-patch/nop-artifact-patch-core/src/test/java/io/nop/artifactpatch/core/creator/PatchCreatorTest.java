package io.nop.artifactpatch.core.creator;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end plain-jar slice: build base/target pairs, create a patch,
 * self-validated manifest, apply via JarSplicer replay semantics equals the
 * target (Wave 2 applier lands later; here apply is exercised through
 * JarSplicer, the same code path the applier uses).
 */
class PatchCreatorTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-entry".getBytes(StandardCharsets.UTF_8);
    static final byte[] B = pseudoRandom(100_000);

    static byte[] pseudoRandom(int n) {
        byte[] out = new byte[n];
        new java.util.Random(42).nextBytes(out); // deterministic, incompressible
        return out;
    }
    static final byte[] C = "charlie-new-entry-42".getBytes(StandardCharsets.UTF_8);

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

    private void put(ZipOutputStream zos, String name, byte[] data, long time) throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(time);
        zos.putNextEntry(e);
        if (data != null)
            zos.write(data);
        zos.closeEntry();
    }

    @Test
    void replaceAndAddDiffEndToEnd() throws Exception {
        Path base = jar("base.jar", z -> {
            put(z, "a.txt", A, 1000L);
            put(z, "b.txt", B, 1000L);
        });
        Path target = jar("target.jar", z -> {
            put(z, "a.txt", C, 1000L); // replaced content
            put(z, "b.txt", B, 1000L); // unchanged
            put(z, "c.txt", C, 1000L); // added
        });
        Path patch = tmp.resolve("p.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        assertEquals("diff", r.strategy());
        assertTrue(Files.size(patch) < Files.size(target));
        assertEquals(1, r.addCount());
        assertEquals(0, r.removeCount());
        assertEquals(1, r.replaceCount());

        // patch container self-consistent: manifest parses, blob verified
        ArtifactPatchContainerReader.PatchContainer c = new ArtifactPatchContainerReader().read(patch);
        assertEquals(1, c.manifest().blobs().size());

        // replay path: applying the ops on base (JarSplicer) must equal target logical
        var opsView = c.manifest().artifacts().get(0).ops();
        Path replay = io.nop.artifactpatch.core.splice.JarSplicer.splice(base, opsView, c.blobs()::get);
        String targetLogical = io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(new JarScanner().scan(target));
        String replayLogical = io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(new JarScanner().scan(replay));
        assertEquals(targetLogical, replayLogical);
        // artifact target.raw must equal the actual replay bytes (exact-contract)
        assertEquals(sha(replay), c.manifest().artifacts().get(0).target().raw());
    }

    private static String sha(Path p) throws Exception {
        return io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(io.nop.artifactpatch.core.digest.LogicalDigester.sha256()
                        .digest(Files.readAllBytes(p)));
    }

    @Test
    void removeOnlyDiff() throws Exception {
        Path base = jar("b.jar", z -> {
            put(z, "a.txt", A, 1000L);
            put(z, "gone.txt", C, 1000L);
            put(z, "big.txt", B, 1000L);
        });
        Path target = jar("t.jar", z -> {
            put(z, "a.txt", A, 1000L);
            put(z, "big.txt", B, 1000L);
        });
        Path patch = tmp.resolve("rm.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        assertEquals(1, r.removeCount());
        ManifestParser.parse(new ArtifactPatchContainerReader().read(patch).manifestBytes());
    }

    @Test
    void emptyDiffProducesUnchangedManifest() throws Exception {
        // identical content AND identical serialization: rebuild the same bytes
        Path base = jar("same.jar", z -> {
            put(z, "a.txt", A, 1000L);
            put(z, "b.txt", B, 1000L);
        });
        Path patch = tmp.resolve("empty.nap");
        CreateReport r = new PatchCreator().create(base, base, patch,
                PatchCreator.Options.defaults());
        // target == base file: replayRaw == base raw → empty ops valid
        assertEquals(0, r.addCount() + r.removeCount() + r.replaceCount());
        ArtifactPatchContainerReader.PatchContainer c = new ArtifactPatchContainerReader().read(patch);
        ManifestParser.parse(c.manifestBytes());
    }

    @Test
    void metadataOnlyDifferenceBecomesSerializationOnly() throws Exception {
        Path base = jar("m1.jar", z -> {
            put(z, "a.txt", A, 1000L);
            put(z, "b.txt", B, 1000L);
        });
        // same entries, different file bytes (extra directory entry + times)
        Path target = jar("m2.jar", z -> {
            put(z, "dir/", null, 500L);
            put(z, "a.txt", A, 2000L);
            put(z, "b.txt", B, 2000L);
        });
        assertNotEquals(sha(base), sha(target));
        Path patch = tmp.resolve("meta.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        assertEquals("serialization-only", r.strategy());
        assertTrue(r.serializationOnly());
        ManifestParser.parse(new ArtifactPatchContainerReader().read(patch).manifestBytes());
    }

    @Test
    void outputExistsRejectedWithoutForce() throws Exception {
        Path base = jar("o-base.jar", z -> put(z, "a.txt", A, 1000L));
        Path target = jar("o-target.jar", z -> put(z, "a.txt", C, 1000L));
        Path patch = tmp.resolve("exists.nap");
        Files.write(patch, new byte[] {1});
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(base, target, patch,
                        PatchCreator.Options.defaults()));
        assertEquals(ArtifactPatchErrors.OUTPUT_EXISTS, e.getErrorCode());
    }

    @Test
    void preferReplaceAllForcesWholeJarBlob() throws Exception {
        Path base = jar("r-base.jar", z -> put(z, "a.txt", A, 1000L));
        Path target = jar("r-target.jar", z -> {
            put(z, "a.txt", C, 1000L);
            put(z, "b.txt", B, 1000L);
        });
        Path patch = tmp.resolve("ra.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                new PatchCreator.Options(false, true));
        assertEquals("replace-all", r.strategy());
        ArtifactPatchContainerReader.PatchContainer c = new ArtifactPatchContainerReader().read(patch);
        assertEquals(1, c.manifest().blobs().size());
        // replay = whole-jar blob → replay logical equals target logical
        Path replay = io.nop.artifactpatch.core.splice.JarSplicer.splice(base, c.manifest().artifacts().get(0).ops(), c.blobs()::get);
        assertEquals(
                io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(new JarScanner().scan(target)),
                io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(new JarScanner().scan(replay)));
    }

    @Test
    void dryRunValidatesAndWritesNothing() throws Exception {
        Path base = jar("d-base.jar", z -> put(z, "a.txt", A, 1000L));
        Path target = jar("d-target.jar", z -> put(z, "a.txt", C, 1000L));
        Path patch = tmp.resolve("d.nap");
        List<Path> before = new ArrayList<>();
        try (var s = Files.list(tmp)) { s.forEach(before::add); }
        CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.dryRunOptions());
        assertTrue(r.patchSize() > 0); // measured on a destination-external temp
        List<Path> after = new ArrayList<>();
        try (var s = Files.list(tmp)) { s.forEach(after::add); }
        assertEquals(before, after); // zero destination writes
        assertTrue(Files.notExists(patch));
        // and the same call fails identically once -o exists (same existence rule)
        Files.write(patch, new byte[] {1});
        assertThrows(ArtifactPatchException.class, () -> new PatchCreator().create(base, target,
                patch, PatchCreator.Options.dryRunOptions()));
    }
}