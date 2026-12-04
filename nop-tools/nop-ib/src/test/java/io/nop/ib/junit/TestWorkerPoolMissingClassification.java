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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit IB-A-002/IB-A-003 pins (plan 2602 Phase 1): the worker pool path must
 * distinguish genuinely-missing classes (exit 2 → caller's Maven test-compile
 * retry fires) from tag-excluded classes (exit 0, listed as excludedClasses) —
 * the old tests==0 proxy conflated both and silently reported green.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class TestWorkerPoolMissingClassification {

    private static ClasspathMaterializer.Materialized cp() {
        List<String> cpEntries = List.of(System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator)));
        return new ClasspathMaterializer.Materialized(cpEntries, List.of());
    }

    private static IbModel model(Path repo, String excludedGroups) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setArtifactId("probe");
        mod.setBasedir("");
        if (excludedGroups != null)
            mod.setSurefireExcludedGroups(excludedGroups);
        model.addModule(mod);
        return model;
    }

    @Test
    void genuinelyMissingClassExits2WithMissingList(@TempDir Path repo) {
        IbModel model = model(repo, null);
        JUnitForkExecutor.ForkResult res = new JUnitWorkerPool(
                model, model.module("probe"), cp(),
                List.of(), 1, 4, 30_000)
                .run(List.of("io.nop.ib.junit.DefinitelyNotPresent$Probe"));
        assertEquals(2, res.exitCode(),
                "missing class must yield exit 2 so the Maven retry fires: " + res.summary());
        assertTrue(((List<?>) res.summary().get("missingClasses"))
                .contains("io.nop.ib.junit.DefinitelyNotPresent$Probe"), res.summary().toString());
    }

    @Test
    void tagExcludedClassIsExcludedNotMissing(@TempDir Path repo) {
        IbModel model = model(repo, "slow");
        JUnitForkExecutor.ForkResult res = new JUnitWorkerPool(
                model, model.module("probe"), cp(),
                List.of(), 1, 4, 30_000)
                .run(List.of(TestExcludedTagFilter.Probe.class.getName()));
        assertEquals(0, res.exitCode(),
                "tag-excluded class must not fail the module: " + res.summary());
        // Probe still has one untagged test → the class IS discovered and runs;
        // the exclusion contract is "not missing, module green"
        assertNull(missingOrEmpty(res.summary().get("missingClasses")),
                "partially-discovered class must not be reported as missing: " + res.summary());
        assertEquals(1, ((Number) res.summary().get("tests")).intValue(),
                "the untagged test runs: " + res.summary());
    }

    private static List<?> missingOrEmpty(Object v) {
        if (!(v instanceof List<?> l) || l.isEmpty())
            return null;
        return l;
    }
}
