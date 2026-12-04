package io.nop.ib.junit;

import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit IB-A-001 pin (plan 2602 Phase 1): a FAILED container ({@code @BeforeAll}
 * throwing) must surface as the class's failure with a non-zero exit — never as
 * tests=0/failures=0/exit 0 (the fake-green shape this audit closed).
 */
@Timeout(value = 40, unit = TimeUnit.SECONDS)
class TestContainerFailureReporting {

    public static class BrokenSetupProbe {
        @org.junit.jupiter.api.BeforeAll
        static void beforeAll() {
            throw new IllegalStateException("container setup must fail the class");
        }

        @Test
        void neverRuns() {
        }
    }

    public static class HealthyProbe {
        @Test
        void ok() {
        }
    }

    @Test
    void failingBeforeAllReportsFailureAndNonZeroExit(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("probe");
        mod.setBasedir("");
        model.addModule(mod);

        List<String> cpEntries = List.of(System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator)));
        ClasspathMaterializer.Materialized cp = new ClasspathMaterializer.Materialized(cpEntries, List.of());

        JUnitForkExecutor.ForkResult res = new JUnitForkExecutor(model)
                .execute(mod, cp, List.of(BrokenSetupProbe.class.getName()), Duration.ofSeconds(30));
        assertEquals(1, res.exitCode(), "failing @BeforeAll must fail the class: " + res.summary());
        assertEquals(0, ((Number) res.summary().get("tests")).intValue(),
                "leaves were skipped, not executed: " + res.summary());
        assertEquals(1, ((Number) res.summary().get("failures")).intValue(),
                "container failure must be counted as the class's failure: " + res.summary());
    }

    @Test
    void workerPathAlsoCountsContainerFailure(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("probe");
        mod.setBasedir("");
        model.addModule(mod);

        List<String> cpEntries = List.of(System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator)));
        ClasspathMaterializer.Materialized cp = new ClasspathMaterializer.Materialized(cpEntries, List.of());

        JUnitForkExecutor.ForkResult res = new JUnitWorkerPool(model, mod, cp,
                List.of(), 1, 4, 30_000)
                .run(List.of(BrokenSetupProbe.class.getName()));
        assertTrue(((Number) res.summary().get("failures")).intValue() >= 1,
                "worker path must also count the container failure: " + res.summary());
        assertEquals(1, res.exitCode(), "worker path must not report a fake green: " + res.summary());
    }

    @Test
    void healthyClassStillPasses(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("probe");
        mod.setBasedir("");
        model.addModule(mod);

        List<String> cpEntries = List.of(System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator)));
        ClasspathMaterializer.Materialized cp = new ClasspathMaterializer.Materialized(cpEntries, List.of());

        JUnitForkExecutor.ForkResult res = new JUnitForkExecutor(model)
                .execute(mod, cp, List.of(HealthyProbe.class.getName()), Duration.ofSeconds(30));
        assertEquals(0, res.exitCode(), "healthy class must stay green: " + res.summary());
        assertEquals(1, ((Number) res.summary().get("tests")).intValue(), res.summary().toString());
    }

}
