package io.nop.artifactpatch.cli;

import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 2 CLI wiring (plan 2669 exit criterion): {@code --base-tree/
 * --target-tree/--base-dir} must actually reach the core dir container path —
 * create produces a dir patch, apply materializes the tree, dry-run performs
 * zero destination writes.
 */
class Wave9DirCliTest {
    @TempDir
    Path tmp;

    private void write(Path root, String rel, String content) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    @Test
    void createBaseTreeTargetTreeAndApplyBaseDirReachDirCorePath() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        write(base, "a.txt", "old-a");
        write(base, "cfg/app.properties", "k=v");
        write(target, "a.txt", "new-a");
        write(target, "cfg/app.properties", "k=v");
        write(target, "new.txt", "added");

        Path patch = tmp.resolve("patch.nap");
        int createCode = NopArtifactPatchMain.run(new String[]{
                "create", "--base-tree", base.toString(), "--target-tree", target.toString(),
                "-o", patch.toString()});
        assertEquals(0, createCode, "create --base-tree/--target-tree must exit 0");
        assertTrue(Files.exists(patch), "dir patch written");
        String patchText = Files.readString(patch, StandardCharsets.ISO_8859_1);
        assertTrue(patchText.contains("META-INF/patch-manifest.json"));

        Path out = tmp.resolve("out");
        int applyCode = NopArtifactPatchMain.run(new String[]{
                "apply", "--patch", patch.toString(), "--base-dir", base.toString(),
                "--output-dir", out.toString()});
        assertEquals(0, applyCode, "apply --base-dir must exit 0");

        // the materialized tree has the target identity (core dir path ran)
        var ids = new DirScanner().scanIdentity(out);
        var targetIds = new DirScanner().scanIdentity(target);
        assertEquals(DirLogicalDigester.dirLogical(targetIds),
                DirLogicalDigester.dirLogical(ids));
        assertEquals("new-a", Files.readString(out.resolve("a.txt")));
        assertTrue(Files.exists(out.resolve("cfg/app.properties")), "unchanged file copied");
        assertTrue(Files.exists(out.resolve("new.txt")));
    }

    @Test
    void dryRunFlagsProduceZeroDestinationWrites() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        write(base, "a.txt", "old");
        write(target, "a.txt", "new");

        Path patchPath = tmp.resolve("never.nap");
        int createCode = NopArtifactPatchMain.run(new String[]{
                "create", "--base-tree", base.toString(), "--target-tree", target.toString(),
                "-o", patchPath.toString(), "--dry-run"});
        assertEquals(0, createCode);
        assertFalse(Files.exists(patchPath), "create --dry-run writes no patch");

        Path patch = tmp.resolve("patch.nap");
        NopArtifactPatchMain.run(new String[]{
                "create", "--base-tree", base.toString(), "--target-tree", target.toString(),
                "-o", patch.toString()});

        Path out = tmp.resolve("out");
        int applyCode = NopArtifactPatchMain.run(new String[]{
                "apply", "--patch", patch.toString(), "--base-dir", base.toString(),
                "--output-dir", out.toString(), "--dry-run"});
        assertEquals(0, applyCode);
        assertFalse(Files.exists(out), "apply --dry-run writes no destination tree");
        assertFalse(Files.exists(base.resolve(".nop-artifact-patch")),
                "apply --dry-run creates no control plane");
    }

    @Test
    void mutuallyExclusiveFlagsFailWithUsageError() throws Exception {
        Path base = tmp.resolve("base");
        write(base, "a.txt", "x");
        int code = NopArtifactPatchMain.run(new String[]{
                "create", "--base", base.toString(), "--base-tree", base.toString(),
                "--target-tree", base.toString(), "-o", tmp.resolve("x.nap").toString()});
        assertTrue(code != 0, "mixing --base with --base-tree must fail");
        int code2 = NopArtifactPatchMain.run(new String[]{
                "apply", "--patch", base.toString(), "--base", base.toString(),
                "--base-dir", base.toString(), "-o", base.toString()});
        assertTrue(code2 != 0, "mixing --base with --base-dir must fail");
    }
}
