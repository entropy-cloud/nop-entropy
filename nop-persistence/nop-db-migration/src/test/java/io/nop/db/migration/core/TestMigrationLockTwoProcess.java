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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Cross-process evidence of the WI4 exits (D16): two real JVMs contend for the command lock
 * over one H2 file database ({@code AUTO_SERVER}), and a holder that is killed is recovered by
 * the lease of the next process.
 *
 * <p>The test JVM never opens the database: every role runs in a child JVM
 * ({@link TwoProcessMigrationHelper}) and the final assertions run in a child verifier too.
 * The child classpath is taken from {@code surefire.test.class.path} (the forked JVM's
 * {@code java.class.path} only contains the surefire booter jar) and the coordination is
 * marker files plus bounded waits; every failure reports the child output.</p>
 */
class TestMigrationLockTwoProcess {

    private static final long MARKER_TIMEOUT_MILLIS = 30_000L;
    private static final long B_STARTED_TIMEOUT_MILLIS = 10_000L;
    private static final long MIGRATE_EXIT_TIMEOUT_MILLIS = 120_000L;
    private static final long SHORT_WAIT_EXIT_TIMEOUT_MILLIS = 60_000L;
    private static final long RECOVERY_EXIT_TIMEOUT_MILLIS = 180_000L;
    private static final long VERIFY_EXIT_TIMEOUT_MILLIS = 120_000L;
    private static final long KILL_EXIT_TIMEOUT_MILLIS = 30_000L;

    private final List<Child> children = new ArrayList<>();

    private Path moduleDir;
    private Path workDir;
    private Path dbPath;
    private String classpath;

    @BeforeEach
    void setUp() throws Exception {
        moduleDir = moduleDir();
        classpath = childClasspath();
        workDir = moduleDir.resolve("target").resolve("two-process").resolve(UUID.randomUUID().toString());
        Files.createDirectories(workDir.resolve("db"));
        dbPath = workDir.resolve("db").resolve("migration");
    }

    @AfterEach
    void tearDown() {
        for (Child child : children) {
            if (child.process.isAlive()) {
                child.process.destroyForcibly();
                try {
                    child.process.waitFor(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    // ------------------------------------------------------------------ cases

    /**
     * Exit #1 (M1): A migrates while holding the command lock; B starts and contends; A is
     * released and finishes. B must observe the applied ledger and execute nothing, so the
     * probe change ran exactly once.
     */
    @Test
    void testConcurrentMigrateExecutesOnce() throws Exception {
        Child a = start("A", "--wait=30000", "--lease=10000");
        waitForMarker(a, "A-change-started", MARKER_TIMEOUT_MILLIS);

        Child b = start("B", "--wait=30000", "--lease=10000");
        waitForMarker(b, "B-started", B_STARTED_TIMEOUT_MILLIS);

        writeMarker("release-A");

        assertExit(a, 0, MIGRATE_EXIT_TIMEOUT_MILLIS);
        assertExit(b, 0, MIGRATE_EXIT_TIMEOUT_MILLIS);
        verify(TwoProcessMigrationHelper.PROBE_TABLE_CONCURRENT);
    }

    /**
     * Exit #2 (M2): a holder process acquires the lock with a 3s lease and is then killed.
     * The short-wait contender must see the typed {@code LOCK_TIMEOUT}; the next contender
     * reconnects to the orphaned H2 database, takes the lock over after the lease expired and
     * completes the migration exactly once.
     */
    @Test
    void testKilledHolderLeaseRecovered() throws Exception {
        Child holder = start("HOLD", "--wait=30000", "--lease=3000");
        waitForMarker(holder, "holding", MARKER_TIMEOUT_MILLIS);

        Child shortWait = start("B1", "--wait=500", "--lease=5000");
        waitForMarker(shortWait, "B1-started", B_STARTED_TIMEOUT_MILLIS);
        assertExit(shortWait, TwoProcessMigrationHelper.EXIT_LOCK_TIMEOUT, SHORT_WAIT_EXIT_TIMEOUT_MILLIS);
        assertTrue(shortWait.output().contains("TYPED_LOCK_TIMEOUT"),
                () -> "the short-wait contender must fail with the typed LOCK_TIMEOUT\n" + shortWait.output());

        holder.process.destroyForcibly();
        assertTrue(holder.process.waitFor(KILL_EXIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS),
                "the holder process must be gone before the recovery process starts");

        Child recovery = start("B2", "--wait=30000", "--lease=10000");
        assertExit(recovery, 0, RECOVERY_EXIT_TIMEOUT_MILLIS);
        verify(TwoProcessMigrationHelper.PROBE_TABLE_KILL);
    }

    // ------------------------------------------------------------------ protocol

    private void verify(String probeTable) throws Exception {
        Child verifier = start("VERIFY", "--version=" + TwoProcessMigrationHelper.VERSION,
                "--probe=" + probeTable);
        assertExit(verifier, 0, VERIFY_EXIT_TIMEOUT_MILLIS);
    }

    private Child start(String role, String... options) throws Exception {
        String label = role + "-" + (children.size() + 1);
        Path out = workDir.resolve(label + ".out");
        Path err = workDir.resolve(label + ".err");

        List<String> command = new ArrayList<>();
        command.add(javaExecutable());
        command.add("-cp");
        command.add(classpath);
        command.add(TwoProcessMigrationHelper.class.getName());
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
            child.process.waitFor(10, TimeUnit.SECONDS);
            fail(child.label + " did not exit within " + timeoutMillis + "ms\n" + child.output());
        }
        assertEquals(expected, child.process.exitValue(),
                () -> child.label + " exit code\n" + child.output());
    }

    private void writeMarker(String marker) throws Exception {
        Files.writeString(workDir.resolve(marker), "1");
    }

    // ------------------------------------------------------------------ environment

    /**
     * The child classpath: {@code surefire.test.class.path}. A missing/empty value or a value
     * that only contains the surefire booter jar is an explicit failure (never a skip).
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
