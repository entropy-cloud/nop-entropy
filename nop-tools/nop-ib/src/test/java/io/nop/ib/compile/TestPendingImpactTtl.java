package io.nop.ib.compile;

import io.nop.ib.index.UnitIndexer;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IB-FIX-10 (2026-12-06) pins: a prior crashed run left
 * {@code pending-compile-impact.json} behind; the file was only cleared on
 * success, so one poisoned run forced conservative full-rebuild propagation on
 * every successor — and a propagation failure re-answered "Maven -am changed
 * upstream ABI during propagation; the previously computed impact closure is
 * no longer trustworthy" with no escape. Now every entry carries a
 * {@code writtenAt} timestamp; entries older than
 * {@code nop.ib.pendingImpactTtlMillis} (default 24h) are DISCARDED — the next
 * build recomputes impact from actual changes (no pending-recovery
 * conservatism) instead of inheriting a day-old intent. The write itself is
 * atomic (AtomicFiles temp+rename), so a crash cannot leave a half-trusted
 * file in the first place.
 */
class TestPendingImpactTtl {

    private static IbModel model(Path repo) {
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setVersion("1");
        module.setPackaging("jar");
        module.setBasedir("module");
        module.setSourceDir("module/src/main/java");
        module.setOutputDir("module/target/classes");
        module.setExternalArtifacts(List.of());
        IbModel m = new IbModel();
        m.setRepoRoot(repo.toString());
        m.setLocalRepo(repo.resolve("local-repo").toString());
        m.addModule(module);
        return m;
    }

    /** fixture: compiled Source (value=1) on disk, source edited to value=2, pending marker written. */
    private record Fixture(Path repo, Path source, Path classes, Path pending) {}

    private static Fixture fixture(@TempDir Path repo, long writtenAt) throws Exception {
        Path moduleDir = repo.resolve("module");
        Path source = moduleDir.resolve("src/main/java/example/Source.java");
        Path classes = moduleDir.resolve("target/classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source, "package example; public class Source { public static int value() { return 1; } }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString()));
        IbModel model = model(repo);
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(new UnitIndexer().scan("module", List.of(classes), moduleDir));
        Path pending = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.createDirectories(pending.getParent());
        Files.writeString(pending, "{\"formatVersion\":\"1\",\"writtenAt\":" + writtenAt
                + ",\"modules\":[\"module\"]}");
        Files.writeString(source, "package example; public class Source { public static int value() { return 2; } }");
        return new Fixture(repo, source, classes, pending);
    }

    private static PlanResult planFor() {
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("module"));
        plan.getCompileFiles().put("module", List.of("module/src/main/java/example/Source.java"));
        return plan;
    }

    @Test
    void stalePendingImpactIsDiscardedAndRecomputeIsClean(@TempDir Path repo) throws Exception {
        // 25h old — beyond the default 24h TTL (IB-FIX-10: discard, don't propagate)
        Fixture fx = fixture(repo, System.currentTimeMillis() - 25L * 60 * 60 * 1000);
        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(
                model(fx.repo()), new UnitIndexStore(fx.repo())).compile(planFor());
        assertTrue(outcome.isSuccess(), () -> String.valueOf(fx.pending()));
        assertFalse(Files.exists(fx.pending()),
                "stale pending marker must be discarded (deleted), not propagated");
        assertTrue(outcome.getConservativeReasons().isEmpty(),
                "stale recovery seeds must NOT force conservative propagation: "
                        + outcome.getConservativeReasons());
        try (URLClassLoader loader = new URLClassLoader(
                new java.net.URL[]{fx.classes().toUri().toURL()}, null)) {
            assertEquals(2, loader.loadClass("example.Source").getMethod("value").invoke(null),
                    "the changed source must still be recomputed cleanly");
        }
    }

    @Test
    void freshPendingImpactIsHonoredAsRecovery(@TempDir Path repo) throws Exception {
        // written right now — inside the TTL: recovery intent is still trusted
        Fixture fx = fixture(repo, System.currentTimeMillis());
        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(
                model(fx.repo()), new UnitIndexStore(fx.repo())).compile(planFor());
        assertTrue(outcome.isSuccess());
        assertTrue(!outcome.getConservativeReasons().isEmpty(),
                "fresh recovery seeds must keep the conservative propagation flag");
        assertFalse(Files.exists(fx.pending()),
                "a successful recovery clears the marker");
    }

    @Test
    void pendingFileWithoutTimestampIsLegacyHonored(@TempDir Path repo) throws Exception {
        // pre-TTL format (no writtenAt): age is unknowable, so the entry stays
        // honored (backward compat with existing pins) — it is cleared on the
        // next success, and `model index`/`clean` are explicit resets.
        Fixture fx = fixture(repo, 0L);
        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(
                model(fx.repo()), new UnitIndexStore(fx.repo())).compile(planFor());
        assertTrue(outcome.isSuccess());
        assertFalse(Files.exists(fx.pending()),
                "a successful recovery clears even the legacy marker");
        assertTrue(!outcome.getConservativeReasons().isEmpty(),
                "legacy (untimestamped) seeds stay honored as recovery intent");
    }

    @Test
    void ttlPropertyOverrideShrinksTheStalenessWindow(@TempDir Path repo) throws Exception {
        String prev = System.getProperty("nop.ib.pendingImpactTtlMillis");
        System.setProperty("nop.ib.pendingImpactTtlMillis", "60000");
        try {
            // 2 minutes old — fresh under the 24h default, stale under a 60s TTL
            Fixture fx = fixture(repo, System.currentTimeMillis() - 120_000L);
            IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(
                    model(fx.repo()), new UnitIndexStore(fx.repo())).compile(planFor());
            assertTrue(outcome.isSuccess());
            assertFalse(Files.exists(fx.pending()), "expired marker must be discarded");
            assertTrue(outcome.getConservativeReasons().isEmpty(),
                    "expired seeds must not force conservative propagation");
        } finally {
            if (prev == null)
                System.clearProperty("nop.ib.pendingImpactTtlMillis");
            else
                System.setProperty("nop.ib.pendingImpactTtlMillis", prev);
        }
    }
}
