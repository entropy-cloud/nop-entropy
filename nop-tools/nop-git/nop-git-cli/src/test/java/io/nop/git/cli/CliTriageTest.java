package io.nop.git.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.nop.git.cli.GitCompatCli.EXIT_OK;
import static io.nop.git.cli.GitCompatCli.EXIT_USAGE;
import org.eclipse.jgit.api.Git;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 minors triage regressions (batch nop-git): F-nop-git-07 (diff pathspec
 * is a usage error instead of silent amplification), F-nop-git-12
 * ({@code rev-parse --is-inside-work-tree} prints false for bare repos).
 */
class CliTriageTest {

    @TempDir
    Path base;

    private static int run(String[] argv, ByteArrayOutputStream out, ByteArrayOutputStream err) {
        return GitCompatCli.run(argv,
                new java.io.PrintStream(out, true, StandardCharsets.UTF_8),
                new java.io.PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private Path repoWithCommit() throws Exception {
        Path dir = base.resolve("repo-" + System.nanoTime());
        Files.createDirectories(dir);
        try (Git git = Git.init().setDirectory(dir.toFile()).setInitialBranch("master").call()) {
            Files.writeString(dir.resolve("a.txt"), "one\n");
            git.add().addFilepattern("a.txt").call();
            git.commit().setMessage("base").call();
        }
        return dir;
    }

    // F-nop-git-07: pathspec limiting fails loudly (129) instead of printing
    // a whole-tree diff with exit 0
    @Test
    void diffPathspecIsUsageError() throws Exception {
        Path dir = repoWithCommit();
        Files.writeString(dir.resolve("a.txt"), "two\n");

        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int exit = run(new String[]{"-C", dir.toString(), "diff", "--", "a.txt"}, out, err);
        assertEquals(EXIT_USAGE, exit);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("pathspec"),
                "must name the limitation: " + err);

        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        exit = run(new String[]{"-C", dir.toString(), "diff", "HEAD", "a.txt"}, out, err);
        assertEquals(EXIT_USAGE, exit);
    }

    // F-nop-git-07: --cached plus a revision was silently dropping the rev
    @Test
    void diffCachedWithRevIsUsageError() throws Exception {
        Path dir = repoWithCommit();
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int exit = run(new String[]{"-C", dir.toString(), "diff", "--cached", "HEAD"}, out, err);
        assertEquals(EXIT_USAGE, exit);
    }

    // F-nop-git-12: bare repository reports false, worktree repository true
    @Test
    void revParseInsideWorkTreeBareVsNormal() throws Exception {
        Path dir = repoWithCommit();
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int exit = run(new String[]{"-C", dir.toString(),
                "rev-parse", "--is-inside-work-tree"}, out, err);
        assertEquals(EXIT_OK, exit);
        assertEquals("true", out.toString(StandardCharsets.UTF_8).trim());

        Path bare = base.resolve("bare.git");
        io.nop.git.core.JGitRepositoryService.initBare(bare.toFile(), "master");
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        exit = run(new String[]{"-C", bare.toString(),
                "rev-parse", "--is-inside-work-tree"}, out, err);
        assertEquals(EXIT_OK, exit);
        assertEquals("false", out.toString(StandardCharsets.UTF_8).trim());
        assertFalse(out.toString(StandardCharsets.UTF_8).trim().isEmpty());
    }
}
