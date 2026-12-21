package io.nop.ib.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Working-tree change detection for --changed: NUL-delimited git output is
 * parsed into paths, and internal scratch dirs ({@code .nop-ib/}, {@code _tmp/})
 * are filtered out both at the root and nested — they must never widen scope.
 */
class TestGitChanges {

    private static void git(Path cwd, String... args) throws Exception {
        java.util.List<String> cmd = new java.util.ArrayList<>();
        cmd.add("git");
        cmd.addAll(java.util.Arrays.asList(args));
        Process p = new ProcessBuilder(cmd)
                .directory(cwd.toFile())
                .redirectError(java.lang.ProcessBuilder.Redirect.INHERIT)
                .start();
        p.getInputStream().readAllBytes();
        assertEquals(0, p.waitFor(), "git " + String.join(" ", args) + " failed");
    }

    @Test
    void nulDelimitedDiffAndUntrackedAreParsedAndScratchDirsFiltered(@TempDir Path root) throws Exception {
        git(root, "init", "-q");
        git(root, "config", "user.email", "t@t");
        git(root, "config", "user.name", "t");
        Files.createDirectories(root.resolve("src/main/java"));
        Files.createDirectories(root.resolve("_tmp/nop-ib"));
        Files.createDirectories(root.resolve("nested/_tmp"));
        Files.createDirectories(root.resolve("nested/.nop-ib"));
        Files.writeString(root.resolve("src/main/java/A.java"), "class A {}\n");
        Files.writeString(root.resolve("keep.txt"), "keep\n");
        git(root, "add", ".");
        git(root, "commit", "-qm", "init");

        // committed-file edit (diff path) + untracked files (ls-files path),
        // including scratch dirs that must be filtered on both paths
        Files.writeString(root.resolve("src/main/java/A.java"), "class A { int x; }\n");
        Files.writeString(root.resolve("untracked.txt"), "u\n");
        Files.writeString(root.resolve("_tmp/nop-ib/scratch.log"), "x\n");
        Files.writeString(root.resolve("nested/_tmp/scratch.log"), "x\n");
        Files.writeString(root.resolve("nested/.nop-ib/state.json"), "{}\n");

        List<String> paths = GitChanges.changedPaths(root);
        assertTrue(paths.contains("src/main/java/A.java"), "tracked edit must be detected");
        assertTrue(paths.contains("untracked.txt"), "untracked file must be detected");
        assertFalse(paths.contains("_tmp/nop-ib/scratch.log"), "root _tmp/ must be filtered");
        assertFalse(paths.contains("nested/_tmp/scratch.log"), "nested _tmp/ must be filtered");
        assertFalse(paths.contains("nested/.nop-ib/state.json"), "nested .nop-ib/ must be filtered");
        assertEquals(paths.stream().sorted().distinct().toList(), paths,
                "result must be sorted and deduplicated");
    }
}
