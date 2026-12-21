package io.nop.git.core;

import io.nop.git.api.DiffOptions;
import io.nop.git.api.IGitRepositoryService;
import io.nop.git.api.NopGitCommit;
import io.nop.git.api.NopGitDiffEntry;
import io.nop.git.api.NopGitException;
import io.nop.git.policy.IGitPolicyEngine;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 minors triage regressions (batch nop-git): F-nop-git-08 (worktree-side
 * diff size guard), F-nop-git-09 (pathspec expansion must not leak
 * neighbouring prefixes), F-nop-git-10 (rm -f on modified files, cherry-pick
 * parents and FAILED status).
 */
class JGitRepositoryServiceTriageTest {

    @TempDir
    Path base;

    private Path repo() throws Exception {
        Path dir = base.resolve("repo-" + System.nanoTime());
        Files.createDirectories(dir);
        try (IGitRepositoryService svc = IGitRepositoryService.init(dir.toFile(), "master")) {
            return dir;
        }
    }

    private void writeAndCommit(Path repo, String message, Path file, String content)
            throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        try (Git git = Git.open(repo.toFile())) {
            git.add().addFilepattern(repo.relativize(file).toString()).call();
            git.commit().setMessage(message).call();
        }
    }

    // F-nop-git-08: a worktree file above the size guard is reported binary
    // instead of being read whole into memory
    @Test
    void largeWorktreeFileDiffReportsBinary() throws Exception {
        Path dir = repo();
        Path file = dir.resolve("data/big.txt");
        writeAndCommit(dir, "base", file, "small\n");
        // 17 MB of small lines: above MAX_WORKTREE_DIFF_BYTES, text content
        var sb = new StringBuilder(17 * 1024 * 1024 + 4096);
        while (sb.length() <= 17 * 1024 * 1024)
            sb.append("0123456789ab\n");
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);

        try (IGitRepositoryService svc = IGitRepositoryService.open(dir.toFile())) {
            List<NopGitDiffEntry> entries = svc.diff(new DiffOptions(false, null, false));
            assertEquals(1, entries.size());
            assertTrue(entries.get(0).binary(),
                    "oversized worktree file must be treated as binary");
            assertEquals(0, entries.get(0).insertions());
            assertEquals(0, entries.get(0).deletions());
        }
    }

    // F-nop-git-09: expanding "src" must not pull in "srcfoo/..." files
    // (they would wrongly hit path rules written for "src/**")
    @Test
    void pathspecExpansionDoesNotMatchSiblingPrefix() throws Exception {
        Path dir = repo();
        writeAndCommit(dir, "base", dir.resolve("src/a.txt"), "a\n");
        writeAndCommit(dir, "more", dir.resolve("srcfoo/bar.txt"), "b\n");

        String policy = """
                version: "1.0"
                mode: enforce
                default_effect: deny
                audit_log: ".nop-git/audit.log"
                operations:
                  allow: [status, diff, log, add]
                  deny: [gc]
                  review: []
                path_rules:
                  - deny_paths: ["srcfoo/**"]
                """;
        Path policyFile = base.resolve("policy.yaml");
        Files.writeString(policyFile, policy);
        IGitPolicyEngine engine = io.nop.git.policy.DefaultGitPolicyEngine.fromConfig(
                io.nop.git.policy.GitPolicyLoader.load(policyFile), dir,
                new java.io.StringReader(""), () -> Long.MAX_VALUE / 2,
                new java.io.StringWriter());

        try (IGitRepositoryService svc = IGitRepositoryService.open(dir.toFile(), engine)) {
            Files.writeString(dir.resolve("src/a.txt"), "changed\n");
            // must not be denied: expansion of "src" must not include
            // "srcfoo/bar.txt" even though "srcfoo/**" is denied
            svc.add("src");
        }
    }

    // F-nop-git-10: `rm -f` removes a file with uncommitted modifications
    @Test
    void rmForceRemovesModifiedFile() throws Exception {
        Path dir = repo();
        Path file = dir.resolve("tracked.txt");
        writeAndCommit(dir, "base", file, "original\n");
        Files.writeString(file, "modified\n");

        try (IGitRepositoryService svc = IGitRepositoryService.open(dir.toFile())) {
            svc.rm("tracked.txt", false, true);
            assertFalse(Files.exists(file), "worktree file must be gone");
            assertEquals(List.of("tracked.txt"), svc.status().stagedRemoved());
        }
    }

    // F-nop-git-10: a picked commit carries its real parents; a FAILED
    // cherry-pick fails loudly instead of returning null
    @Test
    void cherryPickFailsLoudlyAndFillsParents() throws Exception {
        Path dir = repo();
        writeAndCommit(dir, "base", dir.resolve("a.txt"), "a\n");
        // branch with its own commit
        try (Git git = Git.open(dir.toFile())) {
            git.branchCreate().setName("side").call();
            git.checkout().setName("side").call();
            Files.writeString(dir.resolve("b.txt"), "b\n");
            git.add().addFilepattern("b.txt").call();
            git.commit().setMessage("side change").call();
            git.checkout().setName("master").call();
        }
        NopGitCommit picked;
        try (IGitRepositoryService svc = IGitRepositoryService.open(dir.toFile())) {
            picked = svc.cherryPick("side");
            assertNotNull(picked);
            assertFalse(picked.parentIds().isEmpty(),
                    "picked commit must report its parent ids");
        }

        // missing revision: loud failure, not a silent null
        try (IGitRepositoryService svc = IGitRepositoryService.open(dir.toFile())) {
            assertThrows(NopGitException.class, () -> svc.cherryPick("nosuchrev"));
        }
    }
}
