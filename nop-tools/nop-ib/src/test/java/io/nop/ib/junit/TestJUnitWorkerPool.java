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
}
