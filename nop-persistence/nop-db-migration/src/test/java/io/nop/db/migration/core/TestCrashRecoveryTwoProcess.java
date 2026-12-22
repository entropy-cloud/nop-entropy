/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.util.MavenDirHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Cross-process crash-injection evidence of WI7 Phase 4 (D11/F14): a real child JVM runs a
 * two-change migration over one H2 file database ({@code AUTO_SERVER}) and is
 * {@code destroyForcibly}'d at one checkpoint boundary; a second child then runs the ordinary
 * {@code migrate} command (its recovery preamble, not a direct classifier call) and a third
 * child verifies the final ledger state and probe effect.
 *
 * <p>Evidence responsibility is split: the deterministic constructed matrix
 * ({@code TestRecoveryExecution}) covers every decision row and guard/replay/capability
 * combination; this class only covers representative kill points and the "no blind replay"
 * database effect. The true DDL-transaction path is not claimed here: H2 implicitly commits
 * DDL, so the forced-true branch stays with the constructed matrix.</p>
 *
 * <p>Flaky policy: no assertion is ever retried. The only retry is the bounded
 * {@code AUTO_SERVER} takeover/reconnect inside a child process (attempts are printed). An
 * unstable case would be registered as flaky risk for WI10, never silently relaxed.</p>
 */
class TestCrashRecoveryTwoProcess {

    private static final long MARKER_TIMEOUT_MILLIS = 30_000L;
    private static final long KILL_EXIT_TIMEOUT_MILLIS = 30_000L;
    private static final long RECOVER_EXIT_TIMEOUT_MILLIS = 180_000L;
    private static final long VERIFY_EXIT_TIMEOUT_MILLIS = 120_000L;

    private final List<Child> children = new ArrayList<>();

    private Path moduleDir;
    private Path workDir;
    private Path dbPath;
    private String classpath;

    @BeforeEach
    void setUp() throws Exception {
        moduleDir = moduleDir();
        classpath = childClasspath();
        workDir = moduleDir.resolve("target").resolve("crash-recovery").resolve(UUID.randomUUID().toString());
        Files.createDirectories(workDir.resolve("db"));
        dbPath = workDir.resolve("db").resolve("migration");
    }

    @AfterEach
    void tearDown() throws Exception {
        // fixed cleanup order: kill the children and wait for their exit. The work directory is
        // removed by a passing case; a failed case keeps it (with the child output) for diagnosis.
        for (Child child : children) {
            if (child.process.isAlive()) {
                child.process.destroyForcibly();
                child.process.waitFor(KILL_EXIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            }
        }
        children.clear();
    }

    // ------------------------------------------------------------------ kill points

    /**
     * C1: the history row is {@code RUNNING} and no change was ever started. Recovery resumes
     * from the first change; both changes execute exactly once.
     */
    @Test
    void testKillBeforeFirstChangeIntentResumesFirstChangeSafely() throws Exception {
        runKillCase("before-intent-0", CrashRecoveryProcessHelper.SECOND_INSERT,
                0, "SUCCEEDED", "present", 1, "SUCCEEDED,SUCCEEDED");
    }

    /**
     * C2: the intent row exists but the change was never executed. The guard is
     * {@code UNSATISFIED} and WI7 never auto-retries, so recovery is an explicit {@code DIRTY}.
     */
    @Test
    void testKillAfterIntentBeforeExecutionIsDirtyWithoutRetry() throws Exception {
        runKillCase("after-intent-0", CrashRecoveryProcessHelper.SECOND_INSERT,
                CrashRecoveryProcessHelper.EXIT_TYPED_DIRTY, "DIRTY", "absent", 0, "RUNNING");
    }

    /**
     * C3/C5 (single statement): the table exists but the result row is missing. The guard
     * proves {@code SATISFIED}, recovery records {@code ALREADY_SATISFIED} without executing
     * the change again, then continues with the next change.
     */
    @Test
    void testKillAfterExecutionBeforeResultUsesGuardEvidenceAndContinues() throws Exception {
        runKillCase("after-execute-0", CrashRecoveryProcessHelper.SECOND_INSERT,
                0, "SUCCEEDED", "present", 1, "ALREADY_SATISFIED,SUCCEEDED");
    }

    /**
     * C6: the first result row is written, the next intent row is not. Recovery continues with
     * the next change and the probe insert runs exactly once.
     */
    @Test
    void testKillAfterResultBeforeNextChangeContinuesNextChange() throws Exception {
        runKillCase("before-intent-1", CrashRecoveryProcessHelper.SECOND_INSERT,
                0, "SUCCEEDED", "present", 1, "SUCCEEDED,SUCCEEDED");
    }

    /**
     * C8: every change succeeded, only the history commit point is missing. Recovery finalizes
     * {@code SUCCEEDED} and executes nothing again.
     */
    @Test
    void testKillBeforeHistoryTerminalFinalizesSucceeded() throws Exception {
        runKillCase("before-history-SUCCEEDED", CrashRecoveryProcessHelper.SECOND_INSERT,
                0, "SUCCEEDED", "present", 1, "SUCCEEDED,SUCCEEDED");
    }

    /**
     * C5 on a data change: the {@code sql} insert already executed but its result row is
     * missing. No guard exists, so recovery is {@code DIRTY} and the insert is not executed a
     * second time (the probe row count stays exactly one).
     */
    @Test
    void testKillAfterDataChangeExecutionNeverReplaysIt() throws Exception {
        runKillCase("after-execute-1", CrashRecoveryProcessHelper.SECOND_INSERT,
                CrashRecoveryProcessHelper.EXIT_TYPED_DIRTY, "DIRTY", "present", 1,
                "SUCCEEDED,RUNNING");
    }

    /**
     * C7: the failure summary is partially written (change {@code FAILED}, history still
     * {@code RUNNING}). Recovery never retries: it marks {@code DIRTY}.
     */
    @Test
    void testKillAfterFailureSummaryBeforeHistoryDirtyBlocks() throws Exception {
        runKillCase("before-history-DIRTY", CrashRecoveryProcessHelper.SECOND_INVALID,
                CrashRecoveryProcessHelper.EXIT_TYPED_DIRTY, "DIRTY", "present", 0,
                "SUCCEEDED,FAILED");
    }

    // ------------------------------------------------------------------ protocol

    private void runKillCase(String killPoint, String secondChange, int expectedRecoverExit,
                             String expectedState, String expectedTable, int expectedRows,
                             String expectedChanges) throws Exception {
        Child crash = start("CRASH", "--kill-point=" + killPoint, "--second-change=" + secondChange);
        waitForMarker(crash, killPoint, MARKER_TIMEOUT_MILLIS);
        crash.process.destroyForcibly();
        assertTrue(crash.process.waitFor(KILL_EXIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS),
                "the killed process must be gone before the recovery process starts\n" + crash.output());

        Child recover = start("RECOVER", "--second-change=" + secondChange);
        assertExit(recover, expectedRecoverExit, RECOVER_EXIT_TIMEOUT_MILLIS);
        assertTrue(recover.output().contains("RECOVERY:PREAMBLE residues=1"),
                () -> "the recovery must run the migrate preamble on the residue, not call a "
                        + "classifier directly\n" + recover.output());
        if (expectedRecoverExit == CrashRecoveryProcessHelper.EXIT_TYPED_DIRTY) {
            assertTrue(recover.output().contains("TYPED_DIRTY"),
                    () -> "an unsafe residue must end in the typed DIRTY error\n" + recover.output());
        }

        Child verify = start("VERIFY", "--expect-state=" + expectedState,
                "--expect-attempt=1", "--expect-table=" + expectedTable,
                "--expect-rows=" + expectedRows, "--expect-changes=" + expectedChanges);
        assertExit(verify, 0, VERIFY_EXIT_TIMEOUT_MILLIS);
        assertTrue(verify.output().contains("VERIFY:OK"),
                () -> "the verifier must report its checked assertions\n" + verify.output());
        deleteRecursively(workDir);
    }

    private Child start(String role, String... options) throws Exception {
        String label = role + "-" + (children.size() + 1);
        Path out = workDir.resolve(label + ".out");
        Path err = workDir.resolve(label + ".err");

        List<String> command = new ArrayList<>();
        command.add(javaExecutable());
        command.add("-cp");
        command.add(classpath);
        command.add(CrashRecoveryProcessHelper.class.getName());
        command.add("--role=" + role);
        command.add("--db=" + dbPath);
        command.add("--work=" + workDir);
        command.addAll(Arrays.asList(options));

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(moduleDir.toFile());
        builder.redirectOutput(out.toFile());
        builder.redirectError(err.toFile());
        Child child = new Child(label, builder.start(), out, err);
        children.add(child);
        return child;
    }

    private void waitForMarker(Child child, String marker, long timeoutMillis) throws Exception {
        Path markerFile = workDir.resolve(marker);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (Files.exists(markerFile)) {
                return;
            }
            if (!child.process.isAlive()) {
                fail(child.label + " exited with " + child.process.exitValue()
                        + " before writing marker " + marker + "\n" + child.output());
            }
            Thread.sleep(50L);
        }
        child.process.destroyForcibly();
        fail(child.label + " did not write marker " + marker + " within " + timeoutMillis
                + "ms\n" + child.output());
    }

    private void assertExit(Child child, int expected, long timeoutMillis) throws Exception {
        if (!child.process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
            child.process.destroyForcibly();
            child.process.waitFor(KILL_EXIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            fail(child.label + " did not exit within " + timeoutMillis + "ms\n" + child.output());
        }
        assertEquals(expected, child.process.exitValue(),
                () -> child.label + " exit code\n" + child.output());
    }

    // ------------------------------------------------------------------ environment

    /**
     * The child classpath: {@code surefire.test.class.path}. A missing/empty value or a value
     * that only contains the surefire booter jar is an explicit failure (never a skip). Same
     * contract as the WI4 two-process test.
     */
    static String childClasspath() {
        String classpath = System.getProperty("surefire.test.class.path");
        assertNotNull(classpath, "surefire.test.class.path is not set: the test must run in a "
                + "surefire fork so the child JVM can be started with the real test classpath");
        assertTrue(!classpath.trim().isEmpty(), "surefire.test.class.path is empty");
        String[] entries = classpath.split(File.pathSeparator);
        if (entries.length == 1 && entries[0].contains("surefire") && entries[0].endsWith(".jar")) {
            fail("surefire.test.class.path only contains the surefire booter jar: " + classpath);
        }
        return classpath;
    }

    private Path moduleDir() {
        File dir = MavenDirHelper.projectDir(getClass());
        if (dir == null) {
            dir = new File(System.getProperty("user.dir"));
        }
        return dir.toPath().toAbsolutePath();
    }

    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static void deleteRecursively(Path dir) throws Exception {
        try (Stream<Path> paths = Files.walk(dir)) {
            List<Path> ordered = new ArrayList<>();
            paths.forEach(ordered::add);
            ordered.sort(Comparator.reverseOrder());
            for (Path path : ordered) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static final class Child {
        final String label;
        final Process process;
        final Path out;
        final Path err;

        Child(String label, Process process, Path out, Path err) {
            this.label = label;
            this.process = process;
            this.out = out;
            this.err = err;
        }

        String output() {
            StringBuilder text = new StringBuilder();
            text.append("--- ").append(label).append(" stdout ---\n").append(read(out));
            text.append("--- ").append(label).append(" stderr ---\n").append(read(err));
            text.append("--- work dir ---\n").append(out.getParent());
            return text.toString();
        }

        private static String read(Path file) {
            try {
                return Files.exists(file) ? Files.readString(file) : "<missing>";
            } catch (Exception e) {
                return "<unreadable: " + e + ">";
            }
        }
    }
}
