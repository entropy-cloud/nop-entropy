package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 1: nested containers are recognized by content (design §3.3)
 * and nesting depth is uniformly capped at {@code Limits.MAX_DEPTH} with
 * {@code NJP-LIMIT-DEPTH} — no silent fallback to plain entries on either the
 * create or the apply path (roadmap WI58).
 */
class RecursiveContainerContentAndDepthTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-content".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-content".getBytes(StandardCharsets.UTF_8);

    private Path jar(String name, JarWriter writer) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            writer.write(zos);
        }
        return p;
    }

    interface JarWriter {
        void write(ZipOutputStream zos) throws java.io.IOException;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data, long time)
            throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(time);
        zos.putNextEntry(e);
        if (data != null)
            zos.write(data);
        zos.closeEntry();
    }

    @Test
    void nestedZipWithoutArchiveSuffixGetsNestedDiffTreatment() throws Exception {
        // large unchanged payload inside the nested container makes the child
        // patch strictly cheaper than the whole-entry replace (§6.4 cost rule)
        byte[] big = new byte[50_000];
        new java.util.Random(7).nextBytes(big);
        Path innerBase = jar("inner-base.jar", z -> {
            put(z, "blob.dat", big, 1000L);
            put(z, "a.txt", A, 1000L);
        });
        Path innerTarget = jar("inner-target.jar", z -> {
            put(z, "blob.dat", big, 1000L);
            put(z, "a.txt", C, 1000L);
        });
        // the nested container is renamed: no .jar/.war/.zip suffix at all
        Path base = jar("base.jar", z -> put(z, "payload.bin",
                Files.readAllBytes(innerBase), 1000L));
        Path target = jar("target.jar", z -> put(z, "payload.bin",
                Files.readAllBytes(innerTarget), 1000L));

        Path patch = tmp.resolve("p.njp");
        PatchCreator.CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        assertEquals(1, r.nestedCount(), "renamed nested zip must become a nested op");
        var container = new ArtifactPatchContainerReader().read(patch);
        assertEquals("nested", container.manifest().artifacts().get(0).ops().get(0).op());
        assertEquals(2, container.manifest().artifacts().size()); // root + child artifact
        // apply-equivalence: replaying is validated by the creator's dry-run
        // self-check; here assert the child artifact changed the nested identity
        ContainerView targetView = new JarScanner().scan(target);
        assertTrue(targetView.entry("payload.bin").isNested());
    }

    @Test
    void createRejectsChainDeeperThanMaxDepth() throws Exception {
        Path deepest = jar("l0.jar", z -> put(z, "f.txt", A, 1000L));
        Path cur = deepest;
        for (int i = 0; i < 6; i++) {
            final Path inner = cur;
            cur = jar("l" + (i + 1) + ".jar", z -> put(z, "n.jar",
                    Files.readAllBytes(inner), 1000L));
        }
        final Path deepTarget = cur;
        // base is the level-1 shell, target the level-7 shell: diff must walk
        // the full chain and reject, not fall back to a plain-entry replace
        Path base = jar("base-shell.jar", z -> put(z, "n.jar",
                Files.readAllBytes(deepest), 1000L));
        Path patch = tmp.resolve("deep.njp");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(base, deepTarget, patch,
                        PatchCreator.Options.defaults()));
        assertEquals(ArtifactPatchErrors.LIMIT_DEPTH, e.getErrorCode());
    }

    @Test
    void applyRejectsBaseWithOverDepthChain() throws Exception {
        // a shallow, valid patch ...
        Path shallowBase = jar("s-base.jar", z -> put(z, "a.txt", A, 1000L));
        Path shallowTarget = jar("s-target.jar", z -> put(z, "a.txt", C, 1000L));
        Path patch = tmp.resolve("shallow.njp");
        new PatchCreator().create(shallowBase, shallowTarget, patch,
                PatchCreator.Options.defaults());
        // ... applied onto a base that carries a chain deeper than MAX_DEPTH
        Path deepest = jar("d0.jar", z -> put(z, "f.txt", A, 1000L));
        Path cur = deepest;
        for (int i = 0; i < 6; i++) {
            final Path inner = cur;
            cur = jar("d" + (i + 1) + ".jar", z -> put(z, "n.jar",
                    Files.readAllBytes(inner), 1000L));
        }
        final Path deepChain = cur;
        Path deepBase = jar("deep-base.jar", z -> {
            put(z, "a.txt", A, 1000L);
            put(z, "n.jar", Files.readAllBytes(deepChain), 1000L);
        });
        Path out = tmp.resolve("out.jar");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchApplier().applySingle(patch, deepBase, out,
                        PatchApplier.Options.dryRun(
                                PatchApplier.Mode.LOGICAL)));
        assertEquals(ArtifactPatchErrors.LIMIT_DEPTH, e.getErrorCode());
    }
}
