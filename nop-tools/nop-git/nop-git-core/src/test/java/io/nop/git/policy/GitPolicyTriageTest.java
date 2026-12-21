package io.nop.git.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 minors triage regressions (batch nop-git): F-nop-git-06 (approval key
 * normalization), F-nop-git-11 (concurrent-safe state, JSON control-char
 * escaping, audit failure degradation, timeout parse), F-nop-git-13
 * (symlink-resolving path canonicalization, deletion refspec flag).
 */
class GitPolicyTriageTest {

    @TempDir
    Path base;

    private static final String POLICY = """
            version: "1.0"
            mode: enforce
            default_effect: deny
            audit_log: ".nop-git/audit.log"
            review_timeout_seconds: 30
            operations:
              allow: [status, diff, log, add]
              deny: [gc]
              review: [reset, checkout]
            """;

    private IGitPolicyEngine engine(BufferedReader input, StringWriter reviewOut,
                                          Path projectRoot) {
        GitPolicyConfig config = GitPolicyLoader.load(write(POLICY));
        AtomicLong clock = new AtomicLong();
        return DefaultGitPolicyEngine.fromConfig(config, projectRoot, input,
                clock::getAndIncrement, reviewOut);
    }

    private Path write(String yaml) {
        try {
            Path file = base.resolve("policy-" + System.nanoTime() + ".yaml");
            Files.writeString(file, yaml);
            return file;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // F-nop-git-06: approval survives a rawCommand spelling change between
    // the CLI guard and the facade ("switch -b x" vs "checkout -b x")
    @Test
    void reviewApprovalMatchesAcrossRawCommandSpellings() {
        StringWriter reviewOut = new StringWriter();
        IGitPolicyEngine engine = engine(
                new BufferedReader(new StringReader("yes\n")), reviewOut, base);
        GitVerdict verdict = new GitVerdict(GitVerdict.Effect.REVIEW,
                List.of("operations.review"), "operation 'checkout' requires review");

        // CLI guard spelling: "switch" with the "-b" flag
        IGitOperationRequest cliRequest = GitRequests.builder("checkout", base.toString(),
                "switch -b feature").flag("-b").path("feature").build();
        assertTrue(engine.resolveReview(cliRequest, verdict));
        assertTrue(reviewOut.toString().contains("review required"),
                "first resolution must prompt");

        // facade spelling: different rawCommand, no "-b" flag on paths —
        // must be recognized as already approved without a second prompt
        StringWriter reviewOut2 = new StringWriter();
        IGitPolicyEngine engine2 = engine(
                new BufferedReader(new StringReader("yes\n")), reviewOut2, base);
        assertTrue(engine2.resolveReview(cliRequest, verdict));
        String first = reviewOut2.toString();

        IGitOperationRequest facadeRequest = GitRequests.builder("checkout", base.toString(),
                "checkout -b feature").canonicalFlag("-b").build();
        assertTrue(engine2.resolveReview(facadeRequest, verdict),
                "facade re-evaluation of the approved request must not prompt again");
        assertEquals(first, reviewOut2.toString(), "no second prompt may appear");
    }

    // F-nop-git-11: audit lines stay valid JSON with control characters
    @Test
    void auditEscapesControlCharacters() throws Exception {
        StringWriter reviewOut = new StringWriter();
        IGitPolicyEngine engine = engine(
                new BufferedReader(new StringReader("")), reviewOut, base);
        IGitOperationRequest request = GitRequests.of("status",
                "/work/repo\u0001tab\there", "status");
        engine.audit(request, GitVerdict.allow(), "ok");
        String line = Files.readString(base.resolve(".nop-git/audit.log"),
                StandardCharsets.UTF_8).trim();
        assertTrue(line.contains("\\u0001"), "raw 0x01 must be escaped: " + line);
        assertFalse(line.contains("\u0001"), "raw 0x01 must not appear verbatim");
    }

    // F-nop-git-11: an audit write failure must not throw after the
    // operation already ran
    @Test
    void auditWriteFailureDegradesToWarning() throws Exception {
        StringWriter reviewOut = new StringWriter();
        // audit_log points at a directory: every write fails
        Files.createDirectories(base.resolve(".nop-git/audit.log"));
        IGitPolicyEngine engine = engine(
                new BufferedReader(new StringReader("")), reviewOut, base);
        IGitOperationRequest request = GitRequests.of("status", "/work/repo", "status");
        engine.audit(request, GitVerdict.allow(), "ok");
        assertTrue(reviewOut.toString().contains("warning: cannot write audit log"),
                "failure must surface as a warning");
    }

    // F-nop-git-11: review_timeout_seconds as a YAML string parses with a
    // clear diagnostic instead of a ClassCastException
    @Test
    void reviewTimeoutRejectsNonNumericString() {
        String yaml = POLICY.replace("review_timeout_seconds: 30",
                "review_timeout_seconds: \"thirty\"");
        try {
            Path file = base.resolve("policy-bad-" + System.nanoTime() + ".yaml");
            Files.writeString(file, yaml);
            io.nop.git.api.NopGitException e = nopException(
                    () -> GitPolicyLoader.load(file));
            assertTrue(e.getMessage().contains("review_timeout_seconds"));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static io.nop.git.api.NopGitException nopException(Runnable r) {
        try {
            r.run();
        } catch (io.nop.git.api.NopGitException e) {
            return e;
        } catch (Exception e) {
            throw new AssertionError("expected NopGitException, got " + e, e);
        }
        throw new AssertionError("expected NopGitException, got none");
    }

    // F-nop-git-13: existing paths resolve symlinks so deny rules catch
    // access through a link into a denied directory
    @Test
    void canonicalizeResolvesSymlinksForExistingPaths() throws Exception {
        Path target = base.resolve("repo/secrets/key.pem");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "secret");
        Path link = base.resolve("repo/link");
        Files.createSymbolicLink(link, base.resolve("repo/secrets"));

        String canonical = GitRequests.canonicalize("link/key.pem", base.resolve("repo").toString());
        assertEquals("secrets/key.pem", canonical);

        // non-existing paths keep the logical normalized form
        String ghost = GitRequests.canonicalize("missing/../new.txt",
                base.resolve("repo").toString());
        assertEquals("new.txt", ghost);
    }

    // F-nop-git-13: the ":<target>" deletion refspec marks the canonical
    // delete flag and records the target branch
    @Test
    void refspecColonTargetMarksDelete() {
        IGitOperationRequest request = GitRequests.builder("push", "/work/repo", "push origin :main")
                .remote("origin", null).refspec(":main").build();
        assertTrue(request.flags().contains("--delete"),
                "deletion refspec must carry the --delete flag: " + request.flags());
        assertEquals("main", request.targetBranch());
        assertFalse(request.flags().contains("--force"));
    }

    // F-nop-git-09 companion: the engine reports whether path rules exist
    @Test
    void hasPathRulesReflectsConfiguration() {
        IGitPolicyEngine withRules = DefaultGitPolicyEngine.fromConfig(
                new GitPolicyConfig(GitPolicyMode.ENFORCE, "deny", null, 30, null,
                        new GitPolicyConfig.Operations(List.of(), List.of(), List.of()),
                        List.of(),
                        new GitPolicyConfig.ProtectedBranches(List.of(), null),
                        List.of(new GitPolicyConfig.PathRule(null, List.of("secrets/**"), List.of())),
                        null, List.of()),
                base, new BufferedReader(new StringReader("")),
                () -> Long.MAX_VALUE / 2, new StringWriter());
        assertTrue(withRules.hasPathRules());

        IGitPolicyEngine withoutRules = DefaultGitPolicyEngine.fromConfig(
                new GitPolicyConfig(GitPolicyMode.ENFORCE, "deny", null, 30, null,
                        new GitPolicyConfig.Operations(List.of(), List.of(), List.of()),
                        List.of(),
                        new GitPolicyConfig.ProtectedBranches(List.of(), null),
                        List.of(), null, List.of()),
                base, new BufferedReader(new StringReader("")),
                () -> Long.MAX_VALUE / 2, new StringWriter());
        assertFalse(withoutRules.hasPathRules());
    }
}
