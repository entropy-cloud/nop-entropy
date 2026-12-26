package io.nop.ib.junit;

import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-subprocess integration pins for {@link JUnitWorkerPool} (DF-13b / TEST-05):
 * verifies worker reuse across multiple classes, retirement at maxClassesPerWorker=1,
 * single-class failure isolation (sibling class still executes), and watchdog kill.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class TestJUnitWorkerPool {

    public static class PassA {
        @Test
        void a1() {
        }
    }

    public static class PassB {
        @Test
        void b1() {
        }
    }

    public static class HungProbe {
        @Test
        void hangForever() throws Exception {
            Thread.sleep(60_000L);
        }
    }

    public static class FailFastBoom {
        @Test
        void boom() {
            throw new AssertionError("expected fail-fast failure");
        }
    }

    /**
     * Re-points System.out at a poisoned stream and leaves it: the next class
     * writing to System.out fails unless the worker restored the stream.
     */
    public static class StreamHijack {
        @Test
        void replacesStdout() {
            System.setOut(new java.io.PrintStream(new java.io.OutputStream() {
                @Override
                public void write(int b) {
                    throw new AssertionError("hijacked stdout leaked into the next class");
                }
            }));
        }
    }

    public static class AfterHijackWritesStdout {
        @Test
        void writesToStdout() {
            System.out.print("x");
        }
    }

    /** Writes a protocol-shaped line straight to fd 1, without the worker nonce. */
    public static class ForgedProtocolProbe {
        @Test
        void writesForgedProtocolLine() throws Exception {
            java.io.PrintStream realOut = new java.io.PrintStream(
                    new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8");
            realOut.println("@@NOP-IB@@{\"class\":\"" + ForgedProtocolProbe.class.getName()
                    + "\",\"tests\":1,\"failures\":0,\"skipped\":0}");
            realOut.flush();
        }
    }

    /** The worker protocol owns stdin: test code must see EOF. */
    public static class StdinEofProbe {
        @Test
        void stdinIsEof() throws Exception {
            assertEquals(-1, System.in.read());
        }
    }

    /** Spawns a long-lived child then hangs: teardown must kill the child. */
    public static class ChildSpawnProbe {
        @Test
        void spawnsChildAndHangs() throws Exception {
            Process child = new ProcessBuilder("sleep", "60").start();
            java.nio.file.Files.writeString(
                    Path.of(System.getProperty("user.dir"), "nop-ib-child.pid"),
                    String.valueOf(child.pid()));
            Thread.sleep(60_000L);
        }
    }

    private IbModel model(Path repo) {
        IbModel m = new IbModel();
        m.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("worker-probe");
        mod.setBasedir("");
        m.addModule(mod);
        return m;
    }

    private ClasspathMaterializer.Materialized currentClasspath() {
        List<String> entries = List.of(System.getProperty("java.class.path")
                .split(Pattern.quote(File.pathSeparator)));
        return new ClasspathMaterializer.Materialized(entries, List.of());
    }

    @Test
    void reusesSingleWorkerAcrossMultipleClassesAndRetiresCleanly(@TempDir Path repo) {
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 20_000L);
        JUnitForkExecutor.ForkResult res = pool.run(List.of(PassA.class.getName(), PassB.class.getName()));
        assertEquals(0, res.exitCode(), "both probe classes must pass: " + res.summary() + " " + res.warnings());
        assertEquals(2, ((Number) res.summary().get("tests")).intValue());
        assertEquals(0, ((Number) res.summary().get("failures")).intValue());

        // maxClassesPerWorker=1 forces retirement between classes
        JUnitWorkerPool retiringPool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 1, 20_000L);
        JUnitForkExecutor.ForkResult res2 = retiringPool.run(List.of(PassA.class.getName(), PassB.class.getName()));
        assertEquals(0, res2.exitCode(), "retired workers must still complete all classes");
        assertEquals(2, ((Number) res2.summary().get("tests")).intValue());
    }

    @Test
    void emitsLiveStartEndAndFailureLines(@TempDir Path repo) {
        IbModel m = model(repo);
        java.util.List<String> lines = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 20_000L, lines::add);
        JUnitForkExecutor.ForkResult res = pool.run(
                List.of(PassA.class.getName(), FailFastBoom.class.getName()));
        assertEquals(1, res.exitCode(), "boom must fail: " + res.summary());
        assertTrue(lines.stream().anyMatch(l -> l.contains("RUN   " + PassA.class.getName())), String.valueOf(lines));
        assertTrue(lines.stream().anyMatch(l -> l.contains("PASS  " + PassA.class.getName())), String.valueOf(lines));
        assertTrue(lines.stream().anyMatch(l -> l.contains("RUN   " + FailFastBoom.class.getName())), String.valueOf(lines));
        assertTrue(lines.stream().anyMatch(l -> l.contains("FAIL  " + FailFastBoom.class.getName())), String.valueOf(lines));
        assertTrue(lines.stream().anyMatch(l -> l.contains("ERROR " + FailFastBoom.class.getName())
                && l.contains("expected fail-fast failure")), "failure detail must be emitted with the class result: " + lines);
    }

    @Test
    void watchdogKillsHungClassWithoutAbortingSiblingClass(@TempDir Path repo) {
        IbModel m = model(repo);
        // 4s watchdog kills 60s HungProbe while giving PassA headroom under parallel CI load
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 2, 10, 4_000L);
        long t0 = System.currentTimeMillis();
        JUnitForkExecutor.ForkResult res = pool.run(List.of(HungProbe.class.getName(), PassA.class.getName()));
        long elapsed = System.currentTimeMillis() - t0;
        assertNotEquals(0, res.exitCode(), "hung class must cause non-zero exit");
        assertTrue(((Number) res.summary().get("failures")).intValue() >= 1,
                "hung class must be recorded as a failure: " + res.summary());
        assertTrue(((Number) res.summary().get("tests")).intValue() >= 1,
                "sibling PassA must still execute despite HungProbe failing: " + res.summary());
        assertEquals(Boolean.TRUE, res.summary().get("timedOut"),
                "a watchdog kill must be an explicit timeout fact: " + res.summary());
        List<String> timeoutWarnings = res.warnings().stream()
                .filter(w -> w.contains("timed out")).toList();
        assertEquals(1, timeoutWarnings.size(),
                "exactly one timeout record: " + res.warnings());
        assertTrue(timeoutWarnings.get(0).contains("not retried"),
                "a deterministic timeout must not be retried: " + res.warnings());
        @SuppressWarnings("unchecked")
        List<Map<String, String>> failed =
                (List<Map<String, String>>) res.summary().get("failed");
        assertEquals(1, failed.stream()
                        .filter(d -> HungProbe.class.getName().equals(d.get("class"))).count(),
                "exactly one failure detail for the hung class: " + res.summary());
        assertTrue(elapsed < 2 * 4_000L + 15_000L,
                "only one watchdog period may be consumed, took " + elapsed + "ms");
        assertFalse(String.valueOf(res.summary().get("missingClasses"))
                        .contains(HungProbe.class.getName()),
                "a timed-out class is a failure, never 'missing': " + res.summary());
    }

    @Test
    void streamHijackDoesNotBreakProtocolOrNextClass(@TempDir Path repo) {
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 20_000L);
        JUnitForkExecutor.ForkResult res = pool.run(
                List.of(StreamHijack.class.getName(),
                        AfterHijackWritesStdout.class.getName()));
        assertEquals(0, res.exitCode(),
                "a test re-pointing System.out must not lose the protocol, and the"
                        + " next class must see the restored stream: "
                        + res.summary() + " " + res.warnings());
        assertEquals(2, ((Number) res.summary().get("tests")).intValue());
    }

    @Test
    void forgedProtocolLineIsNeverAcceptedAsAGreenResult(@TempDir Path repo) {
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 20_000L);
        JUnitForkExecutor.ForkResult res =
                pool.run(List.of(ForgedProtocolProbe.class.getName()));
        assertNotEquals(0, res.exitCode(),
                "a forged protocol line must never yield a green module: " + res.summary());
        assertTrue(((Number) res.summary().get("failures")).intValue() >= 1,
                "the forging class must be recorded as a failure: " + res.summary());
    }

    @Test
    void testCodeSeesEofStdin(@TempDir Path repo) {
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 20_000L);
        JUnitForkExecutor.ForkResult res = pool.run(List.of(StdinEofProbe.class.getName()));
        assertEquals(0, res.exitCode(),
                "test code reading stdin must get EOF, not the protocol pipe: "
                        + res.summary() + " " + res.warnings());
    }

    @Test
    void workerTeardownKillsSpawnedChildren(@TempDir Path repo) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                System.getProperty("os.name").toLowerCase().contains("win"),
                "POSIX child-process probe");
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 4_000L);
        pool.run(List.of(ChildSpawnProbe.class.getName()));
        Path pidFile = repo.resolve("nop-ib-child.pid");
        long pid = -1;
        for (int i = 0; i < 50 && pid < 0; i++) {
            if (java.nio.file.Files.exists(pidFile))
                pid = Long.parseLong(java.nio.file.Files.readString(pidFile).trim());
            else
                Thread.sleep(100);
        }
        assertTrue(pid > 0, "probe must have recorded its child pid");
        boolean alive = true;
        for (int i = 0; i < 50 && alive; i++) {
            alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            if (alive)
                Thread.sleep(100);
        }
        assertFalse(alive, "child process " + pid + " must not survive worker teardown");
    }

    @Test
    void legacyRequestWithoutNonceStillRuns(@TempDir Path repo) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb = new ProcessBuilder(javaBin, "-cp",
                System.getProperty("java.class.path"),
                IbJUnitRunner.class.getName(), "--worker", "");
        pb.directory(repo.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        try {
            try (var w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                    p.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                w.write("{\"cmd\":\"run\",\"class\":\"" + PassA.class.getName() + "\"}\n");
                w.write("{\"cmd\":\"shutdown\"}\n");
            }
            assertTrue(p.waitFor(60, TimeUnit.SECONDS), "legacy worker must exit");
            String out = new String(p.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(out.contains("\"class\":\"" + PassA.class.getName() + "\""), out);
            assertTrue(out.contains("\"tests\":1"), out);
            assertFalse(out.contains("\"nonce\""),
                    "a legacy request must not invent a nonce: " + out);
        } finally {
            p.destroyForcibly();
        }
    }

    /** Plan 2601 G4a: Windows backslash classpath paths resolve JUnit artifacts cleanly without suffix collisions. */
    @Test
    void windowsBackslashClasspathDetectsArtifactsAndPreventsSuffixCollision(@TempDir Path repo) {
        List<String> winEntries = List.of(
                "C:\\Users\\dev\\.m2\\repository\\org\\junit\\platform\\junit-platform-commons\\1.10.2\\junit-platform-commons-1.10.2.jar",
                "C:\\Users\\dev\\.m2\\repository\\com\\evil\\my-junit-platform-launcher-1.10.2.jar",
                "C:\\Users\\dev\\.m2\\repository\\org\\junit\\platform\\junit-platform-launcher\\1.10.2\\junit-platform-launcher-1.10.2.jar",
                "C:\\Users\\dev\\.m2\\repository\\org\\mockito\\mockito-core\\5.11.0\\mockito-core-5.11.0.jar");
        assertEquals("1.10.2", JUnitWorkerPool.detectPlatformVersion(winEntries));
        assertEquals("1.10.2", JUnitForkExecutor.detectPlatformVersion(winEntries));

        JUnitForkExecutor exec = new JUnitForkExecutor(model(repo));
        Path located = exec.locateArtifactJar("org.junit.platform", "junit-platform-launcher",
                "1.10.2", null, winEntries);
        assertEquals(Path.of("C:\\Users\\dev\\.m2\\repository\\org\\junit\\platform\\junit-platform-launcher\\1.10.2\\junit-platform-launcher-1.10.2.jar"),
                located, "exact filename boundary must avoid matching my-junit-platform-launcher");

        String resolved = JUnitForkExecutor.resolveArgLineToken(
                "-javaagent:${org.mockito:mockito-core:jar}", winEntries);
        assertEquals("-javaagent:C:\\Users\\dev\\.m2\\repository\\org\\mockito\\mockito-core\\5.11.0\\mockito-core-5.11.0.jar",
                resolved);
    }

    /** Plan 2601 G4c: --fail-fast stops dispatching remaining classes after first failure and reports partial=true. */
    @Test
    void failFastStopsAfterFirstFailureAndReportsUnrunClasses(@TempDir Path repo) {
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 1, 10, 20_000L);
        JUnitForkExecutor.ForkResult res = pool.run(
                List.of(FailFastBoom.class.getName(), PassA.class.getName(), PassB.class.getName()), true);
        assertEquals(1, res.exitCode(), "fail-fast with a failure must exit 1: " + res.summary());
        assertEquals(Boolean.TRUE, res.summary().get("partial"), "stopped early must set partial=true");
        assertEquals(Boolean.TRUE, res.summary().get("failFast"), "stopped early must set failFast=true");
        @SuppressWarnings("unchecked")
        List<String> unrun = (List<String>) res.summary().get("unrunClasses");
        assertTrue(unrun != null && !unrun.isEmpty(),
                "remaining classes must be reported in unrunClasses: " + res.summary());
    }
}
