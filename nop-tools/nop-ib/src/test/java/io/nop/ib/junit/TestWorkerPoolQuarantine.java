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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2698 (WI-IB1) wiring pins: a watchdog kill increments the quarantine
 * counter in {@code .nop-ib/test-quarantine.json} with evidence; a class that
 * is already quarantined is SKIPPED (not failed) with a visible WARN line in
 * every run output and {@code quarantined}/{@code quarantinedCount} in the
 * result summary; the whole run stays green (skip-not-fail, correction C-6).
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
class TestWorkerPoolQuarantine {

    public static class PassA {
        @Test
        void a1() {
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
    void watchdogKillIsCountedIntoQuarantineStoreWithEvidence(@TempDir Path repo) {
        IbModel m = model(repo);
        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 2, 10, 4_000L);
        JUnitForkExecutor.ForkResult res =
                pool.run(List.of(HungProbe.class.getName(), PassA.class.getName()));
        assertEquals(Boolean.TRUE, res.summary().get("timedOut"));
        QuarantineStore store = QuarantineStore.load(repo);
        Map<String, Object> snap = store.snapshot(List.of(HungProbe.class.getName()));
        assertEquals(1, ((Number) ((Map<?, ?>) snap.get(HungProbe.class.getName()))
                .get("kills")).intValue(),
                "one hard watchdog kill must be counted in test-quarantine.json");
        assertTrue(store.snapshot(List.of(PassA.class.getName())).isEmpty(),
                "a green class must never enter the quarantine state file");
        assertTrue(String.valueOf(snap).contains("elapsedMs"),
                "kill evidence (elapsed wall time) must be recorded: " + snap);
    }

    @Test
    void quarantinedClassIsSkippedNotFailedWithVisibleWarn(@TempDir Path repo) {
        IbModel m = model(repo);
        // pre-seed: this class already tripped the quarantine (3 prior kills)
        QuarantineStore store = QuarantineStore.load(repo);
        store.recordKill(HungProbe.class.getName(), 300_000L, "dump-1");
        store.recordKill(HungProbe.class.getName(), 300_000L, "dump-2");
        store.recordKill(HungProbe.class.getName(), 300_000L, "dump-3");

        JUnitWorkerPool pool = new JUnitWorkerPool(m, m.module("worker-probe"),
                currentClasspath(), List.of(), 2, 10, 4_000L);
        JUnitForkExecutor.ForkResult res =
                pool.run(List.of(HungProbe.class.getName(), PassA.class.getName()));
        assertEquals(0, res.exitCode(),
                "quarantine is skip-not-fail: the run verdict stays green: "
                        + res.summary() + " " + res.warnings());
        assertEquals(0, ((Number) res.summary().get("failures")).intValue());
        assertEquals(1, ((Number) res.summary().get("skipped")).intValue(),
                "the quarantined class must count as skipped: " + res.summary());
        assertEquals(1, ((Number) res.summary().get("quarantinedCount")).intValue(),
                "quarantinedCount must surface in the result summary: " + res.summary());
        @SuppressWarnings("unchecked")
        Map<String, Object> quarantined =
                (Map<String, Object>) res.summary().get("quarantined");
        assertTrue(quarantined != null && quarantined.containsKey(HungProbe.class.getName()),
                "quarantined map must name the skipped class: " + res.summary());
        assertTrue(res.warnings().stream().anyMatch(w ->
                        w.contains("WARN") && w.contains("quarantined")
                                && w.contains(HungProbe.class.getName())),
                "one visible WARN line per skipped quarantined class in every run "
                        + "output (correction C-6): " + res.warnings());
        assertEquals(1, ((Number) res.summary().get("tests")).intValue(),
                "the sibling class must still execute");
    }
}
