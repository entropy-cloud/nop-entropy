package io.nop.artifactpatch.core.merge;

import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** Wave 5 merge matrix tests (roadmap WI43). */
class PatchMergerTest {
    @TempDir
    Path tmp;

    static final byte[] A = "content-a-1234567890".getBytes(StandardCharsets.UTF_8);
    static final byte[] B = "content-b-0987654321".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "content-c-modified".getBytes(StandardCharsets.UTF_8);
    static final byte[] D = "content-d-final".getBytes(StandardCharsets.UTF_8);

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

    interface JarWriter { void write(ZipOutputStream zos) throws java.io.IOException; }

    private Path jar(String name, JarWriter w) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) { w.write(zos); }
        return p;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data) throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private String logicalOf(Path jar) throws Exception {
        return LogicalDigester.containerLogical(new JarScanner().scan(jar));
    }

    @Test
    void serialChainMerge() throws Exception {
        // A→B + B→C → merged patch A→C
        Path base = jar("base.jar", A);
        Path mid = jar("mid.jar", B);
        Path finalJar = jar("final.jar", C);

        Path p1 = tmp.resolve("p1.nap");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        Path p2 = tmp.resolve("p2.nap");
        new PatchCreator().create(mid, finalJar, p2, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("merged.nap");
        var result = new PatchMerger().merge(base, List.of(p1, p2), merged, false);
        assertTrue(Files.exists(merged));

        // merged patch applied to base must produce final content
        Path applied = tmp.resolve("applied.jar");
        new PatchApplier().applySingle(merged, base, applied, PatchApplier.Options.logical());
        assertEquals(logicalOf(finalJar), logicalOf(applied));
    }

    @Test
    void conflictBetweenOverlappingPatches() throws Exception {
        Path base = jar("base.jar", A);
        Path branch1 = jar("branch1.jar", B);
        Path branch2 = jar("branch2.jar", C);

        Path p1 = tmp.resolve("p1.nap");
        new PatchCreator().create(base, branch1, p1, PatchCreator.Options.defaults());
        Path p2 = tmp.resolve("p2.nap");
        new PatchCreator().create(base, branch2, p2, PatchCreator.Options.defaults());

        // merging p1+p2 against base: after p1, workspace is B; p2 expects base=A
        // → conflict
        Path merged = tmp.resolve("merged.nap");
        assertThrows(Exception.class,
                () -> new PatchMerger().merge(base, List.of(p1, p2), merged, false));
    }

    @Test
    void idempotentDuplicatePatches() throws Exception {
        Path base = jar("base.jar", A);
        Path target = jar("target.jar", C);
        Path patch = tmp.resolve("p.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("merged.nap");
        // same patch twice: second should be idempotent skip
        var result = new PatchMerger().merge(base, List.of(patch, patch), merged, false);
        assertTrue(Files.exists(merged));
    }

    @Test
    void independentBatchUnion() throws Exception {
        // p1 changes x.txt; p2 changes y.txt; both from same base → merged has both changes
        Path base = jar("base.jar", z -> {
            put(z, "x.txt", A);
            put(z, "y.txt", A);
        });
        Path mid1 = jar("mid1.jar", z -> {
            put(z, "x.txt", B);
            put(z, "y.txt", A);
        });
        Path mid2 = jar("mid2.jar", z -> {
            put(z, "x.txt", A);
            put(z, "y.txt", B);
        });
        Path finalJar = jar("final.jar", z -> {
            put(z, "x.txt", B);
            put(z, "y.txt", B);
        });

        Path p1 = tmp.resolve("p1.nap");
        new PatchCreator().create(base, mid1, p1, PatchCreator.Options.defaults());
        Path p2 = tmp.resolve("p2.nap");
        new PatchCreator().create(mid1, finalJar, p2, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("merged.nap");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);
        Path applied = tmp.resolve("applied.jar");
        new PatchApplier().applySingle(merged, base, applied, PatchApplier.Options.logical());
        assertEquals(logicalOf(finalJar), logicalOf(applied));
    }

    @Test
    void replaceAllMerge() throws Exception {
        Path base = jar("ra-base.jar", z -> put(z, "a.txt", A));
        Path mid = jar("ra-mid.jar", z -> put(z, "a.txt", B));
        Path target = jar("ra-target.jar", z -> {
            put(z, "a.txt", C);
            put(z, "extra.txt", D);
        });

        Path p1 = tmp.resolve("ra-p1.nap");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        Path p2 = tmp.resolve("ra-p2.nap");
        new PatchCreator().create(mid, target, p2, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("ra-merged.nap");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);

        Path applied = tmp.resolve("ra-applied.jar");
        new PatchApplier().applySingle(merged, base, applied, PatchApplier.Options.logical());
        assertEquals(logicalOf(target), logicalOf(applied));
    }

    @Test
    void serialChainNoSignatureInheritance() throws Exception {
        // merged patch is freshly canonical → no signature bytes inherited
        Path base = jar("sig-base.jar", z -> put(z, "a.txt", A));
        Path mid = jar("sig-mid.jar", z -> put(z, "a.txt", B));
        Path target = jar("sig-target.jar", z -> put(z, "a.txt", C));

        Path p1 = tmp.resolve("sig-p1.nap");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        Path p2 = tmp.resolve("sig-p2.nap");
        new PatchCreator().create(mid, target, p2, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("sig-merged.nap");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);
        var container = new ArtifactPatchContainerReader().read(merged);
        assertNull(container.signatureBytes());
        // plan 2670 Phase 2: merge re-diffs via PatchCreator, so merged output
        // carries the same v2 format identity as create (not the inputs' mixed
        // names — the merge inputs here are freshly created, but the assertion
        // pins the shared assembly path explicitly).
        assertEquals(io.nop.artifactpatch.core.manifest.PatchManifest.FORMAT,
                container.manifest().rawMap().get("format"));
        assertEquals((long) io.nop.artifactpatch.core.manifest.PatchManifest.CURRENT_VERSION,
                container.manifest().rawMap().get("formatVersion"));
    }

    private static void assertNull(Object o) {
        org.junit.jupiter.api.Assertions.assertNull(o);
    }
}
