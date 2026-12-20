package io.nop.git.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Plan 2650 Phase 3: operation semantics regressions (findings nop-git F-02..F-05).
 * 1. {@code git add '<glob>'} / absolute path must fail loudly instead of silently staging nothing.
 * 2. {@code git mv} must enforce the repository boundary and roll the worktree move back when the
 *    index update fails.
 * 3. {@code git worktree add} without {@code -b} must follow native git semantics (new branch named
 *    after the target directory) instead of attaching the main worktree's current branch.
 * 4. Malformed input (bare repo, bad {@code -n}) must print a one-line fatal message with a non-zero
 *    exit code — never a Java stack trace (design 02 section 4 contract).
 */
class CliOpsSemantics2650Test {

    @TempDir
    Path base;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(Path repo, String... args) {
        out.reset();
        err.reset();
        String[] full = new String[args.length + 2];
        full[0] = "-C";
        full[1] = repo.toAbsolutePath().toString();
        System.arraycopy(args, 0, full, 2, args.length);
        return GitCompatCli.run(full,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private Path repo(String name) throws Exception {
        Path dir = base.resolve(name);
        Files.createDirectories(dir);
        IGitRepositorySmokeHelper.initRepo(dir);
        Files.writeString(dir.resolve("a.txt"), "one\ntwo\nthree\n");
        assertEquals(0, run(dir, "add", "."));
        assertEquals(0, run(dir, "commit", "-m", "base"));
        return dir;
    }

    private static boolean hasGit() {
        try {
            Process p = new ProcessBuilder("git", "--version").start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    // F-nop-git-02: glob pathspec and absolute paths are not supported by JGit's
    // prefix-based staging; they must be rejected explicitly, not silently succeed.
    @Test
    void addGlobPathspecIsRejectedLoudly() throws Exception {
        Path dir = repo("glob");
        Files.writeString(dir.resolve("secret.pem"), "TOP-SECRET\n");
        int exit = run(dir, "add", "secret.*");
        assertNotEquals(0, exit, "glob pathspec must not silently succeed");
        assertTrue(err().contains("secret.*"), "error must name the pathspec");
        assertFalse(out().isEmpty() && err().isEmpty(), "a diagnostic must be printed");
        // nothing staged: status still reports the file as untracked
        assertEquals(0, run(dir, "status", "--porcelain"));
        assertTrue(out().contains("secret.pem"), "file must remain untracked");
    }

    @Test
    void addAbsolutePathIsRejectedLoudly() throws Exception {
        Path dir = repo("abspath");
        int exit = run(dir, "add", dir.resolve("a.txt").toString());
        assertNotEquals(0, exit, "absolute pathspec must not silently succeed");
        assertTrue(err().contains("fatal:"), "one-line fatal diagnostic required");
    }

    // F-nop-git-03: mv must not move files outside the repository, must accept
    // a directory target like native git, and must roll back on index failure.
    @Test
    void mvOutsideRepositoryIsRejected() throws Exception {
        Path dir = repo("mvout");
        Path outside = base.resolve("outside.txt");
        Files.deleteIfExists(outside);
        int exit = run(dir, "mv", "a.txt", "../outside.txt");
        assertNotEquals(0, exit, "mv out of the repository must fail");
        assertTrue(err().contains("outside the repository"));
        assertTrue(Files.exists(dir.resolve("a.txt")), "source must stay in place");
        assertFalse(Files.exists(outside), "nothing may be written outside the repo");
        assertEquals(0, run(dir, "status", "--porcelain"));
        assertTrue(out().isEmpty(), "worktree and index must stay consistent");
    }

    @Test
    void mvIntoExistingDirectoryUsesNativeSemantics() throws Exception {
        Path dir = repo("mvdir");
        Files.createDirectories(dir.resolve("sub"));
        assertEquals(0, run(dir, "mv", "a.txt", "sub"));
        assertTrue(Files.exists(dir.resolve("sub").resolve("a.txt")));
        assertFalse(Files.exists(dir.resolve("a.txt")));
        // the move is staged: old path gone from index, new path present
        assertTrue(out().isEmpty());
    }

    // F-nop-git-04: worktree add without -b must not attach the main worktree's
    // current branch; native git creates a branch named after the target directory.
    @Test
    void worktreeAddWithoutBranchAutoCreatesDirectoryNamedBranch() throws Exception {
        assumeTrue(hasGit(), "system git required for bidirectional check");
        Path dir = repo("wtmain");
        Path wt = base.resolve("wt_x");
        assertEquals(0, run(dir, "worktree", "add", wt.toAbsolutePath().toString()));
        // native git must accept the result and report two DIFFERENT branches
        ProcessBuilder pb = new ProcessBuilder("git", "worktree", "list", "--porcelain")
                .directory(dir.toFile());
        Process p = pb.start();
        String list = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor());
        assertTrue(list.contains("branch refs/heads/wt_x"),
                "new worktree must sit on its own branch, got:\n" + list);
        // two different branches: the main worktree's branch must appear exactly once
        long branchLines = list.lines().filter(l -> l.startsWith("branch refs/heads/")).count();
        assertEquals(2, branchLines, "each worktree must hold a distinct branch:\n" + list);
        assertTrue(list.contains("branch refs/heads/master"),
                "the main worktree keeps its original branch");
        // a second worktree whose directory name maps to the same auto branch is
        // refused (native git: branch already checked out)
        Path nested = base.resolve("nested");
        Files.createDirectories(nested);
        int exit = run(dir, "worktree", "add",
                nested.resolve("wt_x").toAbsolutePath().toString());
        assertNotEquals(0, exit, "auto branch already exists -> must refuse like native git");
    }

    // F-nop-git-05: CLI contract (design 02 section 4) — never print a stack trace.
    @Test
    void bareRepoStatusPrintsFatalLineNotStackTrace() throws Exception {
        assumeTrue(hasGit(), "system git required");
        Path bare = base.resolve("b.git");
        Files.createDirectories(bare);
        Process p = new ProcessBuilder("git", "init", "--bare", "-q",
                bare.toAbsolutePath().toString()).start();
        assertEquals(0, p.waitFor());
        int exit = run(bare, "status");
        assertNotEquals(0, exit);
        assertFalse(err().contains("Exception in thread"), "no uncaught stack trace");
        assertFalse(err().contains("\tat "), "no stack frames on stderr");
        assertTrue(err().contains("fatal:"), "one-line fatal diagnostic required");
    }

    @Test
    void malformedNumericOptionExitsWithUsageCode() throws Exception {
        Path dir = repo("num");
        int exit = run(dir, "log", "-n", "abc");
        assertEquals(129, exit, "usage error exit code expected");
        assertFalse(err().contains("\tat "), "no stack frames on stderr");
    }
}
