package io.nop.artifactpatch.core.merge;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.container.PatchContainerWriter;
import io.nop.artifactpatch.core.creator.DirPatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.StrategyConfig;
import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.json.CanonicalJson;
import io.nop.artifactpatch.core.manifest.Artifact;
import io.nop.artifactpatch.core.manifest.Op;
import io.nop.artifactpatch.core.scanner.JarScanner;
import io.nop.artifactpatch.core.sign.PatchSigner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 5 — recursive merge (design §12, roadmap WI62): dir-container
 * merge, zip-in-zip nested chains, dir+nested-archive merge, conflict codes,
 * intermediate-blob non-leak, signature non-inheritance and strategy-config
 * re-application to the final re-diff. Equivalence (O6 extension): applying
 * the merged patch M to the original base equals applying p1 then p2.
 */
class Wave9RecursiveMergeTest {
    @TempDir
    Path tmp;

    static final byte[] A = "content-a-1234567890".getBytes(StandardCharsets.UTF_8);
    static final byte[] B = "content-b-0987654321".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "content-c-final-state".getBytes(StandardCharsets.UTF_8);

    /**
     * Deterministic low-compressibility payload so archive diffs stay well
     * below the "patch not significantly smaller than target" size gate and
     * the nested-over-replace cost decisions are stable.
     */
    private static byte[] payload(int seed, int len) {
        byte[] data = new byte[len];
        new java.util.Random(seed).nextBytes(data);
        return data;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void writeFile(Path root, String rel, byte[] data) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, data);
    }

    private byte[] zipBytes(Map<String, byte[]> entries) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (var e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private void writeZip(Path root, String rel, Map<String, byte[]> entries) throws Exception {
        writeFile(root, rel, zipBytes(entries));
    }

    private static String containerLogical(Path jar) throws Exception {
        return LogicalDigester.containerLogical(new JarScanner().scan(jar));
    }

    private static String dirLogical(Path tree) throws Exception {
        return DirLogicalDigester.dirLogical(new DirScanner().scanIdentity(tree));
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }

    private static Artifact rootOf(Path patch) {
        var container = new ArtifactPatchContainerReader().read(patch);
        for (Artifact a : container.manifest().artifacts())
            if (a.parent() == null)
                return a;
        throw new IllegalStateException("patch without root artifact");
    }

    private static List<Op> opsOf(Path patch) {
        return rootOf(patch).ops();
    }

    private static Set<String> requiredBlobDigests(Path patch) {
        Set<String> required = new HashSet<>();
        var container = new ArtifactPatchContainerReader().read(patch);
        for (Artifact a : container.manifest().artifacts())
            for (Op op : a.ops())
                if (op.target() != null)
                    required.add(op.target().raw());
        return required;
    }

    private Path copyTree(Path from, String name) throws Exception {
        Path to = tmp.resolve(name);
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path dst = to.resolve(from.relativize(p));
                if (Files.isDirectory(p))
                    Files.createDirectories(dst);
                else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        return to;
    }

    // ------------------------------------------------------------------
    // dir-container merge equivalence (dirLogical == sequential apply)
    // ------------------------------------------------------------------

    @Test
    void dirContainerMergeEquivalentToSequentialApply() throws Exception {
        Path base = tmp.resolve("base-tree");
        Path mid = tmp.resolve("mid-tree");
        Path finalTree = tmp.resolve("final-tree");
        writeFile(base, "app.txt", A);
        writeFile(base, "conf/keep.txt", A);
        writeFile(mid, "app.txt", B);
        writeFile(mid, "conf/keep.txt", A);
        writeFile(finalTree, "app.txt", C);
        writeFile(finalTree, "conf/keep.txt", A);

        Path p1 = tmp.resolve("dir-p1.njp");
        new DirPatchCreator().create(base, mid, p1, DirPatchCreator.Options.defaults());
        Path p2 = tmp.resolve("dir-p2.njp");
        new DirPatchCreator().create(mid, finalTree, p2, DirPatchCreator.Options.defaults());

        Path merged = tmp.resolve("dir-merged.njp");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false,
                PatchMerger.Options.defaults());

        // apply M to a copy of the original base and compare dir identity
        Path baseCopy = copyTree(base, "dir-apply-base");
        Path out = tmp.resolve("dir-apply-out");
        new PatchApplier().applySet(merged, null, baseCopy, out,
                PatchApplier.Options.logical(), false);
        assertEquals(dirLogical(finalTree), dirLogical(out));
    }

    // ------------------------------------------------------------------
    // dir containing a nested archive patched through merge
    // ------------------------------------------------------------------

    @Test
    void dirWithNestedArchiveMergeEquivalentToSequentialApply() throws Exception {
        Path base = tmp.resolve("nb-base-tree");
        Path mid = tmp.resolve("nb-mid-tree");
        Path finalTree = tmp.resolve("nb-final-tree");
        writeZip(base, "libs/lib.jar", Map.of("x.txt", A, "big.bin", payload(11, 16384)));
        writeFile(base, "app.txt", A);
        writeZip(mid, "libs/lib.jar", Map.of("x.txt", A, "big.bin", payload(11, 16384)));
        writeFile(mid, "app.txt", B);
        // p2 patches the nested archive content and leaves app.txt untouched
        writeZip(finalTree, "libs/lib.jar", Map.of("x.txt", B, "big.bin", payload(11, 16384)));
        writeFile(finalTree, "app.txt", B);

        Path p1 = tmp.resolve("nb-p1.njp");
        new DirPatchCreator().create(base, mid, p1, DirPatchCreator.Options.defaults());
        Path p2 = tmp.resolve("nb-p2.njp");
        new DirPatchCreator().create(mid, finalTree, p2, DirPatchCreator.Options.defaults());

        Path merged = tmp.resolve("nb-merged.njp");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);

        Path baseCopy = copyTree(base, "nb-apply-base");
        Path out = tmp.resolve("nb-apply-out");
        new PatchApplier().applySet(merged, null, baseCopy, out,
                PatchApplier.Options.logical(), false);
        assertEquals(dirLogical(finalTree), dirLogical(out));

        // minimal level: the merged patch re-diffs to a nested child artifact,
        // not a whole-root replace, and app.txt stays a plain file replace
        boolean hasNested = opsOf(merged).stream().anyMatch(o -> "nested".equals(o.op()));
        assertTrue(hasNested, "merged dir patch must carry a nested child artifact op");
    }

    // ------------------------------------------------------------------
    // zip-in-zip nested-chain merge equivalence
    // ------------------------------------------------------------------

    @Test
    void zipInZipNestedChainMergeEquivalentToSequentialApply() throws Exception {
        // the inner jar carries a large unchanged incompressible bulk so the
        // auto §6.4 cost decision prefers the nested child patch over a
        // whole-entry replace for the small changed entry
        byte[] bulk = payload(21, 16384);
        byte[] innerA = zipBytes(new TreeMap<>(Map.of("big.bin", bulk,
                "inner.txt", payload(22, 1024))));
        byte[] innerB = zipBytes(new TreeMap<>(Map.of("big.bin", bulk,
                "inner.txt", payload(23, 1024))));
        byte[] innerC = zipBytes(new TreeMap<>(Map.of("big.bin", bulk,
                "inner.txt", payload(24, 1024))));

        Path base = tmp.resolve("zz-base.jar");
        Path mid = tmp.resolve("zz-mid.jar");
        Path finalJar = tmp.resolve("zz-final.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "app.txt", A);
            put(zos, "static.bin", payload(5, 32768));
            put(zos, "libs/inner.jar", innerA);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mid))) {
            put(zos, "app.txt", A);
            put(zos, "static.bin", payload(5, 32768));
            put(zos, "libs/inner.jar", innerB);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(finalJar))) {
            put(zos, "app.txt", A);
            put(zos, "static.bin", payload(5, 32768));
            put(zos, "libs/inner.jar", innerC);
        }

        Path p1 = tmp.resolve("zz-p1.njp");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        Path p2 = tmp.resolve("zz-p2.njp");
        new PatchCreator().create(mid, finalJar, p2, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("zz-merged.njp");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);

        Path applied = tmp.resolve("zz-applied.jar");
        new PatchApplier().applySingle(merged, base, applied, PatchApplier.Options.logical());
        assertEquals(containerLogical(finalJar), containerLogical(applied));

        // minimal level: the composed change is captured as a nested child
        // artifact change, not a whole-root replace-all
        assertTrue(opsOf(merged).stream().anyMatch(o -> "nested".equals(o.op())),
                "merged patch must re-diff to a nested child artifact change");
        assertTrue(opsOf(merged).stream().noneMatch(o -> "replace-all".equals(o.op())),
                "merged patch must not fall back to whole-root replace-all");
    }

    // ------------------------------------------------------------------
    // conflicts stay NJP-MERGE-CONFLICT on both container kinds
    // ------------------------------------------------------------------

    @Test
    void overlappingConflictsRejectedWithMergeConflictCode() throws Exception {
        // dir side: p1 base→branch1, p2 base→branch2 (overlapping app.txt)
        Path dirBase = tmp.resolve("cf-base-tree");
        Path branch1 = tmp.resolve("cf-branch1");
        Path branch2 = tmp.resolve("cf-branch2");
        writeFile(dirBase, "app.txt", A);
        writeFile(branch1, "app.txt", B);
        writeFile(branch2, "app.txt", C);
        Path dp1 = tmp.resolve("cf-dir-p1.njp");
        Path dp2 = tmp.resolve("cf-dir-p2.njp");
        new DirPatchCreator().create(dirBase, branch1, dp1, DirPatchCreator.Options.defaults());
        new DirPatchCreator().create(dirBase, branch2, dp2, DirPatchCreator.Options.defaults());
        Path dirMerged = tmp.resolve("cf-dir-merged.njp");
        ArtifactPatchException dirEx = assertThrows(ArtifactPatchException.class,
                () -> new PatchMerger().merge(dirBase, List.of(dp1, dp2), dirMerged, false));
        assertEquals(ArtifactPatchErrors.MERGE_CONFLICT, dirEx.getErrorCode());
        assertFalse(Files.exists(dirMerged), "conflict must not write the output");

        // jar side: same overlap
        Path jarBase = tmp.resolve("cf-base.jar");
        Path jBranch1 = tmp.resolve("cf-jb1.jar");
        Path jBranch2 = tmp.resolve("cf-jb2.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jarBase))) {
            put(zos, "app.txt", A);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jBranch1))) {
            put(zos, "app.txt", B);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jBranch2))) {
            put(zos, "app.txt", C);
        }
        Path jp1 = tmp.resolve("cf-jar-p1.njp");
        Path jp2 = tmp.resolve("cf-jar-p2.njp");
        new PatchCreator().create(jarBase, jBranch1, jp1, PatchCreator.Options.defaults());
        new PatchCreator().create(jarBase, jBranch2, jp2, PatchCreator.Options.defaults());
        Path jarMerged = tmp.resolve("cf-jar-merged.njp");
        ArtifactPatchException jarEx = assertThrows(ArtifactPatchException.class,
                () -> new PatchMerger().merge(jarBase, List.of(jp1, jp2), jarMerged, false));
        assertEquals(ArtifactPatchErrors.MERGE_CONFLICT, jarEx.getErrorCode());
        assertFalse(Files.exists(jarMerged), "conflict must not write the output");
    }

    // ------------------------------------------------------------------
    // intermediate blob non-leak
    // ------------------------------------------------------------------

    @Test
    void mergedPatchDropsIntermediateBlobs() throws Exception {
        Path base = tmp.resolve("bl-base.jar");
        Path mid = tmp.resolve("bl-mid.jar");
        Path finalJar = tmp.resolve("bl-final.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "a.txt", A);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mid))) {
            put(zos, "a.txt", B);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(finalJar))) {
            put(zos, "a.txt", C);
        }
        Path p1 = tmp.resolve("bl-p1.njp");
        Path p2 = tmp.resolve("bl-p2.njp");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        new PatchCreator().create(mid, finalJar, p2, PatchCreator.Options.defaults());

        Path merged = tmp.resolve("bl-merged.njp");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);

        var container = new ArtifactPatchContainerReader().read(merged);
        String intermediateSha = sha(B);
        assertFalse(container.blobs().containsKey(intermediateSha),
                "merged patch must not carry the intermediate-state payload");
        // every remaining blob is required by the final state (§12.3)
        Set<String> required = requiredBlobDigests(merged);
        assertTrue(required.containsAll(container.blobs().keySet()),
                "merged patch blobs must be a subset of final-state-required blobs");
    }

    // ------------------------------------------------------------------
    // signature non-inheritance (signed input → unsigned merged output)
    // ------------------------------------------------------------------

    @Test
    void signedInputYieldsUnsignedMergedOutput() throws Exception {
        Path base = tmp.resolve("sg-base-tree");
        Path mid = tmp.resolve("sg-mid-tree");
        Path finalTree = tmp.resolve("sg-final-tree");
        writeFile(base, "app.txt", A);
        writeFile(mid, "app.txt", B);
        writeFile(finalTree, "app.txt", C);

        Path p1 = tmp.resolve("sg-p1.njp");
        new DirPatchCreator().create(base, mid, p1, DirPatchCreator.Options.defaults());

        // sign p1 with a fresh Ed25519 key pair
        var unsigned = new ArtifactPatchContainerReader().read(p1);
        KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var envelope = PatchSigner.signWithKeyPair(unsigned.manifestBytes(),
                kp.getPrivate(), kp.getPublic());
        Path signedP1 = tmp.resolve("sg-p1-signed.njp");
        Files.write(signedP1, new PatchContainerWriter().write(unsigned.manifestBytes(),
                CanonicalJson.write(envelope), unsigned.blobs()));
        assertTrue(new ArtifactPatchContainerReader().read(signedP1).signatureBytes() != null,
                "fixture patch must be signed");

        Path p2 = tmp.resolve("sg-p2.njp");
        new DirPatchCreator().create(mid, finalTree, p2, DirPatchCreator.Options.defaults());

        // default: signed input without a trust decision is rejected
        Path rejected = tmp.resolve("sg-rejected.njp");
        ArtifactPatchException ex = assertThrows(ArtifactPatchException.class,
                () -> new PatchMerger().merge(base, List.of(signedP1, p2), rejected, false));
        assertEquals(ArtifactPatchErrors.SIGNATURE_UNVERIFIED, ex.getErrorCode());
        assertFalse(Files.exists(rejected));

        // with --trust-patch the merge succeeds and the output is unsigned
        Path merged = tmp.resolve("sg-merged.njp");
        new PatchMerger().merge(base, List.of(signedP1, p2), merged, false,
                new PatchMerger.Options(null, false, true));
        assertNull(new ArtifactPatchContainerReader().read(merged).signatureBytes(),
                "merged output must never inherit an input signature");

        // equivalence still holds through the signed-input path
        Path baseCopy = copyTree(base, "sg-apply-base");
        Path out = tmp.resolve("sg-apply-out");
        new PatchApplier().applySet(merged, null, baseCopy, out,
                PatchApplier.Options.logical(), false);
        assertEquals(dirLogical(finalTree), dirLogical(out));
    }

    // ------------------------------------------------------------------
    // strategy config is re-applied to the final re-diff (§12.1-5)
    // ------------------------------------------------------------------

    @Test
    void strategyConfigReappliedToFinalRediff() throws Exception {
        byte[] innerA = zipBytes(Map.of("inner.txt", payload(31, 16384)));
        byte[] innerC = zipBytes(Map.of("inner.txt", payload(33, 16384)));
        Path base = tmp.resolve("st-base.jar");
        Path mid = tmp.resolve("st-mid.jar");
        Path finalJar = tmp.resolve("st-final.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "static.bin", payload(6, 32768));
            put(zos, "libs/inner.jar", innerA);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mid))) {
            put(zos, "static.bin", payload(6, 32768));
            put(zos, "libs/inner.jar", innerA);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(finalJar))) {
            put(zos, "static.bin", payload(6, 32768));
            put(zos, "libs/inner.jar", innerC);
        }
        Path p1 = tmp.resolve("st-p1.njp");
        Path p2 = tmp.resolve("st-p2.njp");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        new PatchCreator().create(mid, finalJar, p2, PatchCreator.Options.defaults());

        // pin replace for the nested entry: the merged re-diff must honor it
        String configJson = "{\"rules\":[{\"match\":\"libs/inner.jar\","
                + "\"strategy\":\"replace\"}]}";
        Path config = tmp.resolve("st-config.json");
        Files.writeString(config, configJson, StandardCharsets.UTF_8);
        Path merged = tmp.resolve("st-merged.njp");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false,
                new PatchMerger.Options(StrategyConfig.load(config), false, false));

        List<Op> ops = opsOf(merged);
        assertTrue(ops.stream().anyMatch(o -> "replace".equals(o.op())
                        && "libs/inner.jar".equals(o.path())),
                "pinned replace must override the auto nested decision");
        assertTrue(ops.stream().noneMatch(o -> "nested".equals(o.op())),
                "pinned replace must suppress the nested child artifact");

        // equivalence still holds under the pinned strategy
        Path applied = tmp.resolve("st-applied.jar");
        new PatchApplier().applySingle(merged, base, applied, PatchApplier.Options.logical());
        assertEquals(containerLogical(finalJar), containerLogical(applied));
    }

    // ------------------------------------------------------------------
    // Phase 7 real matrix (WI64): A→B→C chain through a 3-level nested
    // tree; merged patch applied to A equals the sequential result
    // ------------------------------------------------------------------

    @Test
    void threeLevelNestedChainMergeEquivalentToSequentialApply() throws Exception {
        byte[] bulk = payload(71, 16384);
        byte[] innerA = zipBytes(new TreeMap<>(Map.of("deep.txt", payload(72, 1024),
                "big.bin", bulk)));
        byte[] innerB = zipBytes(new TreeMap<>(Map.of("deep.txt", payload(73, 1024),
                "big.bin", bulk)));
        byte[] innerC = zipBytes(new TreeMap<>(Map.of("deep.txt", payload(74, 1024),
                "big.bin", bulk)));
        byte[] midA = zipBytes(new TreeMap<>(Map.of("libs/inner.jar", innerA,
                "static.bin", payload(75, 8192))));
        byte[] midB = zipBytes(new TreeMap<>(Map.of("libs/inner.jar", innerB,
                "static.bin", payload(75, 8192))));
        byte[] midC = zipBytes(new TreeMap<>(Map.of("libs/inner.jar", innerC,
                "static.bin", payload(75, 8192))));

        Path base = tmp.resolve("tl-base.jar");
        Path mid = tmp.resolve("tl-mid.jar");
        Path finalJar = tmp.resolve("tl-final.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "app.txt", A);
            put(zos, "static.bin", payload(76, 32768));
            put(zos, "libs/mid.jar", midA);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(mid))) {
            put(zos, "app.txt", A);
            put(zos, "static.bin", payload(76, 32768));
            put(zos, "libs/mid.jar", midB);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(finalJar))) {
            put(zos, "app.txt", A);
            put(zos, "static.bin", payload(76, 32768));
            put(zos, "libs/mid.jar", midC);
        }

        Path p1 = tmp.resolve("tl-p1.njp");
        Path p2 = tmp.resolve("tl-p2.njp");
        new PatchCreator().create(base, mid, p1, PatchCreator.Options.defaults());
        new PatchCreator().create(mid, finalJar, p2, PatchCreator.Options.defaults());

        // sequential reference result
        Path sequential = tmp.resolve("tl-sequential.jar");
        new PatchApplier().applySingle(p1, base, sequential, PatchApplier.Options.logical());
        Path sequential2 = tmp.resolve("tl-sequential2.jar");
        new PatchApplier().applySingle(p2, sequential, sequential2,
                PatchApplier.Options.logical());

        // merged result applied straight to the original base
        Path merged = tmp.resolve("tl-merged.njp");
        new PatchMerger().merge(base, List.of(p1, p2), merged, false);
        Path mergedApplied = tmp.resolve("tl-merged-applied.jar");
        new PatchApplier().applySingle(merged, base, mergedApplied,
                PatchApplier.Options.logical());

        // merge equivalence (O6 extension, matrix level): merged == sequential
        assertEquals(containerLogical(sequential2), containerLogical(mergedApplied));
        assertEquals(containerLogical(finalJar), containerLogical(mergedApplied));
        // the composed change rides the nested chain, not a root replace-all
        assertTrue(opsOf(merged).stream().anyMatch(o -> "nested".equals(o.op())));
        assertTrue(opsOf(merged).stream().noneMatch(o -> "replace-all".equals(o.op())));
    }

    // ------------------------------------------------------------------
    // zip plumbing
    // ------------------------------------------------------------------

    private static void put(ZipOutputStream zos, String name, byte[] data) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

}
