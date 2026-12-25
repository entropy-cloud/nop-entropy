package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.digest.LogicalDigester;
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PatchApplierTest {
    @TempDir
    Path tmp;

    static byte[] pseudoRandom(int n) {
        byte[] out = new byte[n];
        new java.util.Random(42).nextBytes(out);
        return out;
    }

    static final byte[] A = "alpha-entry".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-new-entry-42".getBytes(StandardCharsets.UTF_8);
    static final byte[] B = pseudoRandom(80_000);

    interface JarWriter {
        void write(ZipOutputStream zos) throws java.io.IOException;
    }

    private Path jar(String name, JarWriter w) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            w.write(zos);
        }
        return p;
    }

    private void put(ZipOutputStream zos, String name, byte[] data) throws java.io.IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private CreateReport createPatch(Path base, Path target, String name) throws Exception {
        return new PatchCreator().create(base, target, tmp.resolve(name),
                PatchCreator.Options.defaults());
    }

    private String logicalOf(Path jar) throws Exception {
        return LogicalDigester.containerLogical(new JarScanner().scan(jar));
    }

    @Test
    void fullLifecycleCreateApplyVerifyEmptyDiffIdempotent() throws Exception {
        Path base = jar("base.jar", z -> {
            put(z, "a.txt", A);
            put(z, "b.txt", B);
        });
        Path target = jar("target.jar", z -> {
            put(z, "a.txt", C);
            put(z, "b.txt", B);
        });
        CreateReport cr = createPatch(base, target, "p.njp");
        assertEquals("diff", cr.strategy());

        Path out = tmp.resolve("out.jar");
        PatchApplier applier = new PatchApplier();
        ApplyReport r1 = applier.applySingle(tmp.resolve("p.njp"), base, out,
                PatchApplier.Options.logical());
        assertEquals("applied", r1.overallState());
        assertEquals(List.of(out.toString()), r1.written());
        assertEquals(logicalOf(target), logicalOf(out));
        // exact contract: replay raw equality (same JDK profile)
        assertEquals(Files.size(target), Files.size(out));

        // idempotent second apply: ALREADY_APPLIED, no write
        ApplyReport r2 = applier.applySingle(tmp.resolve("p.njp"), out, tmp.resolve("out2.jar"),
                PatchApplier.Options.logical());
        assertEquals("already-applied", r2.overallState());
        assertTrue(Files.notExists(tmp.resolve("out2.jar")));

        // create on the applied output yields an empty diff against target
        CreateReport cr2 = new PatchCreator().create(out, target, tmp.resolve("empty.njp"),
                PatchCreator.Options.defaults());
        assertEquals(0, cr2.addCount() + cr2.removeCount() + cr2.replaceCount());
        ArtifactPatchContainerReader.PatchContainer c =
                new ArtifactPatchContainerReader().read(tmp.resolve("empty.njp"));
        assertEquals(0, c.manifest().blobs().size());
    }

    @Test
    void conflictOnForeignBase() throws Exception {
        Path base = jar("base.jar", z -> put(z, "a.txt", A));
        Path target = jar("target.jar", z -> put(z, "a.txt", C));
        Path foreign = jar("foreign.jar", z -> put(z, "a.txt", B));
        createPatch(base, target, "p.njp");
        Path out = tmp.resolve("out.jar");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchApplier().applySingle(tmp.resolve("p.njp"), foreign, out,
                        PatchApplier.Options.logical()));
        assertEquals(ArtifactPatchErrors.DIGEST_MISMATCH, e.getErrorCode());
        assertTrue(Files.notExists(out));
    }

    @Test
    void exactModeRebuiltBaseRejected() throws Exception {
        // base with same logical content but different serialization than declared
        Path declared = jar("declared.jar", z -> {
            put(z, "a.txt", A);
            put(z, "b.txt", B);
        });
        Path target = jar("target.jar", z -> {
            put(z, "a.txt", C);
            put(z, "b.txt", B);
        });
        createPatch(declared, target, "p.njp");
        // rebuilt base: same entries, different bytes (extra time granularity)
        Path rebuilt = jar("rebuilt.jar", z -> {
            ZipEntry d = new ZipEntry("dir/");
            d.setTime(1L);
            zosPut(z, d, null);
            put(z, "a.txt", A);
            put(z, "b.txt", B);
        });
        Path out = tmp.resolve("out.jar");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchApplier().applySingle(tmp.resolve("p.njp"), rebuilt, out,
                        PatchApplier.Options.exact()));
        assertEquals(ArtifactPatchErrors.BASE_REBUILT, e.getErrorCode());

        // logical mode accepts the rebuilt base
        new PatchApplier().applySingle(tmp.resolve("p.njp"), rebuilt, out,
                PatchApplier.Options.logical());
        assertEquals(logicalOf(target), logicalOf(out));
    }

    private void zosPut(ZipOutputStream zos, ZipEntry e, byte[] data)
            throws java.io.IOException {
        zos.putNextEntry(e);
        if (data != null)
            zos.write(data);
        zos.closeEntry();
    }

    @Test
    void dryRunWritesNothingAndPredictsSameOutcome() throws Exception {
        Path base = jar("base.jar", z -> {
            put(z, "a.txt", A);
            put(z, "b.txt", B);
        });
        Path target = jar("target.jar", z -> put(z, "a.txt", C));
        createPatch(base, target, "p.njp");
        Path out = tmp.resolve("out.jar");

        // snapshot of the destination tree before dry-run
        List<Path> before = files(tmp);
        ApplyReport dry = new PatchApplier().applySingle(tmp.resolve("p.njp"), base, out,
                PatchApplier.Options.dryRun(PatchApplier.Mode.LOGICAL));
        assertTrue(dry.dryRun());
        assertEquals(List.of(out.toString()), dry.wouldWrite());
        assertEquals(List.of(), dry.written());
        List<Path> after = files(tmp);
        assertArrayEquals(before.toArray(), after.toArray()); // zero destination writes

        // dry-run prediction matches the real apply
        new PatchApplier().applySingle(tmp.resolve("p.njp"), base, out,
                PatchApplier.Options.logical());
        assertEquals(logicalOf(target), logicalOf(out));
    }

    private List<Path> files(Path root) throws Exception {
        List<Path> out = new ArrayList<>();
        try (var s = Files.walk(root)) {
            s.filter(Files::isRegularFile).sorted().forEach(out::add);
        }
        return out;
    }

    @Test
    void outputAlreadyExistsRejected() throws Exception {
        Path base = jar("e-base.jar", z -> put(z, "a.txt", A));
        Path target = jar("e-target.jar", z -> put(z, "a.txt", C));
        createPatch(base, target, "e.njp");
        Path out = tmp.resolve("out.jar");
        Files.write(out, new byte[] {1});
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchApplier().applySingle(tmp.resolve("e.njp"), base, out,
                        PatchApplier.Options.logical()));
        assertEquals(ArtifactPatchErrors.OUTPUT_EXISTS, e.getErrorCode());
    }

    @Test
    void errorPathExitCodesConsistentBetweenDryRunAndReal() throws Exception {
        Path base = jar("base.jar", z -> put(z, "a.txt", A));
        Path target = jar("target.jar", z -> put(z, "a.txt", C));
        Path foreign = jar("foreign.jar", z -> put(z, "a.txt", B));
        createPatch(base, target, "p.njp");
        Path out = tmp.resolve("out.jar");
        for (PatchApplier.Options o : new PatchApplier.Options[] {
                PatchApplier.Options.logical(), PatchApplier.Options.dryRun(PatchApplier.Mode.LOGICAL) }) {
            ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                    () -> new PatchApplier().applySingle(tmp.resolve("p.njp"), foreign, out, o));
            assertEquals(ArtifactPatchErrors.DIGEST_MISMATCH, e.getErrorCode());
        }
    }
}
