package io.nop.ib.cli;

import io.nop.ib.compile.MavenFallback;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonOut;
import io.nop.ib.junit.JUnitForkExecutor;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Maven / Surefire fallback bridge extracted from {@link TestCommand} (DF-10 / AR-04).
 * Owns batched widening delegation, per-module Maven delegation, surefire-shaped
 * fallback, and batch result merging with unified exit-code mapping.
 */
final class SurefireBridge {

    private SurefireBridge() {
    }

    static int exitCodeFromMaven(int mavenCode) {
        if (mavenCode == MavenFallback.EXIT_LOCK_TIMEOUT)
            return Commands.EXIT_LOCK_TIMEOUT;
        return mavenCode == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
    }

    /**
     * True when the module's {@code src/test/java} contains at least one
     * {@code .java} file (any depth). Used by the fake-green guard in
     * {@link #runMavenModuleTest}: a module with test sources must produce a
     * surefire summary, otherwise the delegation result is not trustworthy.
     */
    static boolean moduleHasTestSources(Path repoRoot, IbModule module) {
        if (module == null || module.getBasedir() == null)
            return false;
        Path dir = repoRoot.resolve(module.getBasedir()).resolve("src/test/java");
        if (!Files.isDirectory(dir))
            return false;
        try (var walk = Files.walk(dir)) {
            return walk.anyMatch(p -> p.getFileName() != null
                    && p.getFileName().toString().endsWith(".java"));
        } catch (IOException e) {
            // Unreadable test tree: be conservative and treat as "has sources"
            // so the caller fails loudly rather than silently green.
            return true;
        }
    }

    static JUnitForkExecutor.ForkResult mergeBatches(List<JUnitForkExecutor.ForkResult> batches) {
        int tests = 0, failures = 0, skipped = 0;
        List<Map<String, String>> failed = new ArrayList<>();
        List<String> batchWarnings = new ArrayList<>();
        int exit = 0;
        for (JUnitForkExecutor.ForkResult r : batches) {
            batchWarnings.addAll(r.warnings());
            Map<String, Object> s = r.summary();
            tests += numOf(s.get("tests"));
            failures += numOf(s.get("failures"));
            skipped += numOf(s.get("skipped"));
            if (s.get("failed") instanceof Iterable<?> iter) {
                for (Object o : iter) {
                    if (o instanceof Map<?, ?> m) {
                        Map<String, String> d = new LinkedHashMap<>();
                        d.put("class", String.valueOf(m.get("class")));
                        d.put("method", String.valueOf(m.get("method")));
                        d.put("type", String.valueOf(m.get("type")));
                        d.put("message", String.valueOf(m.get("message")));
                        failed.add(d);
                    }
                }
            }
            if (r.exitCode() != 0 && exit == 0)
                exit = r.exitCode();
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.put("tests", tests);
        merged.put("failures", failures);
        merged.put("skipped", skipped);
        merged.put("failed", failed);
        return new JUnitForkExecutor.ForkResult(exit, merged, batchWarnings);
    }

    static boolean batchCoversCompileModules(IbModel model, PlanResult plan, Set<String> widened) {
        if (model == null)
            return false;
        Set<String> covered = new HashSet<>(widened);
        ArrayDeque<String> queue = new ArrayDeque<>(widened);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            IbModule module = model.module(id);
            if (module == null)
                continue;
            for (IbModule.DepEdge dep : module.getDependencies()) {
                String depArtifact = artifactOfGa(dep.getGa());
                if (depArtifact != null && covered.add(depArtifact))
                    queue.add(depArtifact);
            }
        }
        for (String required : plan.getCompileModules()) {
            if (!covered.contains(required))
                return false;
        }
        return true;
    }

    static String artifactOfGa(String ga) {
        if (ga == null)
            return null;
        int colon = ga.indexOf(':');
        return colon >= 0 ? ga.substring(colon + 1) : ga;
    }

    static void fillPreBatched(IbEngine engine, IbModel model, List<String> candidateModules,
                               Map<String, TestCommand.TestRun> preBatched, boolean json,
                               PrintWriter out, RunLog log) {
        if (candidateModules == null || candidateModules.isEmpty())
            return;
        List<String> widenedSelectors = new ArrayList<>();
        for (String moduleId : candidateModules) {
            IbModule module = model.module(moduleId);
            if (module == null || "true".equals(module.getSurefireSkipTests()))
                continue;
            if (module.getTestSourceDir() == null
                    || !Files.isDirectory(engine.getRepoRoot().resolve(module.getTestSourceDir())))
                continue;
            Path testProducts = module.getTestOutputDir() != null
                    ? engine.getRepoRoot().resolve(module.getTestOutputDir()) : null;
            if (testProducts == null || !Files.isDirectory(testProducts))
                widenedSelectors.add(":" + moduleId);
        }
        if (widenedSelectors.size() <= 1)
            return;
        MavenFallback batchFallback = new MavenFallback(engine.getRepoRoot(),
                io.nop.ib.runtime.IbTimeouts.mavenBatchTimeout());
        io.nop.ib.util.BoundedTailBuffer bmout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
        io.nop.ib.util.BoundedTailBuffer bmerr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
        int bcode = batchFallback.delegate("-pl " + String.join(",", widenedSelectors)
                + " -am test -q -T 1C", bmout, bmerr);
        int bExit = exitCodeFromMaven(bcode);
        String bmoutStr = bmout.toString();
        String bmerrStr = bmerr.toString().trim();
        for (String moduleId : candidateModules) {
            if (!widenedSelectors.contains(":" + moduleId))
                continue;
            TestCommand.TestRun run = new TestCommand.TestRun(moduleId, null);
            run.kind = "maven-batched";
            run.exitCode = bExit;
            run.output = bmoutStr;
            if (!bmerrStr.isEmpty())
                run.warnings.add("maven delegation stderr: " + bmerrStr);
            int[] reported = SurefireReportParser.surefireReportsSummary(model, List.of(moduleId));
            if (reported != null)
                run.summary.add(reported);
            if (bcode != 0)
                run.warnings.add("batch-wide failure (exit " + bExit
                        + "): the failing module may be an upstream dependency of this one");
            preBatched.put(moduleId, run);
        }
        String line = json ? JsonOut.write(Map.of("batchedFallback", Map.of(
                "modules", widenedSelectors.size(), "exit", bExit)))
                : "[nop-ib] batched maven fallback for " + widenedSelectors.size()
                        + " widened modules, exit=" + bExit;
        out.println(line);
        log.line(line);
    }

    static TestCommand.TestRun runMavenModuleTest(IbEngine engine, IbModule module, boolean json,
                                                  PrintWriter out, PrintWriter err) {
        TestCommand.TestRun run = new TestCommand.TestRun(module.getArtifactId(), null);
        run.kind = "maven-module";
        MavenFallback fallback = new MavenFallback(engine.getRepoRoot(), Duration.ofMinutes(30));
        io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
        io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
        int code = fallback.delegate("-pl :" + module.getArtifactId() + " -am test -q", mout, merr);
        String moutStr = mout.toString();
        String merrStr = merr.toString().trim();
        if (!merrStr.isEmpty())
            run.warnings.add("maven delegation stderr: " + merrStr);
        run.output = moutStr;
        run.exitCode = exitCodeFromMaven(code);
        run.summary = SurefireReportParser.extractSummaries(moutStr);
        if (run.summary.isEmpty() && code == 0) {
            int[] reported = SurefireReportParser.surefireReportsSummary(
                    engine.model(), List.of(module.getArtifactId()), err);
            if (reported != null) {
                run.summary.add(reported);
            } else if (moduleHasTestSources(engine.getRepoRoot(), module)) {
                // Fake-green guard (2026-12-05): the module HAS test sources but
                // neither the Maven output nor target/surefire-reports yielded a
                // summary. This used to only add a warning while still reporting
                // exit 0 / "run=0 failed=0" -- indistinguishable from a genuine
                // all-green run, so a quiet or broken delegation passed as green
                // (observed: rpg-engine with 1018 tests reported run=0 after the
                // .nop-ib model went stale). With test sources present an
                // unreadable summary is a hard failure, never a silent zero.
                run.exitCode = Commands.EXIT_FAILED;
                run.warnings.add("maven delegation succeeded but produced no surefire summary "
                        + "while test sources exist; test counts unknown -> treated as failure"
                        + " (zero fake green)");
            } else {
                run.warnings.add("maven delegation produced no surefire summary "
                        + "(module has no test sources); test counts unknown, not a green zero");
            }
        }
        if (!json && !moutStr.isEmpty())
            err.println(moutStr);
        return run;
    }

    static TestCommand.TestRun runSurefire(IbEngine engine, IbModule module, List<String> testClasses,
                                           boolean json, PrintWriter out, PrintWriter err) {
        TestCommand.TestRun run = new TestCommand.TestRun(module.getArtifactId(), testClasses);
        Path includesFile = null;
        if (testClasses != null && !testClasses.isEmpty()) {
            String joined = String.join(",", testClasses);
            if (joined.length() > 3500) {
                try {
                    includesFile = Files.createTempFile("nop-ib-surefire-includes-", ".txt");
                    StringBuilder sb = new StringBuilder();
                    for (String cls : testClasses)
                        sb.append(cls.replace('.', '/')).append(".java\n");
                    Files.writeString(includesFile, sb.toString(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    includesFile = null;
                }
            }
        }
        io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024); // IB-FIX-8: bounded, not an unbounded StringBuilder
        try {
            String args = SurefireReportParser.surefireFallbackArgs(module, testClasses, includesFile);
            MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
            io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024); // IB-FIX-8: bounded
            int code = fallback.delegate(args, mout, merr);
            if (merr.toString().length() > 0) // IB-FIX-8: BoundedTailBuffer
                run.warnings.add("maven delegation stderr: " + merr.toString().trim());
            run.output = mout.toString();
            run.exitCode = exitCodeFromMaven(code);
        } finally {
            if (includesFile != null) {
                try {
                    Files.deleteIfExists(includesFile);
                } catch (IOException ignored) {
                    // best-effort temp cleanup
                }
            }
        }
        run.summary = SurefireReportParser.extractSummaries(mout.toString());
        if (!json && !mout.toString().isEmpty()) // IB-FIX-8: BoundedTailBuffer
            err.println(mout);
        return run;
    }

    private static int numOf(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }
}
