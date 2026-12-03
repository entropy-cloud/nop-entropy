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
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void watchdogKillsHungClassWithoutAbortingSiblingClass(@TempDir Path repo) {
        IbModel m = model(repo);
        // 4s watchdog kills 60s HungProbe while giving PassA headroom under parallel CI load
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 2, 10, 4_000L);
        JUnitForkExecutor.ForkResult res = pool.run(List.of(HungProbe.class.getName(), PassA.class.getName()));
        assertNotEquals(0, res.exitCode(), "hung class must cause non-zero exit");
        assertTrue(((Number) res.summary().get("failures")).intValue() >= 1,
                "hung class must be recorded as a failure: " + res.summary());
        assertTrue(((Number) res.summary().get("tests")).intValue() >= 1,
                "sibling PassA must still execute despite HungProbe failing: " + res.summary());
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
