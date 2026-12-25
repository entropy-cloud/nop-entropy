package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.DirPatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.creator.StrategyConfig;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import io.nop.artifactpatch.core.creator.StrategyConfig.Delete;
import io.nop.artifactpatch.core.creator.StrategyConfig.Strategy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 4 (plan 2669, WI61 + WI55): strategy config parsing and rule
 * resolution (design §6.4), delete gating (NAP-POLICY-VIOLATION), strategy
 * pinning, upgrade-mode semantics (replace-all rejected, deletes warn) and
 * the self-describing-ops invariant (apply never reads the config).
 */
class StrategyConfigDeleteSemanticsTest {
    @TempDir
    Path tmp;

    static final byte[] A = "alpha-entry".getBytes(StandardCharsets.UTF_8);
    static final byte[] C = "charlie-updated-entry".getBytes(StandardCharsets.UTF_8);

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private interface ZipWriter {
        void write(ZipOutputStream zos) throws Exception;
    }

    private Path jar(String name, ZipWriter writer) throws Exception {
        Path p = tmp.resolve(name);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            writer.write(zos);
        }
        return p;
    }

    private static void put(ZipOutputStream zos, String name, byte[] data) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] innerJar(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (var e : entries.entrySet())
                put(zos, e.getKey(), e.getValue());
        }
        return bos.toByteArray();
    }

    private static StrategyConfig config(String json) {
        return StrategyConfig.parse(json.getBytes(StandardCharsets.UTF_8));
    }

    /** Canonical 11-component create options (config / upgrade variants). */
    private static PatchCreator.Options opts(StrategyConfig config, boolean upgrade) {
        return new PatchCreator.Options(false, false, false, false, false, false,
                false, false, false, config, upgrade);
    }

    private static String firstOpOp(Path patch) throws Exception {
        var artifacts = new ArtifactPatchContainerReader().read(patch).manifest().artifacts();
        return artifacts.get(0).ops().get(0).op();
    }

    private static String logicalOf(Path jar) throws Exception {
        ContainerView view = new JarScanner().scan(jar);
        return LogicalDigester.containerLogical(view);
    }

    // ------------------------------------------------------------------
    // config parsing and rule order (§6.4)
    // ------------------------------------------------------------------

    @Test
    void lastMatchingRuleWins() {
        StrategyConfig c = config("""
                {"default": {"strategy": "auto", "delete": "allow"},
                 "rules": [
                   {"match": "a/**", "delete": "deny"},
                   {"match": "a/b.txt", "delete": "allow"},
                   {"match": "lib/*.jar", "strategy": "replace"},
                   {"match": "lib/app.jar", "strategy": "nested"}
                 ]}
                """);
        // last of two matching rules wins
        assertEquals(Delete.ALLOW, c.deleteFor("a/b.txt"));
        assertEquals(Delete.DENY, c.deleteFor("a/other.txt"));
        assertEquals(Strategy.NESTED, c.strategyFor("lib/app.jar"));
        assertEquals(Strategy.REPLACE, c.strategyFor("lib/other.jar"));
        // no match falls back to the explicit default
        assertEquals(Strategy.AUTO, c.strategyFor("elsewhere/x.txt"));
        assertEquals(Delete.ALLOW, c.deleteFor("elsewhere/x.txt"));
    }

    @Test
    void implicitDefaultIsAutoAllow() {
        StrategyConfig c = config("{\"rules\": []}");
        assertEquals(Strategy.AUTO, c.strategyFor("anything"));
        assertEquals(Delete.ALLOW, c.deleteFor("anything"));
    }

    @Test
    void invalidStrategyValueRejected() {
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> config("{\"default\": {\"strategy\": \"cheaper\"}}"));
        assertEquals(ArtifactPatchErrors.STRATEGY_INVALID, e.getErrorCode());
    }

    @Test
    void invalidDeleteValueRejected() {
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> config("{\"rules\": [{\"match\": \"x/**\", \"delete\": \"maybe\"}]}"));
        assertEquals(ArtifactPatchErrors.STRATEGY_INVALID, e.getErrorCode());
    }

    @Test
    void malformedJsonAndUnknownFieldRejected() {
        assertEquals(ArtifactPatchErrors.STRATEGY_INVALID,
                assertThrows(ArtifactPatchException.class,
                        () -> config("{\"default\":")).getErrorCode());
        assertEquals(ArtifactPatchErrors.STRATEGY_INVALID,
                assertThrows(ArtifactPatchException.class,
                        () -> config("{\"unknownField\": 1}")).getErrorCode());
        assertEquals(ArtifactPatchErrors.STRATEGY_INVALID,
                assertThrows(ArtifactPatchException.class,
                        () -> config("{\"default\": {\"match\": \"x\"}}")).getErrorCode());
    }

    // ------------------------------------------------------------------
    // delete gating (NAP-POLICY-VIOLATION, no partial output)
    // ------------------------------------------------------------------

    @Test
    void deleteDenyBlocksRemoveWithNoPartialOutput() throws Exception {
        Path base = jar("b.jar", z -> {
            put(z, "keep.txt", A);
            put(z, "gone.txt", C);
        });
        Path target = jar("t.jar", z -> put(z, "keep.txt", A));
        Path patch = tmp.resolve("denied.nap");
        StrategyConfig c = config(
                "{\"rules\": [{\"match\": \"gone.txt\", \"delete\": \"deny\"}]}");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(base, target, patch, opts(c, false)));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e.getErrorCode());
        assertFalse(Files.exists(patch), "failed create must not leave a patch file");
    }

    // ------------------------------------------------------------------
    // strategy pinning overrides cost / global switches
    // ------------------------------------------------------------------

    /** Outer jar carrying a nested jar whose inner data.txt changed. */
    private record NestedPair(Path base, Path target) {
    }

    private NestedPair nestedPair(String name, byte[] bigUnchanged) throws Exception {
        Map<String, byte[]> innerBase = new LinkedHashMap<>();
        innerBase.put("data.txt", A);
        innerBase.put("big.bin", bigUnchanged);
        Map<String, byte[]> innerTarget = new LinkedHashMap<>(innerBase);
        innerTarget.put("data.txt", C);
        byte[] baseInner = innerJar(innerBase);
        byte[] targetInner = innerJar(innerTarget);
        Path base = jar(name + "-base.jar", z -> put(z, "lib/app.jar", baseInner));
        Path target = jar(name + "-target.jar", z -> put(z, "lib/app.jar", targetInner));
        return new NestedPair(base, target);
    }

    @Test
    void nestedRuleForcesNestedOverNoRecursiveReplace() throws Exception {
        byte[] big = new byte[50_000];
        new java.util.Random(7).nextBytes(big);
        NestedPair pair = nestedPair("noRec", big);
        Path patchAuto = tmp.resolve("no-rec-auto.nap");
        // global switch --no-recursive: default auto policy never emits a
        // nested op (whole-entry replace; the artifact-level cost decision may
        // fold it further into replace-all for this small carrier jar)
        new PatchCreator().create(pair.base(), pair.target(), patchAuto,
                new PatchCreator.Options(false, false, false, true, false));
        assertNotEquals("nested", firstOpOp(patchAuto));

        // explicit nested rule overrides the global switch (config > switch)
        Path patchPinned = tmp.resolve("no-rec-pinned.nap");
        CreateReport r = new PatchCreator().create(pair.base(), pair.target(), patchPinned,
                // still --no-recursive: the explicit nested rule must override it
                new PatchCreator.Options(false, false, false, true, false, false,
                        false, false, false,
                        config("{\"rules\": [{\"match\": \"lib/app.jar\", "
                                + "\"strategy\": \"nested\"}]}"), false));
        assertEquals("nested", firstOpOp(patchPinned));
        assertEquals(1, r.nestedCount());
    }

    @Test
    void replaceRuleForcesReplaceOverCheaperNested() throws Exception {
        // big unchanged payload inside the nested jar makes auto pick nested
        byte[] big = new byte[50_000];
        new java.util.Random(11).nextBytes(big);
        NestedPair pair = nestedPair("rep", big);
        Path patchAuto = tmp.resolve("rep-auto.nap");
        new PatchCreator().create(pair.base(), pair.target(), patchAuto,
                PatchCreator.Options.defaults());
        assertEquals("nested", firstOpOp(patchAuto));

        Path patchPinned = tmp.resolve("rep-pinned.nap");
        new PatchCreator().create(pair.base(), pair.target(), patchPinned,
                opts(config("{\"rules\": [{\"match\": \"lib/app.jar\", "
                        + "\"strategy\": \"replace\"}]}"), false));
        assertEquals("replace", firstOpOp(patchPinned));
    }

    @Test
    void replaceAllPinnedAtArtifactRootIsHonored() throws Exception {
        Path base = jar("ra-b.jar", z -> put(z, "a.txt", A));
        Path target = jar("ra-t.jar", z -> put(z, "a.txt", C));
        Path patch = tmp.resolve("ra.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                opts(config("{\"rules\": [{\"match\": \"\", "
                        + "\"strategy\": \"replace-all\"}]}"), false));
        assertEquals("replace-all", r.strategy());
        assertEquals("replace-all", firstOpOp(patch));
    }

    @Test
    void replaceAllPinnedOnInnerEntryIsRejected() throws Exception {
        byte[] big = new byte[1000];
        new java.util.Random(3).nextBytes(big);
        NestedPair pair = nestedPair("raInner", big);
        Path patch = tmp.resolve("ra-inner.nap");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(pair.base(), pair.target(), patch,
                        opts(config("{\"rules\": [{\"match\": \"lib/app.jar\", "
                                + "\"strategy\": \"replace-all\"}]}"), false)));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e.getErrorCode());
    }

    // ------------------------------------------------------------------
    // upgrade mode (WI55): replace-all rejected, deletes warn
    // ------------------------------------------------------------------

    @Test
    void upgradeModeRejectsReplaceAllFromConfigAndSwitch() throws Exception {
        Path base = jar("up-b.jar", z -> put(z, "a.txt", A));
        Path target = jar("up-t.jar", z -> put(z, "a.txt", C));
        Path patch = tmp.resolve("up-ra.nap");
        // (a) explicit replace-all rule
        StrategyConfig c = config("{\"rules\": [{\"match\": \"\", "
                + "\"strategy\": \"replace-all\"}]}");
        ArtifactPatchException e1 = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(base, target, patch, opts(c, true)));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e1.getErrorCode());
        // (b) --prefer-replace-all switch
        ArtifactPatchException e2 = assertThrows(ArtifactPatchException.class,
                () -> new PatchCreator().create(base, target, patch,
                        new PatchCreator.Options(false, true, false, false, false, false,
                                false, false, false, null, true)));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e2.getErrorCode());
        assertFalse(Files.exists(patch));
    }

    @Test
    void upgradeModeDeleteWarnsAndStillCreatesApplicablePatch() throws Exception {
        byte[] big = new byte[50_000];
        new java.util.Random(13).nextBytes(big); // keeps the diff cheaper than
        // a whole-jar replace, so the upgrade run stays on the diff strategy
        Path base = jar("up-del-b.jar", z -> {
            put(z, "keep.txt", A);
            put(z, "gone.txt", C);
            put(z, "big.bin", big);
        });
        Path target = jar("up-del-t.jar", z -> {
            put(z, "keep.txt", A);
            put(z, "big.bin", big);
        });
        Path patch = tmp.resolve("up-del.nap");
        CreateReport r = new PatchCreator().create(base, target, patch, opts(null, true));
        assertEquals(1, r.removeCount());
        assertTrue(!r.warnings().isEmpty() && r.warnings().get(0).contains("gone.txt"),
                "upgrade mode must warn about the deletion: " + r.warnings());
        assertTrue(Files.exists(patch));

        // self-describing ops: apply succeeds with no strategy config involved
        Path out = tmp.resolve("up-del-out.jar");
        new PatchApplier().applySingle(patch, base, out, PatchApplier.Options.logical());
        assertEquals(logicalOf(target), logicalOf(out));
    }

    // ------------------------------------------------------------------
    // dir-side strategy / delete gating (DirPatchCreator)
    // ------------------------------------------------------------------

    private void writeFile(Path root, String rel, byte[] data) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, data);
    }

    @Test
    void dirDeleteDenyBlocksRemoveWithNoPartialOutput() throws Exception {
        Path baseTree = tmp.resolve("dir-base");
        Path targetTree = tmp.resolve("dir-target");
        writeFile(baseTree, "a.txt", A);
        writeFile(baseTree, "docs/old.txt", C);
        writeFile(targetTree, "a.txt", A);
        Path patch = tmp.resolve("dir-denied.nap");
        StrategyConfig c = config(
                "{\"rules\": [{\"match\": \"docs/**\", \"delete\": \"deny\"}]}");
        DirPatchCreator.Options options = new DirPatchCreator.Options(false, false, c, false);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new DirPatchCreator().create(baseTree, targetTree, patch, options));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e.getErrorCode());
        assertFalse(Files.exists(patch), "failed dir create must not leave a patch file");
    }

    @Test
    void dirNestedArchiveRejectsPinnedReplace() throws Exception {
        byte[] big = new byte[1000];
        new java.util.Random(5).nextBytes(big);
        byte[] innerBase = innerJar(Map.of("data.txt", A, "big.bin", big));
        byte[] innerTarget = innerJar(Map.of("data.txt", C, "big.bin", big));
        Path baseTree = tmp.resolve("dir2-base");
        Path targetTree = tmp.resolve("dir2-target");
        writeFile(baseTree, "lib/app.jar", innerBase);
        writeFile(targetTree, "lib/app.jar", innerTarget);
        Path patch = tmp.resolve("dir2.nap");
        StrategyConfig c = config(
                "{\"rules\": [{\"match\": \"lib/app.jar\", \"strategy\": \"replace\"}]}");
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new DirPatchCreator().create(baseTree, targetTree, patch,
                        new DirPatchCreator.Options(false, false, c, false)));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e.getErrorCode());
    }

    @Test
    void dirUpgradeModeDeleteWarnsAndStillCreatesApplicablePatch() throws Exception {
        Path baseTree = tmp.resolve("dir3-base");
        Path targetTree = tmp.resolve("dir3-target");
        writeFile(baseTree, "a.txt", A);
        writeFile(baseTree, "gone.txt", C);
        writeFile(targetTree, "a.txt", A);
        Path patch = tmp.resolve("dir3.nap");
        CreateReport r = new DirPatchCreator().create(baseTree, targetTree, patch,
                new DirPatchCreator.Options(false, false, null, true));
        assertTrue(!r.warnings().isEmpty() && r.warnings().get(0).contains("gone.txt"),
                "dir upgrade mode must warn about the deletion: " + r.warnings());
        assertTrue(Files.exists(patch));

        // self-describing dir ops: apply succeeds with no config present
        Path outDir = tmp.resolve("dir3-out");
        new PatchApplier().applySet(patch, null, baseTree, outDir,
                PatchApplier.Options.logical(), false);
        assertTrue(Files.exists(outDir.resolve("a.txt")));
        assertFalse(Files.exists(outDir.resolve("gone.txt")));
    }
}
