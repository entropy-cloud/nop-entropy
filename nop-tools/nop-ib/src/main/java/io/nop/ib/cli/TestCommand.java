package io.nop.ib.cli;

import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.compile.MavenFallback;
import io.nop.ib.NopIbException;
import io.nop.ib.junit.JUnitForkExecutor;
import io.nop.ib.junit.SurefireClassFilter;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code nop-ib test} / {@code nop-ib check}: test selection + Surefire delegation
 * (design 05 §7.2 phase 1 / IB-D8). The Maven fallback delegates to the {@code test}
 * lifecycle phase (defect 20) so phase bindings and the default-test execution's
 * configuration stay faithful; the selection set is nop-ib's.
 *
 * <p>Lock protocol (wave6 6A-5 audit B-1 adjudication): the junit-fork path
 * TAKES NO BUILD LOCK — it only reads target/classes and writes per-process
 * temp result files (verified non-overlapping), so it is not a shared-resource
 * writer; acquiring the exclusive lock here would serialize the parallel module
 * sweep (-pl a,b, design 06 WR-D6) against itself. All WRITE paths  * wave 11: no file lock — concurrency is controlled in-process (service lane /
 * CLI single invocation). Maven fallback runs plain mvnw/mvn without mvnq.
re-runs after a Maven fallback compile (design 01 §13.3: a fallback
 * compile invalidates the pre-fallback selection).
 *
 * <p>Wave 11 (owner directive 2026-11-18): {@code nop-ib test} defaults to a
 * pre-compile through {@link CompileCommand#runCompile} (the exact check
 * channel) over a scope mirroring the test scope, before ANY dispatch branch
 * (--rerun-failed, -pl, --class, plan scope) and before any --cache fingerprint
 * is computed; {@code --no-compile} is the explicit opt-out (JSON
 * {@code compiled:false}, never silent). JSON contract: {@code compiled} is
 * {@code true} (ran), {@code false} (--no-compile), or {@code "skipped"}
 * (nothing changed in scope).
 */
public final class TestCommand {
    /**
     * Total worker budget across concurrently running modules. The reference
     * baseline is {@code mvn test -T 1C} with surefire {@code forkCount=4}:
     * ~cores concurrent modules x 4 forks each — module-serial 1-worker sweeps
     * (the old cores-1 total) left ~4x parallelism on the table and lost the
     * full-repo wall clock. Tests are far from pure-CPU (H2 init, resource
     * loading, parser warmup), so matching mvn's oversubscription profile is
     * the empirically safe setting; override with nop.ib.workerBudget.
     */
    static final int WORKER_BUDGET = Math.max(4, Integer.getInteger("nop.ib.workerBudget",
            4 * Runtime.getRuntime().availableProcessors()));

    /**
     * Wave 10 service seam (design 07 §2.3): the service layer compresses the
     * effective per-job worker budget to {@code max(2, permits / activeJobs)}
     * while other projects are running. plan 2583: the override travels as a
     * per-job PARAMETER (NopIbMain.run overload → TestCommand.test → runTest) —
     * the old global static field was overwritten/cleared by concurrent service
     * jobs sharing the moduleTestPool threads. CLI runs pass 0, so their
     * behavior is byte-for-byte unchanged.
     */
    static int workerBudget(int budgetOverride) {
        return budgetOverride > 0 ? Math.max(2, budgetOverride) : WORKER_BUDGET;
    }

    /**
     * plan 2588 progress: publish modulesDone/modulesTotal for the repo root so
     * a long-polling client sees the sweep advance. Called from both main
     * dispatch paths (plan scope and the parallel -pl sweep).
     */
    private static void reportProgress(IbEngine engine, int total,
                                       java.util.concurrent.atomic.AtomicInteger done) {
        io.nop.ib.service.ProgressRegistry.update(engine.getRepoRoot(), Map.of(
                "stage", "test",
                "modulesTotal", total,
                "modulesDone", done.incrementAndGet()));
    }

    /** plan 2583: production debug chatter is opt-in (nop.ib.debug=true). */
    private static void debug(String message) {
        if (Boolean.getBoolean("nop.ib.debug"))
            System.err.println("nop-ib debug: " + message);
    }

    /**
     * Module slots mirror mvn -T 1C: ~cores modules under test at once. Worker
     * permits are divided into fair shares: each module takes
     * min(classCount, budget / slots) workers, so a full sweep gives every
     * module ~4 (surefire forkCount parity — a slow small module running 4.5s
     * tests on a single worker used to own the tail), and a small -pl slice
     * gives each module budget/slots (the G-B behavior that beat mvn 9.6s vs
     * 11.9s). Greedy grab-everything starved sibling modules (22s slice).
     */
    static final int MODULE_SLOTS = moduleSlots();

    /** wave7 E4 experiment knob: independent module-slot override (serial = 1). */
    static int moduleSlots() {
        return Math.max(1, Integer.getInteger("nop.ib.moduleSlots",
                Math.max(4, WORKER_BUDGET / 4)));
    }

    private static final java.util.concurrent.ExecutorService moduleTestPool =
            java.util.concurrent.Executors.newFixedThreadPool(
                    MODULE_SLOTS,
                    r -> {
                        Thread t = new Thread(r, "nop-ib-module-test");
                        t.setDaemon(true);
                        return t;
                    });

    private static final Pattern SUREFIRE_SUMMARY =
            Pattern.compile("Tests run: (\\d+), Failures: (\\d+), Errors: (\\d+), Skipped: (\\d+)");

    /** junit-fork failure detail line: {class=..., method=..., type=..., ...} */
    private static final Pattern FAILED_CLASS_LINE =
            Pattern.compile("\\{class=([^,}]+),");

    /**
     * Test seam for the wave 11 pre-compile: production points at
     * {@link CompileCommand#runCompile} (the exact check channel); tests swap in a
     * counting/stubbed delegate to pin compile-before-dispatch semantics.
     */
    interface CompileFn {
        int run(IbEngine engine, List<String> paths, String plModules, String onFallback,
                boolean allowPartial, boolean json, PrintWriter out, PrintWriter err, RunLog log);
    }

    static CompileFn compileFn = CompileCommand::runCompile;

    /** repo-root nop-ib.config.json -> test.resetters (reflection-contract class names). */
    static List<String> configuredResetters(IbEngine engine) {
        Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
        if (!Files.isRegularFile(cfg))
            return List.of();
        try {
            Map<String, Object> root = JsonIn.asMapOrEmpty(
                    JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
            Object test = root.get("test");
            if (test instanceof Map<?, ?> tm) {
                Object rs = tm.get("resetters");
                if (rs instanceof Iterable<?> iter) {
                    List<String> out = new ArrayList<>();
                    for (Object o : iter)
                        out.add(String.valueOf(o));
                    return out;
                }
            }
            return List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    public static int test(IbEngine engine, List<String> paths, String plModules,
                           List<String> explicitClasses, boolean allowPartial, boolean json,
                           boolean includeCompile, String onFallback, boolean rerunFailed,
                           String runner, boolean useCache, boolean forceRun, boolean noCompile,
                           PrintWriter out, PrintWriter err) {
        return test(engine, paths, plModules, explicitClasses, allowPartial, json,
                includeCompile, onFallback, rerunFailed, runner, useCache, forceRun, noCompile,
                0, out, err);
    }

    /**
     * plan 2583: service entry with the per-job worker budget override passed
     * explicitly (no shared static). CLI callers use the overload above with 0.
     */
    public static int test(IbEngine engine, List<String> paths, String plModules,
                           List<String> explicitClasses, boolean allowPartial, boolean json,
                           boolean includeCompile, String onFallback, boolean rerunFailed,
                           String runner, boolean useCache, boolean forceRun, boolean noCompile,
                           int budgetOverride, PrintWriter out, PrintWriter err) {
        RunLog log = RunLog.start(engine.getRepoRoot(), includeCompile ? "check" : "test");
        TestCacheStore cache = useCache ? new TestCacheStore(engine) : null;
        try {
            int code = runTest(engine, paths, plModules, explicitClasses, allowPartial, json,
                    includeCompile, onFallback, rerunFailed, runner, cache, forceRun, noCompile,
                    budgetOverride, out, err, log);
            if (cache != null)
                cache.save();
            log.exitCode(code);
            return code;
        } finally {
            log.close();
            RunLog.announce(out, log);
        }
    }

    static int runTest(IbEngine engine, List<String> paths, String plModules,
                       List<String> explicitClasses, boolean allowPartial, boolean json,
                       boolean includeCompile, String onFallback, boolean rerunFailed,
                       String runner, TestCacheStore cache, boolean forceRun, boolean noCompile,
                       int budgetOverride, PrintWriter out, PrintWriter err, RunLog log) {
        IbModel model = engine.model();
        // design 12 §2.2: dispatch selection stays the caller's paths; the default
        // (bare) change set is ib's own snapshot dirty set — no git dependency.
        // Deleted paths are included so the compile pass performs the I4 sweep.
        List<String> changed;
        if (paths != null && !paths.isEmpty()) {
            changed = paths;
        } else if (plModules != null) {
            changed = List.of();
        } else {
            io.nop.ib.engine.SourceSnapshot snapshot = new io.nop.ib.engine.SourceSnapshot(engine);
            List<String> moduleIds = new ArrayList<>();
            for (IbModule m : model.getModules())
                moduleIds.add(m.getArtifactId());
            io.nop.ib.engine.SourceSnapshot.Result scan = snapshot.scan(model, moduleIds);
            changed = new ArrayList<>();
            changed.addAll(scan.dirtyFiles());
            changed.addAll(scan.deletedFiles());
            // review m8 (adjudicated accepted cost): runCompile rescans this scope,
            // but the second pass is stat-prefilter-only (zero content IO) — the
            // scan results cannot be handed over without widening runCompile's API;
            // revisit only if a profile shows the walk itself matters
            // review m9 + review-round Blocker: persist ONLY pure stat refreshes
            // (no content-dirty, no deletions) — persisting dirty entries before
            // the pre-compile would break the success-path survival contract
            // (design 12 §2.4): a failed compile would leave the snapshot claiming
            // clean files and the next bare run would skip compile on stale
            // bytecode. Dirty/deletion convergence stays owned by runCompile.
            if (scan.dirtyFiles().isEmpty() && scan.deletedFiles().isEmpty())
                snapshot.save();
        }

        // model-staleness gate for ALL dispatch branches (wave6 audit F3): the
        // plan-scope branch applied it via engine.stalenessReason(); the -pl and
        // --rerun-failed branches consumed model facts (fork classpath, index
        // dispatch) without checking — stale poms must never sharpen a fast-path
        // conclusion (hard constraint 2: model expired = full fallback)
        String staleReason = engine.stalenessReason();
        if (staleReason != null) {
            String notice = "model stale (" + staleReason + "): fast-path dispatch disabled, "
                    + "delegating to Maven (authoritative)";
            out.println(json ? JsonOut.write(Map.of("plan", Map.of("stale", staleReason)))
                    : "[nop-ib] " + notice);
            log.line(notice);
        }

        // wave 11 (owner directive 2026-11-18, daily log 2026-11-17 defect): a bare
        // `test` used to dispatch on possibly stale target/classes (fake green: 114
        // old-bytecode tests vs the real 118). test now runs the SAME incremental
        // compile as check (CompileCommand.runCompile — codegen task hooks + Maven
        // fallback semantics) BEFORE any dispatch, over a scope mirroring the test
        // scope (-pl modules / affected changed set / --class owning modules). A red
        // compile ends the run with the compile exit code — no test dispatch (zero
        // fake green). `--no-compile` restores the v1 behavior explicitly
        // (compiled=false, never silent). Ordering vs wave 9: the compile happens
        // BEFORE any --cache fingerprint is computed, so fingerprints see the fresh
        // compile-product hashes.
        boolean preCompile = includeCompile || !noCompile; // check always compiles
        if (preCompile) {
            String compilePl = plModules;
            if (compilePl == null && !explicitClasses.isEmpty()) {
                // --class scope: compile the owning modules of the requested classes
                java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
                for (String spec : explicitClasses) {
                    int colon = spec.indexOf(':');
                    if (colon > 0) {
                        ids.add(spec.substring(0, colon));
                    } else {
                        IbModule owner = findModuleForClass(engine, spec);
                        if (owner != null)
                            ids.add(owner.getArtifactId());
                    }
                }
                if (!ids.isEmpty())
                    compilePl = String.join(",", ids);
            }
            if (compilePl == null && changed.isEmpty() && explicitClasses.isEmpty()) {
                String line = json ? JsonOut.write(Map.of("compiled", "skipped"))
                        : "[nop-ib] compile skipped: nothing changed in scope";
                out.println(line);
                log.line(line);
            } else {
                int compileExit = compileFn.run(engine, compilePl != null ? null : changed,
                        compilePl, onFallback, allowPartial, json, out, err, log);
                if (compileExit != Commands.EXIT_OK)
                    return compileExit; // zero fake green: a red compile blocks dispatch
                String line = json ? JsonOut.write(Map.of("compiled", true))
                        : "[nop-ib] pre-compile ok";
                out.println(line);
                log.line(line);
            }
        } else {
            String line = json ? JsonOut.write(Map.of("compiled", false))
                    : "[nop-ib] compile skipped (--no-compile): testing possibly stale classes";
            out.println(line);
            log.line(line);
        }

        // --rerun-failed: rerun the classes recorded by the previous failed run
        if (rerunFailed) {
            Map<String, List<String>> failed = readLastFailed(engine);
            if (failed.isEmpty()) {
                out.println(json ? JsonOut.write(Map.of("ok", true, "tests",
                        Map.of("selected", 0, "note", "no recorded failed tests")))
                        : "no recorded failed tests");
                return Commands.EXIT_OK;
            }
            int failures = 0;
            for (Map.Entry<String, List<String>> e : failed.entrySet()) {
                IbModule module = model.module(e.getKey());
                if (module == null)
                    continue;
                TestRun run = runSurefire(engine, module, e.getValue(), json, out, err);
                recordLastFailed(engine, module.getArtifactId(), run);
                report(engine, run, json, out, log);
                if (run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
            return failures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        }
        // widened-module batched delegation results (filled below for plan scope)
        Map<String, TestRun> preBatched = new LinkedHashMap<>();

        if (plModules != null && (paths == null || paths.isEmpty()) && explicitClasses.isEmpty()) {
            // -pl module scope, no explicit classes: full suite per module, modules
            // in parallel (design 06 WR-D6 — closes the parallelism gap vs mvn -T 1C)
            List<String> moduleIds = new ArrayList<>();
            for (String artifactId : plModules.split(",")) {
                // `-pl :artifactId` coordinate form (wave6 6C-4): same meaning as
                // the bare artifactId in a single-module reactor
                String id = artifactId.trim();
                if (id.startsWith(":"))
                    id = id.substring(1);
                if (model.module(id) == null) {
                    err.println("usage error: -pl module not in reactor: " + artifactId);
                    return Commands.EXIT_USAGE;
                }
                moduleIds.add(id);
            }
            // fair worker shares (see MODULE_SLOTS): full sweep -> ~4/module like
            // surefire forkCount; small slice -> budget/slots per module
            // plan 2588: sweep progress is reported as modules complete
            int plTotal = moduleIds.size();
            java.util.concurrent.atomic.AtomicInteger plDone = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.Semaphore workerPermits = new java.util.concurrent.Semaphore(workerBudget(budgetOverride));
            int fairShare = Math.max(1, workerBudget(budgetOverride) / Math.min(Math.max(moduleIds.size(), 1), MODULE_SLOTS));
            Map<String, TestRun> runByModule = new java.util.concurrent.ConcurrentHashMap<>();
            Map<String, Integer> classCounts = new LinkedHashMap<>();
            Set<String> modelSkipped = new LinkedHashSet<>();
            for (String moduleId : moduleIds) {
                IbModule m = model.module(moduleId);
                // model facts gate dispatch (same as the plan-scope branch):
                // skipTests=true (e.g. liteflow disables its script testcases in
                // pom) and modules without a test source tree run nothing
                if ("true".equals(m.getSurefireSkipTests())) {
                    modelSkipped.add(moduleId);
                    continue;
                }
                if (m.getTestSourceDir() == null
                        || !Files.isDirectory(engine.getRepoRoot().resolve(m.getTestSourceDir()))) {
                    modelSkipped.add(moduleId);
                    continue;
                }
                var index = engine.index(moduleId);
                int n = index == null ? 1 : index.testClasses().size();
                classCounts.put(moduleId, Math.max(1, n));
            }
            for (String skippedId : modelSkipped) {
                TestRun run = TestRun.skipped(skippedId, "skipTests=true or no test source (model fact)");
                report(engine, run, json, out, log);
                runByModule.put(skippedId, run);
                reportProgress(engine, plTotal, plDone);
            }
            moduleIds.removeAll(modelSkipped);
            // review F2: batch widened modules here too — the -pl branch used to
            // fall through to per-module serial `-pl :X -am test` delegations
            fillPreBatched(engine, model, moduleIds, preBatched, json, out, log);
            java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (String moduleId : moduleIds) {
                IbModule module = model.module(moduleId);
                int classCount = classCounts.get(moduleId);
                int want = Math.min(classCount, fairShare);
                futures.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                    workerPermits.acquireUninterruptibly(want);
                    try {
                        long t0 = System.currentTimeMillis();
                        // stale model (wave6 audit F3): never fork from stale facts —
                        // Maven re-reads the live poms and is the only valid executor.
                        // 2026-11-25: a widened module already covered by the single
                        // batched delegation (upstream chain tested once) reuses it.
                        TestRun batched = preBatched.get(moduleId);
                        TestRun run = batched != null ? batched
                                : staleReason != null
                                ? runMavenModuleTest(engine, module, json, out, err)
                                : runModuleMaybeCached(engine, cache, forceRun, module,
                                        null, runner, json, out, err, want);
                        if (batched == null && staleReason != null)
                            run.kind = "maven-module(model-stale)";
                        run.durationMs = System.currentTimeMillis() - t0;
                        runByModule.put(moduleId, run);
                        report(engine, run, json, out, log);
                        reportProgress(engine, plTotal, plDone);
                    } finally {
                        workerPermits.release(want);
                    }
                }, moduleTestPool));
            }
            int failures = 0;
            for (var f : futures) {
                try {
                    f.get();
                } catch (Exception e) {
                    err.println("module test failed: " + e);
                    if (e.getCause() != null)
                        e.getCause().printStackTrace(err);
                    failures++;
                }
            }
            for (String moduleId : moduleIds) {
                TestRun run = runByModule.get(moduleId);
                if (run == null || run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
                // review-round Major: preserve lock-timeout exit code (75) for the service
                // layer on batched runs in the -pl branch too
                if (runByModule.values().stream().anyMatch(r -> r.exitCode == Commands.EXIT_LOCK_TIMEOUT))
                    return Commands.EXIT_LOCK_TIMEOUT;
                return failures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        }

        // --class mode is an explicit execution request: independent of the working
        // tree change set and of plan/fallback state (roadmap item 22)
        if (!explicitClasses.isEmpty()) {
            int failures = 0;
            for (String spec : explicitClasses) {
                String moduleId;
                String className;
                int colon = spec.indexOf(':');
                if (colon > 0) {
                    moduleId = spec.substring(0, colon);
                    className = spec.substring(colon + 1);
                } else {
                    moduleId = null;
                    className = spec;
                }
                IbModule module = moduleId != null ? model.module(moduleId)
                        : findModuleForClass(engine, className);
                if (module == null) {
                    err.println("cannot resolve module for test class: " + spec);
                    return Commands.EXIT_USAGE;
                }
                TestRun run = runModuleTests(engine, module, List.of(className), runner, json, out, err, 2);
                recordLastFailed(engine, module.getArtifactId(), run);
                report(engine, run, json, out, log);
                if (run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
            return failures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        }

        // plan scope: affected tests (the pre-compile above already ran for check
        // and default test — plan once over the refreshed unit indexes)
        PlanResult plan = engine.planner().plan(changed, staleReason, allowPartial);

        // hard gate 1 (design 05 §十, wave6 audit F4): partial / wideImpact /
        // fallback reasons / plan warnings MUST be visible in the output, not
        // silently dropped with the plan object
        emitPlanSurface(plan, json, out, log);

        // 2026-11-25 review F2 (analysis 2026-11-25 §F2): the batch fill used to
        // live here — AFTER the -pl branch's early return — making it dead code for
        // -pl scope and leaving the O(N × upstream) serial delegation intact on
        // that path. The fill is now a shared helper invoked from BOTH branches.
        if (explicitClasses.isEmpty())
            fillPreBatched(engine, model, plan.getFullTestModules(), preBatched, json, out, log);

        if (plan.requiresMavenFallback() && !preBatched.isEmpty()
                && batchCoversCompileModules(model, plan, preBatched.keySet())) {
            // 2026-11-25: a batched widened-module delegation already ran the whole
            // upstream chain once with -T 1C; re-delegating here would repeat it.
            // review F1: the short-circuit is ONLY honest when the batch's -am
            // closure actually covers plan.getCompileModules() — a module missing
            // MAIN products (not a widened candidate) would otherwise be skipped
            // entirely and report EXIT_OK while staying stale (silent fake green).
            int batchFailures = 0;
            boolean lockTimeout = false;
            for (TestRun run : preBatched.values()) {
                report(engine, run, json, out, log);
                if (run.exitCode == Commands.EXIT_LOCK_TIMEOUT)
                    lockTimeout = true;
                else if (run.exitCode != Commands.EXIT_OK)
                    batchFailures++;
            }
            // review m3: preserve the lock-timeout exit code for the service layer
            if (lockTimeout)
                return Commands.EXIT_LOCK_TIMEOUT;
            return batchFailures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        }

        if (plan.requiresMavenFallback()) {
            // guard (wave6 audit F7): an empty change set with a fallback
            // requirement used to crash on changed.get(0) — with nothing changed
            // there is nothing to select, so report the honest empty verdict
            if (changed.isEmpty()) {
                out.println(json ? JsonOut.write(Map.of("ok", true, "tests",
                        Map.of("selected", 0, "run", 0, "failed", 0,
                                "note", "fallback required but no changed paths")))
                        : "fallback required but no changed paths — nothing selected");
                return Commands.EXIT_OK;
            }
            // fallback: module full tests via Maven (delegate compile+test to Maven)
            MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
            List<String> fallbackModules = plan.getCompileModules().isEmpty()
                    ? List.of(CompileCommand.owningModuleOf(engine, model, changed.get(0)))
                    : plan.getCompileModules();
            StringBuilder mout = new StringBuilder();
            StringBuilder merr = new StringBuilder();
            // 2026-11-20: -pl 选择器统一走 MavenFallback.plSelectors（:artifactId 形态，
            // 裸名会被 Maven 解析为相对路径项目而报 do not exist）
            // 2026-11-25: enable Maven parallel builds so the single reactor pass
            // over the upstream chain is not serialized (the old serial -pl -am
            // shape made N-module fallbacks slower than plain `mvn -T 1C test`)
            int code = fallback.delegate("-pl " + MavenFallback.plSelectors(fallbackModules)
                    + " -am test -q -T 1C", mout, merr);
            // 2026-11-22 live audit: on failure the delegation output must ride
            // in the JSON (see CompileCommand.outputTail) — exit 1 with no
            // output left the agent unable to self-correct
            TestRun run = new TestRun("maven-full", null);
            run.exitCode = code == MavenFallback.EXIT_LOCK_TIMEOUT ? Commands.EXIT_LOCK_TIMEOUT
                    : (code == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED);
            // 2026-11-27 (coblab observation): a timed-out delegation must not
            // publish surefire XML counts as an authoritative receipt — modules
            // after the timeout never ran, and partial counts read as a false
            // red/green ("run=28 failed=1" on exit 75). Inconclusive runs carry
            // an explicit warning instead of a summary.
            if (code == MavenFallback.EXIT_LOCK_TIMEOUT) {
                run.warnings.add("delegation timed out after " + fallback.getTimeout().toSeconds()
                        + "s — partial surefire counts suppressed (not an authoritative receipt)");
            } else {
                run.summary = extractSummaries(mout.toString());
                // 2026-11-21: `-q` suppresses surefire's console summary lines, so
                // console parsing yields run=0 even for real executions — parse the
                // authoritative surefire XML reports instead when the console gave
                // nothing (the defect that made service jobs report run=0 while
                // surefire had actually run the suite)
                if (run.summary.isEmpty()) {
                    int[] reported = surefireReportsSummary(model, fallbackModules);
                    if (reported != null)
                        run.summary.add(reported);
                }
            }
            run.output = mout.toString();
            // plan 2583: delegation stderr (timeout notice) must reach the report
            if (merr.length() > 0)
                run.warnings.add("maven delegation stderr: " + merr.toString().trim());
            report(engine, run, json, out, log);
            return run.exitCode;
        }

        if (explicitClasses.isEmpty() && plan.getSelectedTests().isEmpty()
                && plan.getFullTestModules().isEmpty()) {
            out.println(json ? JsonOut.write(Map.of("ok", true, "tests",
                    Map.of("selected", 0, "run", 0, "passed", 0, "failed", 0)))
                    : "no affected tests selected");
            return Commands.EXIT_OK;
        }

        int failures = 0;
        List<TestRun> runs = new ArrayList<>();
        // plan 2588: sweep progress over the whole plan scope
        int planTotal = plan.getFullTestModules().size() + plan.getSelectedTests().size();
        java.util.concurrent.atomic.AtomicInteger planDone = new java.util.concurrent.atomic.AtomicInteger();
        if (!explicitClasses.isEmpty()) {
            return Commands.EXIT_OK; // handled above
        } else {
            // full-test modules first (widening), then selected classes per module
            for (String moduleId : plan.getFullTestModules()) {
                IbModule module = model.module(moduleId);
                if (module == null)
                    continue;
                if ("true".equals(module.getSurefireSkipTests())) {
                    runs.add(TestRun.skipped(moduleId, "skipTests=true (model fact)"));
                    reportProgress(engine, planTotal, planDone);
                    continue;
                }
                // no test source tree (model fact): nothing exists to miss — skip honestly
                if (module.getTestSourceDir() == null
                        || !java.nio.file.Files.isDirectory(engine.getRepoRoot().resolve(module.getTestSourceDir()))) {
                    runs.add(TestRun.skipped(moduleId, "no test source directory (model fact)"));
                    reportProgress(engine, planTotal, planDone);
                    continue;
                }
                Path testProducts = module.getTestOutputDir() != null
                        ? engine.getRepoRoot().resolve(module.getTestOutputDir()) : null;
                if (testProducts == null || !java.nio.file.Files.isDirectory(testProducts)) {
                    // widened module without test products: consume the batched
                    // delegation result when available (upstream chain tested once);
                    // fall back to the per-module delegation only for the single-
                    // module case (batching there would add no upstream savings)
                    TestRun run = preBatched.get(moduleId);
                    if (run == null) {
                        run = runMavenModuleTest(engine, module, json, out, err);
                    } else {
                        run.kind = "maven-batched";
                        recordLastFailed(engine, moduleId, run);
                    }
                    runs.add(run);
                    reportProgress(engine, planTotal, planDone);
                    if (run.exitCode != Commands.EXIT_OK)
                        failures++;
                    continue;
                }
                TestRun run = runModuleMaybeCached(engine, cache, forceRun, module, null,
                        runner, json, out, err, Math.max(2, Math.min(Runtime.getRuntime().availableProcessors() - 1, workerBudget(budgetOverride))));
                recordLastFailed(engine, moduleId, run);
                runs.add(run);
                reportProgress(engine, planTotal, planDone);
                if (run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
            for (Map.Entry<String, List<String>> e : plan.getSelectedTests().entrySet()) {
                IbModule module = model.module(e.getKey());
                if (module == null)
                    continue;
                TestRun run = runModuleMaybeCached(engine, cache, forceRun, module, e.getValue(),
                        runner, json, out, err, Math.max(2, Math.min(Runtime.getRuntime().availableProcessors() - 1, workerBudget(budgetOverride))));
                recordLastFailed(engine, e.getKey(), run);
                runs.add(run);
                reportProgress(engine, planTotal, planDone);
                if (run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
        }
        for (TestRun run : runs)
            report(engine, run, json, out, log);
        return failures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
    }

    /**
     * Wave 9 opt-in cache wrapper: on a fingerprint hit with a recorded GREEN,
     * returns an explicit {@code cached-up-to-date} run WITHOUT executing JUnit
     * (visible in human output and JSON as cached — never masquerades as an
     * execution). After a real junit-fork GREEN run, records the cache entry.
     * Red runs and non-fork kinds (surefire/maven fallback) are never cached.
     */
    static TestRun runModuleMaybeCached(IbEngine engine, TestCacheStore cache, boolean force,
                                        IbModule module, List<String> classes, String runner,
                                        boolean json, PrintWriter out, PrintWriter err,
                                        int workers) {
        if (cache == null || force)
            return runModuleTests(engine, module, classes, runner, json, out, err, workers);
        String fp = cache.fingerprint(engine, module);
        Map<String, Object> hit = cache.hit(module.getArtifactId(), fp);
        if (hit != null) {
            TestRun run = new TestRun(module.getArtifactId(), null);
            run.kind = "cached-up-to-date";
            run.summary.add(new int[]{numOf(hit.get("tests")), numOf(hit.get("failed")),
                    numOf(hit.get("errors")), numOf(hit.get("skipped"))});
            run.warnings.add("cache hit (--cache): fingerprint unchanged since last GREEN run; "
                    + "use --force to re-execute");
            return run;
        }
        TestRun run = runModuleTests(engine, module, classes, runner, json, out, err, workers);
        if ("junit-fork".equals(run.kind) && run.exitCode == Commands.EXIT_OK) {
            int t = 0, f = 0, e = 0, sk = 0;
            for (int[] s : run.summary) {
                t += s[0];
                f += s[1];
                e += s[2];
                sk += s[3];
            }
            cache.record(module.getArtifactId(), cache.fingerprint(engine, module), 0, t, f, e, sk);
        }
        return run;
    }

    private static IbModule findModuleForClass(IbEngine engine, String className) {
        for (IbModule module : engine.model().getModules()) {
            var index = engine.index(module.getArtifactId());
            if (index != null && index.classInfo(className) != null)
                return module;
        }
        return null;
    }

    /**
     * Recovery path for a missing or test-less unit index (flink observation,
     * defect 19): when the module has test sources that were never compiled
     * (project installed with -Dmaven.test.skip, baseline stopped earlier in the
     * reactor, or no prior ib compile), run one Maven test-compile, rescan the
     * products and persist a fresh unit index, then re-enumerate through the
     * surefire include filter. Returns null when no test sources exist or the
     * retry yields nothing — callers keep their existing skip/fallback semantics.
     */
    private static List<String> recoverMissingTestClasses(IbEngine engine, IbModule module,
                                                          List<String> warnings) {
        if (!hasTestSources(engine, module))
            return null;
        io.nop.ib.compile.MavenFallback fallback =
                new io.nop.ib.compile.MavenFallback(engine.getRepoRoot());
        StringBuilder mout = new StringBuilder();
        int code = fallback.delegate("-pl :" + module.getArtifactId()
                + " test-compile -q", mout, new StringBuilder());
        if (code != 0)
            return null;
        io.nop.ib.index.UnitIndexStore unitStore = engine.getUnitStore();
        io.nop.ib.index.UnitIndexer indexer = new io.nop.ib.index.UnitIndexer();
        List<Path> outputs = new ArrayList<>();
        if (module.getOutputDir() != null)
            outputs.add(engine.getRepoRoot().resolve(module.getOutputDir()));
        if (module.getTestOutputDir() != null)
            outputs.add(engine.getRepoRoot().resolve(module.getTestOutputDir()));
        unitStore.save(indexer.scan(module.getArtifactId(), outputs,
                engine.getRepoRoot().resolve(module.getBasedir())));
        engine.refreshIndexesIfModelChanged();
        var fresh = engine.index(module.getArtifactId());
        if (fresh == null)
            return null;
        List<String> recovered = new ArrayList<>();
        for (var info : fresh.testClasses())
            recovered.add(info.getClassName());
        recovered = SurefireClassFilter.filter(recovered, module);
        if (!recovered.isEmpty())
            warnings.add("unit index missing/empty: test sources compiled via Maven "
                    + "retry, " + recovered.size() + " classes discovered");
        return recovered;
    }

    /** true when the module declares a test source dir containing .java sources. */
    private static boolean hasTestSources(IbEngine engine, IbModule module) {
        String dir = module.getTestSourceDir();
        if (dir == null)
            return false;
        Path testSrc = engine.getRepoRoot().resolve(dir);
        if (!java.nio.file.Files.isDirectory(testSrc))
            return false;
        try (java.util.stream.Stream<Path> s = java.nio.file.Files.walk(testSrc)) {
            return s.anyMatch(p -> p.getFileName().toString().endsWith(".java"));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Fast-path execution: forked JUnit JVM (design 02 contract). Falls back to
     * surefire ONLY when the junit setup cannot be satisfied (no platform artifacts
     * on the classpath / launcher jar unavailable) — the fallback reason is
     * explicit in the run kind. Missing test classes trigger one test-compile
     * retry via Maven (adaptive expansion, design 01 §十).
     */
    static TestRun runModuleTests(IbEngine engine, IbModule module, List<String> classes,
                                  String runner, boolean json, PrintWriter out, PrintWriter err,
                                  int workerCount) {
        List<String> warnings = new ArrayList<>();
        workerCount = Math.min(workerCount, workerBudgetFromConfig(engine));
        if (!"junit".equals(runner))
            return runSurefire(engine, module, classes, json, out, err);
        // model-facts gate (wave6 6A-2): surefire config dimensions the fork
        // engine cannot faithfully replicate (non-default workingDirectory,
        // additionalClasspathDependencies, repo-internal classpath elements)
        // route to real surefire — zero-fake-green beats speed
        if (module.getSurefireUnsupportedReason() != null) {
            TestRun run = runSurefire(engine, module, classes, json, out, err);
            run.kind = "surefire(model-facts: " + module.getSurefireUnsupportedReason() + ")";
            return run;
        }
        if (classes == null) {
            // full-module fork: enumerate test classes from the unit index
            var index = engine.index(module.getArtifactId());
            if (index == null) {
                // flink observation (defect 19, generalization): a missing index
                // with test sources on disk means the tests were never compiled
                // through ib — recover via one Maven test-compile + rescan instead
                // of dropping to the surefire goal fallback (whose direct-goal
                // invocation ignores phase bindings — candidate defect 20).
                List<String> recovered = recoverMissingTestClasses(engine, module, warnings);
                if (recovered == null) {
                    TestRun run = runSurefire(engine, module, null, json, out, err);
                    run.kind = "surefire(index-missing)";
                    return run;
                }
                classes = recovered;
            } else {
                classes = new ArrayList<>();
                for (var info : index.testClasses())
                    classes.add(info.getClassName());
                // surefire include-pattern parity (defect 14): the index dispatches
                // every JUnit-marked class; Maven only executes the ones matching the
                // module's <includes> (default Test*/*Test/*Tests/*TestCase). Base
                // classes like *ITCase carry @Test methods but rely on a subclass
                // @BeforeAll — running them standalone fails and poisons the module.
                classes = SurefireClassFilter.filter(classes, module);
                if (classes.isEmpty()) {
                    List<String> recovered = recoverMissingTestClasses(engine, module, warnings);
                    if (recovered != null)
                        classes = recovered;
                }
            }
            if (classes.isEmpty()) {
                TestRun run = TestRun.skipped(module.getArtifactId(), "no test classes in unit index");
                return run;
            }
        }
        ClasspathMaterializer materializer = new ClasspathMaterializer(engine.model());
        ClasspathMaterializer.Materialized cp = materializer.testClasspath(module);
        cp.assertNoIntraProjectJars(engine.model());
        // surefire <additionalClasspathElements> parity (wave6 6A-2): repo-external
        // entries are appended verbatim (the parser routes repo-internal ones to
        // the surefire fallback above)
        if (!module.getSurefireAdditionalClasspathElements().isEmpty()) {
            List<String> entries = new ArrayList<>(cp.entries());
            Path repoRootPath = engine.getRepoRoot();
            for (String element : module.getSurefireAdditionalClasspathElements()) {
                Path p = Path.of(element);
                entries.add(p.isAbsolute() ? element : repoRootPath.resolve(element).toString());
            }
            cp = new ClasspathMaterializer.Materialized(entries, cp.missing());
            warnings.add("additionalClasspathElements appended: "
                    + module.getSurefireAdditionalClasspathElements());
        }
        // dispatch-surface ruling (candidate defect 26, zeebe-gateway-grpc): Maven
        // surefire puts test-jar dependencies on the classpath but does NOT discover
        // their test classes — the dispatch surface is the module's OWN test classes
        // only (grpc: 65 mvn classes, all from src/test; the first tests-jar scan
        // attempt over-dispatched 121 classes / 526 tests vs mvn's 462 and was
        // reverted). Test-jar classes stay classpath-only (harness/base classes).
        if (!cp.complete()) {
            TestRun run = runSurefire(engine, module, classes, json, out, err);
            run.kind = "surefire(classpath-incomplete)";
            return run;
        }
        List<String> resetters = configuredResetters(engine);
        JUnitForkExecutor executor = new JUnitForkExecutor(engine.model()).resetters(resetters);
        List<String> forkWarnings = new ArrayList<>();
        io.nop.ib.junit.JUnitWorkerPool pool;
        JUnitForkExecutor.ForkResult fork;
        if (useSingleFork(engine)) {
            List<String> allClasses = classes != null ? classes
                    : engine.index(module.getArtifactId()).testClasses().stream()
                            .map(io.nop.ib.index.ClassInfo::getClassName).collect(java.util.stream.Collectors.toList());
            System.setProperty("nop.ib.rerunBatchSize", String.valueOf(batchSize(engine)));
            try {
                fork = executeRerun(executor, module, cp, allClasses,
                        forkTimeoutMs(engine) / 1000, forkWarnings);
            } finally {
                System.clearProperty("nop.ib.rerunBatchSize");
            }
            forkWarnings.add("single-fork mode: resident worker pool bypassed");
        } else try {
            pool = new io.nop.ib.junit.JUnitWorkerPool(
                    engine.model(), module, cp, resetters, workerCount,
                    workerMaxClasses(engine), forkTimeoutMs(engine));
            fork = pool.run(classes);
        } catch (NopIbException e) {
            // worker setup unsatisfiable (e.g. no JUnit engine on the classpath —
            // JUnit4-only module): explicit surefire fallback, not a doomed fork
            java.io.StringWriter sw = new java.io.StringWriter();
            e.printStackTrace(new java.io.PrintWriter(sw));
            String head = sw.toString().lines().skip(1).findFirst().map(String::trim).orElse("");
            TestRun fb = runSurefire(engine, module, classes, json, out, err);
            fb.kind = "surefire(worker-setup: " + e + " @ " + head + ")";
            return fb;
        }
        forkWarnings.addAll(warnings);
        forkWarnings.addAll(fork.warnings());
        // module-level differential rerun (design 06 WR-D4, v2 semantics): when
        // the worker run fails, rerun the WHOLE module in ONE fresh sequential
        // fork — surefire's own execution model (single JVM, classes in order,
        // cross-class state accumulates). Activiti conformance tests assert on
        // deployment registries accumulated ACROSS test classes: per-class fresh
        // forks reproduce the failure (missing accumulated state) and per-class
        // pollution checks cannot apply, so the only faithful oracle is the
        // surefire-shaped rerun. Fresh result authoritative either way.
        debug("rerun-gate [" + module.getArtifactId() + "] exit="
                + fork.exitCode() + " classes=" + (classes == null ? "null" : classes.size())
                + " failures=" + fork.summary().get("failures"));
        // Per-class worker isolation (workerMaxClasses=1) already gives each class
        // a fresh JVM: there is no cross-class state to re-verify, and forcing all
        // classes into one fresh fork here would reintroduce the heap accumulation
        // that the isolation was chosen to avoid.
        boolean perClassIsolation = workerMaxClasses(engine) == 1;
        if (!perClassIsolation && fork.exitCode() == 1 && classes != null && !classes.isEmpty()) {
            long rerunCap = Long.getLong("nop.ib.moduleRerunTimeoutSeconds", 1800);
            // wave7 E1 experiment switch (default off): failed-only subset rerun.
            // Semantics: rerun ONLY the failed classes fresh; if the subset fails,
            // verdict FAILED as usual. If the subset PASSES, the module verdict
            // STILL comes from a full fresh fork (fail-safe; the Activiti
            // precedent shows order-sensitive failures can vanish in a subset) —
            // but the divergent-pass timing and divergence flag are recorded so
            // the experiment can measure the subset's saving and false-positive
            // rate. With divergence measured 0 across a corpus, the saving is the
            // adoption candidate; the full fork never leaves the default path.
            if ("failed-only".equals(System.getProperty("nop.ib.moduleRerunMode"))
                    && failedClassesOf(fork.summary()) != null) {
                List<String> failedSubset = failedClassesOf(fork.summary());
                debug("rerun E1 failed-only subset, classes="
                        + failedSubset.size() + " cap=" + rerunCap);
                long t0 = System.currentTimeMillis();
                JUnitForkExecutor.ForkResult subset = executor.execute(
                        module, cp, failedSubset, java.time.Duration.ofSeconds(rerunCap));
                long subsetMs = System.currentTimeMillis() - t0;
                forkWarnings.add("E1 failed-only rerun: subset=" + failedSubset.size()
                        + " classes, " + subsetMs + "ms, exit=" + subset.exitCode()
                        + " (full fresh fork still governs the verdict)");
                if (subset.exitCode() != 0) {
                    forkWarnings.add("E1: subset reproduces failures -> genuine, full rerun skipped "
                            + "(saving=" + subsetMs + "ms)");
                    forkWarnings.addAll(subset.warnings());
                    fork = new JUnitForkExecutor.ForkResult(1, fork.summary(), fork.warnings());
                } else {
                    debug("rerun E1 subset PASSED, executing full fresh fork (fail-safe)");
                    JUnitForkExecutor.ForkResult fresh = executeRerun(
                            executor, module, cp, classes, rerunCap, forkWarnings);
                    forkWarnings.add("E1 divergence probe: subset passed but full fork exit="
                            + fresh.exitCode() + " (divergence=" + (fresh.exitCode() == 0 ? "0" : "1") + ")");
                    forkWarnings.addAll(fresh.warnings());
                    fork = fresh;
                }
            } else {
            debug("rerun EXECUTING fresh full-module fork, cap=" + rerunCap);
            JUnitForkExecutor.ForkResult fresh = executeRerun(
                    executor, module, cp, classes, rerunCap, forkWarnings);
            debug("rerun DONE freshExit=" + fresh.exitCode());
            // wave6 audit A-1: a rerun-gate TIMEOUT must not overwrite the worker
            // run's collected results (spring-batch-core precedent — the fresh
            // fork's counts-only result replaced 906 executed tests and
            // starved --rerun-failed of the class list). Fail-safe merge: keep the
            // worker results, mark timedOut, verdict stays FAILED.
            if (fresh.summary().get("timedOut") != null) {
                forkWarnings.add("module differential rerun timed out (cap=" + rerunCap
                        + "s): worker-run results retained, module stays FAILED (fail-safe)");
                Map<String, Object> merged = new LinkedHashMap<>(fork.summary());
                merged.put("timedOut", true);
                fork = new JUnitForkExecutor.ForkResult(1, merged, fork.warnings());
            } else if (fresh.exitCode() == 0) {
                forkWarnings.add("module differential rerun: PASSES in fresh single-fork "
                        + "(worker-model pollution/order divergence) -> fresh result authoritative");
                forkWarnings.addAll(fresh.warnings());
                fork = fresh;
            } else {
                forkWarnings.add("module differential rerun: fails identically in fresh "
                        + "single-fork -> genuine failures confirmed");
                forkWarnings.addAll(fresh.warnings());
                fork = fresh;
            }
            }
        }
        if (fork.exitCode() == -3) {
            // junit setup unsatisfiable -> explicit fallback
            TestRun run = runSurefire(engine, module, classes, json, out, err);
            run.kind = "surefire(" + String.join("; ", fork.warnings()) + ")";
            return run;
        }
        TestRun run = new TestRun(module.getArtifactId(), classes);
        run.kind = "junit-fork";
        // forkWarnings carries the recovery warnings (index-missing recovery,
        // ACLE append, differential rerun verdicts) — they were assembled but
        // never surfaced before (wave6 audit F4 family)
        run.warnings.addAll(forkWarnings);
        run.warnings.addAll(fork.warnings());
        Map<String, Object> summary = fork.summary();
        int tests = numOf(summary.get("tests"));
        int failed = numOf(summary.get("failures"));
        int skipped = numOf(summary.get("skipped"));
        run.summary.add(new int[]{tests, failed, 0, skipped});
        if (summary.get("slowest") instanceof Iterable<?> iter) {
            for (Object o : iter)
                run.warnings.add("slow: " + o);
        }
        // fork-crash diagnostics surfacing (wave6 6C-2, flink-agents abort-134
        // precedent): a fork that died without a result document carries its
        // stderr/stdout tails in the summary — they must reach the run warnings,
        // not stay buried in a map the caller never prints
        if (summary.get("forkError") != null)
            run.warnings.add("forkError: " + summary.get("forkError"));
        if (summary.get("forkStdoutTail") != null)
            run.warnings.add("forkStdoutTail: " + summary.get("forkStdoutTail"));
        if (summary.get("crashed") != null)
            run.warnings.add("fork crashed without result document (exit " + fork.exitCode() + ")");
        if (Boolean.TRUE.equals(summary.get("poolAborted")))
            run.warnings.add("worker pool aborted: see earlier pool warning; module verdict FAILED");
        Object failedList = summary.get("failed");
        if (failedList instanceof Iterable<?> iter) {
            StringBuilder sb = new StringBuilder();
            for (Object o : iter)
                sb.append(o).append('\n');
            run.output = sb.toString();
        }
        if (fork.exitCode() == 2 && !summary.isEmpty()) {
            // missing classes: one test-compile retry via Maven
            io.nop.ib.compile.MavenFallback fallback =
                    new io.nop.ib.compile.MavenFallback(engine.getRepoRoot());
            StringBuilder mout = new StringBuilder();
            int code = fallback.delegate("-pl :" + module.getArtifactId() + " test-compile -q",
                    mout, new StringBuilder());
            if (code == 0) {
                fork = executor.execute(module, cp, classes == null ? List.of() : classes);
                Map<String, Object> s2 = fork.summary();
                // wave6 audits F2/A-3: the retry fork's own exit semantics govern —
                // the old `f2 > 0 ? FAILED : OK` reported EXIT_OK for a retry that
                // executed ZERO tests (still-missing classes, crashed fork) — a
                // fake green. exit 2 again = classes still missing -> FAILED with
                // the missing list; -3 = setup unusable -> surefire fallback.
                if (fork.exitCode() == -3 || s2.isEmpty()) {
                    TestRun fb = runSurefire(engine, module, classes, json, out, err);
                    fb.kind = "surefire(missing-class-retry-unusable)";
                    fb.warnings.addAll(warnings);
                    return fb;
                }
                run.summary.clear();
                int t2 = numOf(s2.get("tests"));
                int f2 = numOf(s2.get("failures"));
                int sk2 = numOf(s2.get("skipped"));
                run.summary.add(new int[]{t2, f2, 0, sk2});
                if (fork.exitCode() == 2) {
                    run.warnings.addAll(warnings);
                    run.warnings.add("missing classes persist after Maven test-compile retry: "
                            + (s2.get("missingClasses") != null ? s2.get("missingClasses") : "unknown"));
                    run.exitCode = Commands.EXIT_FAILED;
                    return run;
                }
                run.warnings.addAll(warnings);
                run.exitCode = fork.exitCode() == 0 && t2 > 0
                        ? Commands.EXIT_OK : Commands.EXIT_FAILED;
                return run;
            }
            // compile retry itself failed: the selected classes cannot be built —
            // the run is FAILED, not silently green (wave6 audit A-3)
            run.warnings.addAll(warnings);
            run.warnings.add("missing-class Maven test-compile retry failed (exit " + code + ")");
            run.exitCode = Commands.EXIT_FAILED;
            return run;
        }
        run.exitCode = fork.exitCode() == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        return run;
    }

    /** batch size for single-fork mode (fresh fork each batch); nop-ib.config.json test.batchSize */
    private static int batchSize(IbEngine engine) {
        Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
        if (Files.isRegularFile(cfg)) {
            try {
                Map<String, Object> root = JsonIn.asMapOrEmpty(
                        JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
                Object test = root.get("test");
                if (test instanceof Map<?, ?> tm && tm.get("batchSize") instanceof Number n)
                    return Math.max(1, n.intValue());
            } catch (Exception ignored) {
                // fall through
            }
        }
        return Integer.getInteger("nop.ib.rerunBatchSize", 0);
    }

    /** bypass the resident worker pool: run the module in one batch fork */
    private static boolean useSingleFork(IbEngine engine) {
        Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
        if (Files.isRegularFile(cfg)) {
            try {
                Map<String, Object> root = JsonIn.asMapOrEmpty(
                        JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
                Object test = root.get("test");
                return test instanceof Map<?, ?> tm && Boolean.TRUE.equals(tm.get("useSingleFork"));
            } catch (Exception ignored) {
                // fall through
            }
        }
        return false;
    }

    /** project-level concurrent fork cap; nop-ib.config.json test.workerBudget */
    private static int workerBudgetFromConfig(IbEngine engine) {
        Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
        if (Files.isRegularFile(cfg)) {
            try {
                Map<String, Object> root = JsonIn.asMapOrEmpty(
                        JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
                Object test = root.get("test");
                if (test instanceof Map<?, ?> tm && tm.get("workerBudget") instanceof Number n)
                    return Math.max(1, n.intValue());
            } catch (Exception ignored) {
                // fall through
            }
        }
        return Integer.MAX_VALUE;
    }

    /** project-level watchdog window (ms); nop-ib.config.json test.forkTimeoutSeconds */
    private static long forkTimeoutMs(IbEngine engine) {
        Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
        if (Files.isRegularFile(cfg)) {
            try {
                Map<String, Object> root = JsonIn.asMapOrEmpty(
                        JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
                Object test = root.get("test");
                if (test instanceof Map<?, ?> tm && tm.get("forkTimeoutSeconds") instanceof Number n)
                    return n.longValue() * 1000;
            } catch (Exception ignored) {
                // fall through to default
            }
        }
        return Long.getLong("nop.ib.forkTimeoutSeconds", 300) * 1000;
    }

    private static int workerMaxClasses(IbEngine engine) {
        Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
        if (Files.isRegularFile(cfg)) {
            try {
                Map<String, Object> root = JsonIn.asMapOrEmpty(
                        JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
                Object test = root.get("test");
                if (test instanceof Map<?, ?> tm && tm.get("workerMaxClasses") instanceof Number n)
                    return n.intValue();
            } catch (Exception ignored) {
                // fall through to default
            }
        }
        return 20;
    }

    private static int numOf(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    /** failed classes from a worker summary ("failed" entries carry class=), or null when absent. */
    static List<String> failedClassesOf(Map<String, Object> summary) {
        Object failedList = summary.get("failed");
        if (!(failedList instanceof Iterable<?> iter))
            return null;
        List<String> out = new ArrayList<>();
        for (Object o : iter) {
            if (o instanceof Map<?, ?> m && m.get("class") != null)
                out.add(String.valueOf(m.get("class")));
        }
        return out.isEmpty() ? null : out;
    }

    /**
     * wave7 E5 experiment switch (default off): a rerun executed in batches of
     * {@code nop.ib.rerunBatchSize} fresh forks instead of one big fork — the
     * zeebe-engine 8k-tests single-fork crash precedent. Batches run
     * sequentially and merge additively; the merged exit is 0 only when every
     * batch is green (zero-fake-green: any batch failure fails the merge).
     */
    static JUnitForkExecutor.ForkResult executeRerun(JUnitForkExecutor executor,
                                                     IbModule module,
                                                     ClasspathMaterializer.Materialized cp,
                                                     List<String> classes,
                                                     long rerunCap,
                                                     List<String> warnings) {
        int batch = Integer.getInteger("nop.ib.rerunBatchSize", 0);
        java.time.Duration cap = java.time.Duration.ofSeconds(rerunCap);
        if (batch <= 0 || classes.size() <= batch)
            return executor.execute(module, cp, classes, cap, "rerun");
        long t0 = System.currentTimeMillis();
        List<JUnitForkExecutor.ForkResult> batches = new ArrayList<>();
        for (int from = 0; from < classes.size(); from += batch) {
            List<String> slice = classes.subList(from, Math.min(from + batch, classes.size()));
            JUnitForkExecutor.ForkResult r = executor.execute(module, cp, slice, cap, "rerun");
            warnings.add("E5 rerun batch " + (from / batch + 1) + "/" + ((classes.size() + batch - 1) / batch)
                    + ": " + slice.size() + " classes, exit=" + r.exitCode());
            batches.add(r);
        }
        warnings.add("E5 batched rerun: " + classes.size() + " classes in "
                + ((classes.size() + batch - 1) / batch) + " forks, "
                + (System.currentTimeMillis() - t0) + "ms total");
        return mergeBatches(batches);
    }

    /**
     * E5 batch merge (zero-fake-green): counts add up; "failed" detail lists
     * concatenate; the merged exit is the FIRST non-zero batch exit — a single
     * red batch makes the whole rerun red.
     */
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
            if (s.get("failed") instanceof Iterable<?> iter)
                for (Object o : iter)
                    if (o instanceof Map<?, ?> m) {
                        Map<String, String> d = new LinkedHashMap<>();
                        d.put("class", String.valueOf(m.get("class")));
                        d.put("method", String.valueOf(m.get("method")));
                        d.put("type", String.valueOf(m.get("type")));
                        d.put("message", String.valueOf(m.get("message")));
                        failed.add(d);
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

    /**
     * review F1: whether the batched delegation's {@code -am} closure covers every
     * module the plan's Maven fallback would have built. Covered = the widened
     * (preBatched) modules themselves plus their transitive upstream dependencies.
     */
    static boolean batchCoversCompileModules(IbModel model, PlanResult plan,
                                             java.util.Set<String> widened) {
        // collect the transitive upstream (dependency) closure of the widened set
        java.util.Set<String> covered = new java.util.HashSet<>(widened);
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(widened);
        if (model == null)
            return false; // no module facts: cannot prove coverage — fail closed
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
        for (String required : plan.getCompileModules())
            if (!covered.contains(required))
                return false;
        return true;
    }

    /** {@code group:artifactId} -> artifactId (null when the form is unexpected). */
    static String artifactOfGa(String ga) {
        if (ga == null)
            return null;
        int colon = ga.indexOf(':');
        return colon >= 0 ? ga.substring(colon + 1) : ga;
    }

    /**
     * design 05 §三 委托形态契约 / review F2: modules whose test products are
     * missing used to each trigger a serial {@code mvn -pl :X -am test} delegation
     * — every -am rebuilt AND re-tested the whole upstream chain, so N wiped modules
     * cost O(N × upstream) Maven work. Batch them into ONE delegation with -T 1C.
     *
     * <p>Invoked from BOTH dispatch branches (-pl scope and plan scope) so the
     * contract holds regardless of the caller's selection form.
     */
    static void fillPreBatched(IbEngine engine, IbModel model, List<String> candidateModules,
                               Map<String, TestRun> preBatched, boolean json, PrintWriter out,
                               RunLog log) {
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
            return; // single widened module: batching adds no upstream savings
        // review-round Major: a batched -am test delegation legitimately runs the
        // full upstream suite (motivating case: 383-test module) — the generic
        // 10min timeout would kill it mid-run and misreport as a lock timeout
        MavenFallback batchFallback = new MavenFallback(engine.getRepoRoot(),
                java.time.Duration.ofMinutes(
                        Long.getLong("nop.ib.maven.batchTimeout", 30)));
        StringBuilder bmout = new StringBuilder();
        StringBuilder bmerr = new StringBuilder();
        int bcode = batchFallback.delegate("-pl " + String.join(",", widenedSelectors)
                + " -am test -q -T 1C", bmout, bmerr);
        int bExit = bcode == MavenFallback.EXIT_LOCK_TIMEOUT ? Commands.EXIT_LOCK_TIMEOUT
                : (bcode == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED);
        for (String moduleId : candidateModules) {
            if (!widenedSelectors.contains(":" + moduleId))
                continue;
            TestRun run = new TestRun(moduleId, null);
            run.kind = "maven-batched";
            run.exitCode = bExit;
            run.output = bmout.toString();
            if (bmerr.length() > 0)
                run.warnings.add("maven delegation stderr: " + bmerr.toString().trim());
            // review m2: the console summary covers the WHOLE batch (upstream chain
            // included) — do not copy it into per-module records; per-module truth
            // comes from the module's own surefire XML reports
            int[] reported = surefireReportsSummary(model, List.of(moduleId));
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

    /** Module-scoped Maven build+test for widened modules lacking test products. */
    static TestRun runMavenModuleTest(IbEngine engine, IbModule module, boolean json,
                                      PrintWriter out, PrintWriter err) {
        TestRun run = new TestRun(module.getArtifactId(), null);
        run.kind = "maven-module";
        // no outer lock (wave 11: ib controls concurrency in-process); the
        // acquiring it here (JVM-scoped FileChannel lock) would self-deadlock the child
        MavenFallback fallback = new MavenFallback(engine.getRepoRoot(),
                java.time.Duration.ofMinutes(30));
        StringBuilder mout = new StringBuilder();
        StringBuilder merr = new StringBuilder();
        int code = fallback.delegate("-pl :" + module.getArtifactId() + " -am test -q",
                mout, merr);
        // plan 2583: delegation diagnostics (timeout notice etc.) reach the run
        // record — they used to be dropped with a throwaway StringBuilder
        if (merr.length() > 0)
            run.warnings.add("maven delegation stderr: " + merr.toString().trim());
        run.output = mout.toString();
        run.exitCode = code == MavenFallback.EXIT_LOCK_TIMEOUT ? Commands.EXIT_LOCK_TIMEOUT
                : (code == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED);
        run.summary = extractSummaries(mout.toString());
        // delegation honesty (coblab-tal 2026-11-22 / coblab 2026-11-23): `-q`
        // maven runs emit no surefire summary lines, so the consumer saw run=0
        // and could not tell green from red. Parse the authoritative surefire
        // XML reports (same fallback as the plan-scope full-delegation branch);
        // only when even the reports carry nothing warn that counts are unknown.
        if (run.summary.isEmpty() && code == 0) {
            int[] reported = surefireReportsSummary(engine.model(),
                    List.of(module.getArtifactId()));
            if (reported != null)
                run.summary.add(reported);
            else
                run.warnings.add("maven delegation produced no surefire summary "
                        + "(quiet run or nothing to execute); test counts unknown, not a green zero");
        }
        if (!json && !mout.isEmpty())
            err.println(mout);
        return run;
    }

    /**
     * Maven args for the surefire-shaped fallback (defect 20): delegate to the
     * {@code test} LIFECYCLE phase, not the {@code surefire:test} goal. A direct
     * goal invocation bypasses phase bindings and the default-test execution's
     * own configuration (includes/argLine/forkCount/excludedGroups) — on flink
     * it dispatched the integration set the unit execution excludes
     * (fs-tests: 41/7/2 vs the lifecycle's 40/7/1). Flag passthrough keeps the
     * lifecycle reachable on external projects: enforcer version pins (flink
     * locks Maven 3.8.6; the local toolchain is newer) and the build cache must
     * not gate a fallback run.
     */
    static String surefireFallbackArgs(IbModule module, List<String> testClasses) {
        return surefireFallbackArgs(module, testClasses, null);
    }

    static String surefireFallbackArgs(IbModule module, List<String> testClasses, Path includesFile) {
        StringBuilder args = new StringBuilder("-pl :" + module.getArtifactId() + " test");
        if (testClasses != null && !testClasses.isEmpty()) {
            if (includesFile != null) {
                args.append(" -Dsurefire.includesFile=")
                        .append(includesFile.toAbsolutePath().toString().replace('\\', '/'));
            } else {
                args.append(" -Dtest=").append(String.join(",", testClasses));
            }
            args.append(" -DfailIfNoSpecifiedTests=false");
        }
        args.append(" -Denforcer.skip=true -Dmaven.build.cache.skipCache=true");
        return args.toString();
    }

    static TestRun runSurefire(IbEngine engine, IbModule module, List<String> testClasses,
                               boolean json, PrintWriter out, PrintWriter err) {
        TestRun run = new TestRun(module.getArtifactId(), testClasses);
        Path includesFile = null;
        if (testClasses != null && !testClasses.isEmpty()) {
            String joined = String.join(",", testClasses);
            if (joined.length() > 3500) {
                try {
                    includesFile = Files.createTempFile("nop-ib-surefire-includes-", ".txt");
                    StringBuilder sb = new StringBuilder();
                    for (String cls : testClasses) {
                        sb.append(cls.replace('.', '/')).append(".java\n");
                    }
                    Files.writeString(includesFile, sb.toString(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    includesFile = null;
                }
            }
        }
        StringBuilder mout = new StringBuilder();
        try {
            String args = surefireFallbackArgs(module, testClasses, includesFile);
            // no outer lock (wave 11: in-process control; see runMavenModuleTest)
            MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
            StringBuilder merr = new StringBuilder();
            int code = fallback.delegate(args, mout, merr);
            // plan 2583: delegation diagnostics (timeout notice etc.) reach the run
            // record — they used to be dropped with a throwaway StringBuilder
            if (merr.length() > 0)
                run.warnings.add("maven delegation stderr: " + merr.toString().trim());
            run.output = mout.toString();
            run.exitCode = code == MavenFallback.EXIT_LOCK_TIMEOUT ? Commands.EXIT_LOCK_TIMEOUT
                    : (code == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED);
        } finally {
            if (includesFile != null) {
                try {
                    Files.deleteIfExists(includesFile);
                } catch (IOException ignored) {
                }
            }
        }
        run.summary = extractSummaries(mout.toString());
        if (!json && !mout.isEmpty())
            err.println(mout);
        return run;
    }

    /** After each run: persist failing test classes for --rerun-failed (design 05 §九). */
    static void recordLastFailed(IbEngine engine, String moduleId, TestRun run) {
        Path stateFile = engine.getRepoRoot().resolve(".nop-ib").resolve("last-failed.json");
        java.util.List<int[]> summaries = run.summary;
        if (run.exitCode == Commands.EXIT_OK) {
            // success clears the recorded failures for this module
            try {
                Map<String, Object> all = readLastFailedMap(stateFile);
                all.remove(moduleId);
                writeMap(stateFile, all);
            } catch (Exception ignored) {
                // best-effort bookkeeping; never affects the run verdict
            }
            return;
        }
        if (run.exitCode == Commands.EXIT_LOCK_TIMEOUT || summaries.isEmpty())
            return;
        try {
            java.util.List<String> failedClasses = new ArrayList<>();
            if ("junit-fork".equals(run.kind)) {
                // junit-fork runs write no surefire reports: use the run's own
                // failure detail (reading the surefire dir would pick up stale
                // reports from an older mvn run of the module)
                for (String line : run.output.split("\n")) {
                    Matcher fm = FAILED_CLASS_LINE.matcher(line);
                    if (fm.find())
                        failedClasses.add(fm.group(1));
                }
            } else {
                IbModule module = engine.model().module(moduleId);
                Path reports = engine.getRepoRoot().resolve(module != null && module.getTestOutputDir() != null
                        ? module.getTestOutputDir().replace("test-classes", "surefire-reports")
                        : "target/surefire-reports");
                if (Files.isDirectory(reports)) {
                    try (var stream = Files.list(reports)) {
                        for (Path p : stream.toList()) {
                            String name = p.getFileName().toString();
                            if (!name.startsWith("TEST-") || !name.endsWith(".txt") && !name.endsWith(".xml"))
                                continue;
                            String text = Files.readString(p);
                            if (text.contains("Failures: 0") && text.contains("Errors: 0"))
                                continue;
                            String cls = name.replaceAll("^TEST-|\\.(txt|xml)$", "").replace('-', '.');
                            failedClasses.add(cls);
                        }
                    }
                }
            }
            if (failedClasses.isEmpty())
                return;
            Map<String, Object> all = readLastFailedMap(stateFile);
            all.put(moduleId, failedClasses);
            writeMap(stateFile, all);
        } catch (Exception ignored) {
            // best-effort bookkeeping; never affects the run verdict
        }
    }

    private static Map<String, Object> readLastFailedMap(Path stateFile) throws Exception {
        if (!Files.isRegularFile(stateFile))
            return new LinkedHashMap<>();
        Object parsed = io.nop.ib.json.JsonIn.silentParse(Files.readString(stateFile));
        return io.nop.ib.json.JsonIn.asMapOrEmpty(parsed);
    }

    private static void writeMap(Path stateFile, Map<String, Object> all) throws Exception {
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, io.nop.ib.json.JsonOut.write(all));
    }

    @SuppressWarnings("unchecked")
    static Map<String, List<String>> readLastFailed(IbEngine engine) {
        Path stateFile = engine.getRepoRoot().resolve(".nop-ib").resolve("last-failed.json");
        if (!Files.isRegularFile(stateFile))
            return Map.of();
        try {
            Map<String, Object> all = readLastFailedMap(stateFile);
            Map<String, List<String>> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : all.entrySet()) {
                if (e.getValue() instanceof Iterable<?> iter) {
                    List<String> classes = new ArrayList<>();
                    for (Object o : iter)
                        classes.add(String.valueOf(o));
                    if (!classes.isEmpty())
                        out.put(e.getKey(), classes);
                }
            }
            return out;
        } catch (Exception e) {
            return Map.of();
        }
    }

    /**
     * Module-level surefire summaries only (defect 20 co-finding): surefire's
     * per-class lines ("Tests run: 32, ... -- in org.example.FooTest") match the
     * same pattern as the final module summary — summing both double-counts
     * every test (flink-fs-tests: 80/14/2 reported for a real 40/7/1 run).
     * Per-class lines carry the " -- in <class>" suffix; strip those lines
     * before matching.
     */
    static List<int[]> extractSummaries(String output) {
        List<int[]> out = new ArrayList<>();
        StringBuilder summaries = new StringBuilder();
        for (String line : output.split("\n")) {
            if (line.contains(" -- in "))
                continue;
            summaries.append(line).append('\n');
        }
        Matcher m = SUREFIRE_SUMMARY.matcher(summaries.toString());
        while (m.find()) {
            out.add(new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4))});
        }
        return out;
    }

    /**
     * Aggregated surefire XML totals for the given modules: reads
     * {@code <basedir>/target/surefire-reports/TEST-*.xml} headers (attributes
     * tests/failures/errors/skipped). Returns null when no report exists —
     * the caller then keeps the (possibly empty) console-based summary.
     */
    static int[] surefireReportsSummary(IbModel model, List<String> moduleIds) {
        int tests = 0, failed = 0, errors = 0, skipped = 0;
        boolean any = false;
        // surefire XML suite header attr order: tests, errors, skipped, failures
        java.util.regex.Pattern header = java.util.regex.Pattern.compile(
                "tests=\"(\\d+)\" errors=\"(\\d+)\" skipped=\"(\\d+)\" failures=\"(\\d+)\"");
        for (String moduleId : moduleIds) {
            IbModule module = model.module(moduleId);
            if (module == null || module.getBasedir() == null)
                continue;
            Path reports = Path.of(model.getRepoRoot()).resolve(module.getBasedir())
                    .resolve("target/surefire-reports");
            if (!java.nio.file.Files.isDirectory(reports))
                continue;
            try (java.util.stream.Stream<Path> files = java.nio.file.Files.list(reports)) {
                for (Path xml : files.filter(p -> p.getFileName().toString()
                        .startsWith("TEST-")).filter(p -> p.getFileName().toString()
                        .endsWith(".xml")).toList()) {
                    String head;
                    try (var in = java.nio.file.Files.newBufferedReader(xml)) {
                        head = in.readLine();
                        head = head == null ? "" : head + "\n" + in.readLine();
                    } catch (java.io.IOException e) {
                        continue;
                    }
                    java.util.regex.Matcher m = header.matcher(head);
                    if (!m.find())
                        continue;
                    try {
                        tests += Integer.parseInt(m.group(1));
                        errors += Integer.parseInt(m.group(2));
                        skipped += Integer.parseInt(m.group(3));
                        failed += Integer.parseInt(m.group(4));
                        any = true;
                    } catch (NumberFormatException ignored) {
                        // malformed header line — skip this report
                    }
                }
            } catch (java.io.IOException e) {
                continue; // unreadable reports dir — keep console facts only
            }
        }
        return any ? new int[]{tests, failed, errors, skipped} : null;
    }

    /**
     * Plan-scope visibility (design 05 §十 hard gate 1, wave6 audit F4):
     * partial / wideImpact / fallbackReason / plan warnings must appear in the
     * command output and the run log — a quiet narrowing of the selection set is
     * the fake-green shape this engine exists to prevent.
     */
    private static void emitPlanSurface(PlanResult plan, boolean json, PrintWriter out, RunLog log) {
        boolean hasScope = plan.isPartial() || plan.isWideImpact()
                || plan.getFallbackReason() != null || !plan.getWarnings().isEmpty();
        if (!hasScope)
            return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partial", plan.isPartial());
        m.put("wideImpact", plan.isWideImpact());
        if (plan.getFallbackReason() != null)
            m.put("fallbackReason", plan.getFallbackReason());
        if (!plan.getWarnings().isEmpty())
            m.put("warnings", plan.getWarnings());
        String line = json ? JsonOut.write(Map.of("plan", m))
                : "[nop-ib] plan: partial=" + plan.isPartial() + " wideImpact=" + plan.isWideImpact()
                        + (plan.getFallbackReason() != null ? " fallback=" + plan.getFallbackReason() : "")
                        + (plan.getWarnings().isEmpty() ? "" : " warnings=" + plan.getWarnings());
        out.println(line);
        log.line(json ? line : JsonOut.write(Map.of("plan", m)));
    }

    private static void report(IbEngine engine, TestRun run, boolean json, PrintWriter out, RunLog log) {
        int total = 0, failed = 0, errors = 0, skipped = 0;
        for (int[] s : run.summary) {
            total += s[0];
            failed += s[1];
            errors += s[2];
            skipped += s[3];
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", run.exitCode == Commands.EXIT_OK);
        m.put("module", run.module);
        m.put("kind", run.kind);
        // wave9: explicit cache flag — a cached green must be machine-
        // distinguishable from an execution, not only via the kind string
        m.put("cached", "cached-up-to-date".equals(run.kind));
        m.put("selected", run.selectedClasses);
        if (!run.warnings.isEmpty())
            m.put("warnings", run.warnings);
        m.put("run", total);
        m.put("failed", failed);
        m.put("errors", errors);
        m.put("skipped", skipped);
        if (run.durationMs > 0)
            m.put("durationMs", run.durationMs);
        // failure detail (class/method/type/message) — parity analysis needs the
        // exact failing set, not just counts; skipped-run reason lives in output
        // too but must NOT surface as failedDetail (it is not a failure)
        if (!run.output.isBlank() && !"skipped".equals(run.kind))
            m.put("failedDetail", run.output.trim());
        else if (!run.output.isBlank())
            m.put("skipReason", run.output.trim());
        if (run.exitCode == Commands.EXIT_LOCK_TIMEOUT)
            m.put("lockTimeout", true);
        String human = json ? JsonOut.write(m)
                : (String.format("[nop-ib] %s (%s) tests: run=%d failed=%d errors=%d skipped=%d%s%s",
                        run.module, run.kind, total, failed, errors, skipped,
                        run.selectedClasses != null ? " (selected=" + run.selectedClasses.size() + ")" : " (full)",
                        run.warnings.isEmpty() ? "" : " warn=" + run.warnings));
        out.println(human);
        // durable record: the same line + structured entry into the run log
        log.module(m, human);
    }

    static final class TestRun {
        final String module;
        final List<String> selectedClasses;
        String kind = "surefire";
        int exitCode = Commands.EXIT_OK;
        List<int[]> summary = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        String output = "";
        long durationMs;

        TestRun(String module, List<String> selectedClasses) {
            this.module = module;
            this.selectedClasses = selectedClasses;
        }

        static TestRun skipped(String module, String reason) {
            TestRun run = new TestRun(module, null);
            run.kind = "skipped";
            run.output = reason;
            return run;
        }
    }
}
