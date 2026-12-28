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
     * plan 2699 D1: the total worker budget defaults to half the machine,
     * {@code max(2, ceil(cores/2))} — plan 2698 proved the old 4x-cores budget
     * (64 forks on 16 cores) dilutes each class's execution window ~4x and
     * fires false 300s watchdog kills (6,537 kills on Maven-green tests).
     * Half the machine is deliberately reserved for the user's other
     * programs. An explicit {@code nop.ib.workerBudget} still wins; raising it
     * above cores/2 is operator responsibility (2698's watchdog + quarantine
     * remain the safety net). Cores come from an injectable supplier (test
     * seam) consulted by {@link #workerBudgetDefault()}, {@link #moduleSlots()}
     * and the lazy {@code moduleTestPool} sizing (appr-1a) — never a live read
     * frozen at class-load.
     */
    static volatile java.util.function.IntSupplier coresSupplier;

    /** Test seam: inject a core-count supplier (null restores the live read). */
    static void setCoresSupplier(java.util.function.IntSupplier supplier) {
        coresSupplier = supplier;
    }

    static int cores() {
        java.util.function.IntSupplier s = coresSupplier;
        return s != null ? s.getAsInt() : Runtime.getRuntime().availableProcessors();
    }

    /** plan 2699 D1 default: max(2, ceil(cores/2)), sysprop override wins. */
    static int workerBudgetDefault() {
        return Math.max(2, Integer.getInteger("nop.ib.workerBudget", (cores() + 1) / 2));
    }

    /**
     * Wave 10 service seam (design 07 §2.3): the service layer compresses the
     * effective per-job worker budget to {@code max(1, permits / activeJobs)}
     * while other projects are running. plan 2583: the override travels as a
     * per-job PARAMETER (NopIbMain.run overload → TestCommand.test → runTest) —
     * the old global static field was overwritten/cleared by concurrent service
     * jobs sharing the moduleTestPool threads. CLI runs pass 0, so their
     * behavior is byte-for-byte unchanged.
     */
    static int workerBudget(int budgetOverride) {
        return budgetOverride > 0 ? Math.max(1, budgetOverride) : workerBudgetDefault();
    }

    /**
     * plan 2588 progress: publish modulesDone/modulesTotal for the repo root so
     * a long-polling client sees the sweep advance. Called from both main
     * dispatch paths (plan scope and the parallel -pl sweep).
     */
    private static void reportProgress(IbEngine engine, int total,
                                       java.util.concurrent.atomic.AtomicInteger done) {
        io.nop.ib.runtime.ProgressRegistry.update(engine.getRepoRoot(), Map.of(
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
    /** wave7 E4 experiment knob: independent module-slot override (serial = 1). */
    static int moduleSlots() {
        return Math.max(1, Integer.getInteger("nop.ib.moduleSlots",
                Math.max(4, workerBudgetDefault() / 4)));
    }

    /** Keeps live per-class progress lines from interleaving across module threads. */
    private static final Object PROGRESS_LOG_LOCK = new Object();

    /**
     * plan 2699 (appr-1a): lazily initialized AFTER the cores seam so the pool
     * width always reflects the injected supplier, not a class-load snapshot.
     */
    private static volatile java.util.concurrent.ExecutorService moduleTestPool;

    private static java.util.concurrent.ExecutorService moduleTestPool() {
        java.util.concurrent.ExecutorService pool = moduleTestPool;
        if (pool == null) {
            synchronized (TestCommand.class) {
                pool = moduleTestPool;
                if (pool == null) {
                    pool = java.util.concurrent.Executors.newFixedThreadPool(
                            moduleSlots(),
                            r -> {
                                Thread t = new Thread(r, "nop-ib-module-test");
                                t.setDaemon(true);
                                return t;
                            });
                    moduleTestPool = pool;
                }
            }
        }
        return pool;
    }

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

    static final CompileFn DEFAULT_COMPILE_FN = CompileCommand::runCompile;
    static CompileFn compileFn = DEFAULT_COMPILE_FN;

    static List<String> configuredResetters(IbEngine engine) {
        return TestConfig.load(engine, null).resetters;
    }

    public static int test(IbEngine engine, List<String> paths, String plModules,
                           List<String> explicitClasses, boolean allowPartial, boolean json,
                           boolean includeCompile, String onFallback, boolean rerunFailed,
                           String runner, boolean useCache, boolean forceRun, boolean noCompile,
                           PrintWriter out, PrintWriter err) {
        return test(engine, paths, plModules, explicitClasses, allowPartial, json,
                includeCompile, onFallback, rerunFailed, runner, useCache, forceRun, noCompile,
                false, 0, out, err);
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
        return test(engine, paths, plModules, explicitClasses, allowPartial, json,
                includeCompile, onFallback, rerunFailed, runner, useCache, forceRun, noCompile,
                false, budgetOverride, out, err);
    }

    public static int test(IbEngine engine, List<String> paths, String plModules,
                           List<String> explicitClasses, boolean allowPartial, boolean json,
                           boolean includeCompile, String onFallback, boolean rerunFailed,
                           String runner, boolean useCache, boolean forceRun, boolean noCompile,
                           boolean failFast, int budgetOverride, PrintWriter out, PrintWriter err) {
        return test(engine, paths, plModules, explicitClasses, allowPartial, json, includeCompile,
                onFallback, rerunFailed, runner, useCache, forceRun, noCompile, failFast,
                budgetOverride, out, err, List.of());
    }

    /** CLI entry that also records the invocation args in the telemetry record. */
    public static int test(IbEngine engine, List<String> paths, String plModules,
                           List<String> explicitClasses, boolean allowPartial, boolean json,
                           boolean includeCompile, String onFallback, boolean rerunFailed,
                           String runner, boolean useCache, boolean forceRun, boolean noCompile,
                           boolean failFast, int budgetOverride, PrintWriter out, PrintWriter err,
                           List<String> invocationArgs) {
        RunLog log = RunLog.start(engine.getRepoRoot(), includeCompile ? "check" : "test");
        TestCacheStore cache = useCache ? new TestCacheStore(engine) : null;
        try {
            int code = runTest(engine, paths, plModules, explicitClasses, allowPartial, json,
                    includeCompile, onFallback, rerunFailed, runner, cache, forceRun, noCompile,
                    failFast, budgetOverride, out, err, log);
            if (cache != null)
                cache.save();
            log.exitCode(code);
            return code;
        } finally {
            log.close();
            RunTelemetryBridge.append(engine.getRepoRoot(), log, invocationArgs);
            RunLog.announce(out, log);
        }
    }

    static int runTest(IbEngine engine, List<String> paths, String plModules,
                       List<String> explicitClasses, boolean allowPartial, boolean json,
                       boolean includeCompile, String onFallback, boolean rerunFailed,
                       String runner, TestCacheStore cache, boolean forceRun, boolean noCompile,
                       int budgetOverride, PrintWriter out, PrintWriter err, RunLog log) {
        return runTest(engine, paths, plModules, explicitClasses, allowPartial, json,
                includeCompile, onFallback, rerunFailed, runner, cache, forceRun, noCompile,
                false, budgetOverride, out, err, log);
    }

    static int runTest(IbEngine engine, List<String> paths, String plModules,
                       List<String> explicitClasses, boolean allowPartial, boolean json,
                       boolean includeCompile, String onFallback, boolean rerunFailed,
                       String runner, TestCacheStore cache, boolean forceRun, boolean noCompile,
                       boolean failFast, int budgetOverride, PrintWriter out, PrintWriter err, RunLog log) {
        IbModel model = engine.model();
        // A previous compile may have updated only part of its products/indexes.
        // Even when the source snapshot is clean, that state needs recovery.
        boolean pendingRecovery = !Files.notExists(engine.getRepoRoot().resolve(".nop-ib")
                .resolve("pending-compile-impact.json"));
        // design 12 §2.2: dispatch selection stays the caller's paths; the default
        // (bare) change set is ib's own snapshot dirty set — no git dependency.
        // Deleted paths are included so the compile pass performs the I4 sweep.
        List<String> changed;
        io.nop.ib.engine.SourceSnapshot bareSnapshot = null;
        if (paths != null && !paths.isEmpty()) {
            changed = paths;
        } else if (plModules != null) {
            changed = List.of();
        } else {
            io.nop.ib.engine.SourceSnapshot snapshot = new io.nop.ib.engine.SourceSnapshot(engine);
            bareSnapshot = snapshot;
            List<String> moduleIds = new ArrayList<>();
            for (IbModule m : model.getModules())
                moduleIds.add(m.getArtifactId());
            io.nop.ib.engine.SourceSnapshot.Result scan = snapshot.scan(model, moduleIds);
            changed = new ArrayList<>();
            changed.addAll(scan.dirtyFiles());
            changed.addAll(scan.deletedFiles());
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
        if (!preCompile && pendingRecovery) {
            String reason = "pending compile recovery cannot be bypassed with --no-compile";
            out.println(json ? JsonOut.write(Map.of("ok", false, "reason", reason)) : reason);
            log.line(reason);
            return Commands.EXIT_FAILED;
        }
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
            if (compilePl == null && changed.isEmpty() && explicitClasses.isEmpty() && !pendingRecovery) {
                String line = json ? JsonOut.write(Map.of("compiled", "skipped"))
                        : "[nop-ib] compile skipped: nothing changed in scope";
                out.println(line);
                log.line(line);
            } else if (staleReason != null
                    && !"fail".equals(onFallback)
                    && !rerunFailed
                    && explicitClasses.isEmpty()
                    && !pendingRecovery
                    && compileFn == DEFAULT_COMPILE_FN
                    && (plModules == null || paths == null || paths.isEmpty())
                    && allPlModulesWillRunMavenTest(engine, model, plModules)) {
                // Plan 2601 G4e: avoid double Maven delegation (compile test-compile
                // followed immediately by mvn test) when the subsequent dispatch
                // unconditionally delegates to full Maven test lifecycle.
                String line = json ? JsonOut.write(Map.of("compiled", true,
                        "note", "delegated together with Maven test (model-stale)"))
                        : "[nop-ib] pre-compile folded into Maven test delegation (model-stale)";
                out.println(line);
                log.line(line);
            } else {
                int compileExit = compileFn.run(engine, compilePl != null ? null : changed,
                        compilePl, onFallback, allowPartial, json, out, err, log);
                if (compileExit != Commands.EXIT_OK)
                    return compileExit; // zero fake green: a red compile blocks dispatch
                if (pendingRecovery && !Files.notExists(engine.getRepoRoot().resolve(".nop-ib")
                        .resolve("pending-compile-impact.json"))) {
                    String reason = "pending compile recovery remains incomplete after pre-compile";
                    out.println(json ? JsonOut.write(Map.of("ok", false, "reason", reason)) : reason);
                    log.line(reason);
                    return Commands.EXIT_FAILED;
                }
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
            // fair worker shares (see moduleSlots()): full sweep -> ~4/module like
            // surefire forkCount; small slice -> budget/slots per module
            // plan 2588: sweep progress is reported as modules complete
            int plTotal = moduleIds.size();
            java.util.concurrent.atomic.AtomicInteger plDone = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.Semaphore workerPermits = new java.util.concurrent.Semaphore(workerBudget(budgetOverride), true);
            int fairShare = Math.max(1, workerBudget(budgetOverride) / Math.min(Math.max(moduleIds.size(), 1), moduleSlots()));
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
            java.util.concurrent.atomic.AtomicBoolean cancelled =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            java.util.concurrent.atomic.AtomicBoolean stopEarly =
                    new java.util.concurrent.atomic.AtomicBoolean(false);
            List<String> unrunModules = java.util.Collections.synchronizedList(new ArrayList<>());
            java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            // LPT start order (descending class count): the tail of a sweep is
            // owned by the longest module, so starting it first shortens the
            // critical path. Reporting order stays `moduleIds` (deterministic).
            List<String> dispatchOrder = new ArrayList<>(moduleIds);
            dispatchOrder.sort((a, b) -> Integer.compare(
                    classCounts.getOrDefault(b, 1), classCounts.getOrDefault(a, 1)));
            for (String moduleId : dispatchOrder) {
                IbModule module = model.module(moduleId);
                int classCount = classCounts.get(moduleId);
                int want = Math.min(classCount, fairShare);
                futures.add(moduleTestPool().submit(() -> {
                    if (cancelled.get() || Thread.currentThread().isInterrupted())
                        return;
                    if (failFast && stopEarly.get()) {
                        unrunModules.add(moduleId);
                        return;
                    }
                    try {
                        workerPermits.acquire(want);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    try {
                        if (cancelled.get() || Thread.currentThread().isInterrupted())
                            return;
                        if (failFast && stopEarly.get()) {
                            unrunModules.add(moduleId);
                            return;
                        }
                        long t0 = System.currentTimeMillis();
                        TestRun batched = preBatched.get(moduleId);
                        TestRun run = batched != null ? batched
                                : staleReason != null
                                ? runMavenModuleTest(engine, module, json, out, err)
                                : runModuleMaybeCached(engine, pendingRecovery ? null : cache, forceRun, module,
                                        null, runner, json, out, err, want, failFast);
                        if (batched == null && staleReason != null)
                            run.kind = "maven-module(model-stale)";
                        run.durationMs = System.currentTimeMillis() - t0;
                        runByModule.put(moduleId, run);
                        if (failFast && run.exitCode != Commands.EXIT_OK)
                            stopEarly.set(true);
                        report(engine, run, json, out, log);
                        reportProgress(engine, plTotal, plDone);
                    } finally {
                        workerPermits.release(want);
                    }
                }));
            }
            int failures = 0;
            boolean interrupted = awaitFuturesCancellable(futures, cancelled, engine.getRepoRoot(), err);
            if (interrupted)
                return Commands.EXIT_FAILED;
            Set<String> unrunSet = new LinkedHashSet<>(unrunModules);
            for (String moduleId : moduleIds) {
                TestRun run = runByModule.get(moduleId);
                if (run == null && unrunSet.contains(moduleId))
                    continue;
                if (run != null && !"skipped".equals(run.kind))
                    recordLastFailed(engine, moduleId, run);
                if (run == null || run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
            if (!unrunSet.isEmpty())
                emitFailFastModulesSummary(new ArrayList<>(unrunSet), json, out, log);
            if (runByModule.values().stream().anyMatch(r -> r.exitCode == Commands.EXIT_MAVEN_TIMEOUT))
                return Commands.EXIT_MAVEN_TIMEOUT;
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
        if (pendingRecovery) {
            // The marker is consumed by compile; the old change set cannot
            // describe all recovered impacts. Do not select or cache narrowly.
            plan.getSelectedTests().clear();
            for (IbModule module : model.getModules())
                plan.addFullTestModule(module.getArtifactId());
            plan.warn("pending compile recovery: full reactor test scope, cache bypassed");
        }

        // hard gate 1 (design 05 §十, wave6 audit F4): partial / wideImpact /
        // fallback reasons / plan warnings MUST be visible in the output, not
        // silently dropped with the plan object
        emitPlanSurface(plan, json, out, log);

        // 2026-11-25 review F2 (analysis 2026-11-25 §F2): the batch fill used to
        // live here — AFTER the -pl branch's early return — making it dead code for
        // -pl scope and leaving the O(N × upstream) serial delegation intact on
        // that path. The fill is now a shared helper invoked from BOTH branches.
        if (explicitClasses.isEmpty() && !(pendingRecovery && plan.requiresMavenFallback()))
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
            // telemetry: whole-run fallback (evaluated after the index recovery, which
            // is also relative to the previous compile's products)
            log.fallback(plan.getFallbackReason());
            // guard (wave6 audit F7): an empty change set with a fallback
            // requirement used to crash on changed.get(0) — with nothing changed
            // there is nothing to select, so report the honest empty verdict
            if (changed.isEmpty() && !pendingRecovery) {
                out.println(json ? JsonOut.write(Map.of("ok", true, "tests",
                        Map.of("selected", 0, "run", 0, "failed", 0,
                                "note", "fallback required but no changed paths")))
                        : "fallback required but no changed paths — nothing selected");
                return Commands.EXIT_OK;
            }
            // fallback: module full tests via Maven (delegate compile+test to Maven)
            MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
            List<String> fallbackModules;
            boolean wholeReactorFallback = pendingRecovery;
            if (pendingRecovery) {
                fallbackModules = allReactorModuleIds(model);
            } else if (!plan.getCompileModules().isEmpty()) {
                fallbackModules = plan.getCompileModules();
            } else {
                fallbackModules = resolveChangedModules(model, changed);
                if (fallbackModules.isEmpty()) {
                    wholeReactorFallback = true;
                    fallbackModules = allReactorModuleIds(model);
                }
            }
            // IB-FIX-2 (2026-12-06): bounded tail buffers instead of unbounded StringBuilders.
            // MavenFallback pumps the full child stdout into the Appendable; with a chatty or
            // hung build this grew to ~2 GB and died in a single append:
            //   "Exception in thread \"nop-ib-maven-pump\" java.lang.OutOfMemoryError:
            //    Required array length 2147483638 + 158 is too large
            //    at io.nop.ib.compile.MavenFallback.lambda$delegate$0(MavenFallback.java:119)"
            // That OOM in turn killed the lane thread (see ServiceCore catch-Throwable fix).
            // BoundedTailBuffer already backs MvnCommand and SurefireBridge; this path missed it.
            io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(512 * 1024);
            io.nop.ib.util.BoundedTailBuffer merr = new io.nop.ib.util.BoundedTailBuffer(256 * 1024);
            String fallbackArgs = wholeReactorFallback ? "test -q -T 1C"
                    : "-pl " + MavenFallback.plSelectors(fallbackModules) + " -am test -q -T 1C";
            int code = fallback.delegate(fallbackArgs, mout, merr);
            TestRun run = new TestRun("maven-full", null);
            run.exitCode = SurefireBridge.exitCodeFromMaven(code);
            if (code == MavenFallback.EXIT_MAVEN_TIMEOUT) {
                run.warnings.add("delegation timed out after " + fallback.getTimeout().toSeconds()
                        + "s — partial surefire counts suppressed (not an authoritative receipt)");
            } else {
                run.summary = extractSummaries(mout.toString());
                if (run.summary.isEmpty()) {
                    int[] reported = surefireReportsSummary(model, fallbackModules);
                    if (reported != null)
                        run.summary.add(reported);
                }
            }
            run.output = mout.toString();
            String merrText = merr.toString();
            if (!merrText.isEmpty())
                run.warnings.add("maven delegation stderr: " + merrText.trim());
            if (bareSnapshot != null && run.exitCode == Commands.EXIT_OK)
                bareSnapshot.save();
            // 2026-12-05 defect ①: the whole-reactor recovery fallback (Maven full
            // test) IS the completed recovery — clear the pending intent on success,
            // or the recovery gate re-arms on every later run (loop实录见 12-05 日志)
            if (run.exitCode == Commands.EXIT_OK)
                io.nop.ib.compile.IncrementalCompileExecutor
                        .clearPendingCompileImpact(engine.getRepoRoot());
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
        // design 06 WR-D6: the affected plan scope dispatches through the
        // same module slots as `-pl` (explicitClasses already returned above).
        List<PlanTask> entries = new ArrayList<>();
            // full-test modules first (widening), then selected classes per module
            for (String moduleId : plan.getFullTestModules()) {
                IbModule module = model.module(moduleId);
                if (module == null)
                    continue;
                if ("true".equals(module.getSurefireSkipTests())) {
                    entries.add(PlanTask.done(
                            TestRun.skipped(moduleId, "skipTests=true (model fact)")));
                    continue;
                }
                // no test source tree (model fact): nothing exists to miss — skip honestly
                if (module.getTestSourceDir() == null
                        || !java.nio.file.Files.isDirectory(engine.getRepoRoot().resolve(module.getTestSourceDir()))) {
                    entries.add(PlanTask.done(
                            TestRun.skipped(moduleId, "no test source directory (model fact)")));
                    continue;
                }
                Path testProducts = module.getTestOutputDir() != null
                        ? engine.getRepoRoot().resolve(module.getTestOutputDir()) : null;
                if (testProducts == null || !java.nio.file.Files.isDirectory(testProducts)) {
                    // widened module without test products: consume the batched
                    // delegation result when available (upstream chain tested once);
                    // fall back to the per-module delegation only for the single-
                    // module case (batching there would add no upstream savings)
                    TestRun batched = preBatched.get(moduleId);
                    if (batched != null) {
                        batched.kind = "maven-batched";
                        entries.add(PlanTask.done(batched));
                    } else {
                        entries.add(PlanTask.maven(module));
                    }
                    continue;
                }
                var index = engine.index(moduleId);
                int classCount = index == null ? 1 : Math.max(1, index.testClasses().size());
                entries.add(new PlanTask(module, null, classCount, false));
            }
            for (Map.Entry<String, List<String>> e : plan.getSelectedTests().entrySet()) {
                IbModule module = model.module(e.getKey());
                if (module == null)
                    continue;
                List<String> classes = e.getValue();
                entries.add(new PlanTask(module, classes,
                        Math.max(1, classes == null ? 1 : classes.size()), false));
            }
            // completed runs (skipped / batched) publish progress immediately;
            // executed tasks publish as they finish.
            for (PlanTask t : entries)
                if (t.done != null)
                    reportProgress(engine, planTotal, planDone);
            // pending-recovery runs must stay uncached: the old change set cannot
            // describe the recovered impact, so a cache hit would be a fake green.
            List<String> unrunPlanModules = java.util.Collections.synchronizedList(new ArrayList<>());
            Map<PlanTask, TestRun> results = dispatchPlanTasks(engine, entries,
                    workerBudget(budgetOverride), pendingRecovery ? null : cache, forceRun, runner, json, out, err,
                    planTotal, planDone, failFast, unrunPlanModules);
            Set<String> unrunPlanSet = new LinkedHashSet<>(unrunPlanModules);
            // report in plan order (stable output regardless of completion order)
            for (PlanTask t : entries) {
                TestRun run = t.done != null ? t.done : results.get(t);
                if (run == null) {
                    String modName = t.module != null ? t.module.getArtifactId()
                            : (t.classes != null && !t.classes.isEmpty() ? t.classes.get(0) : null);
                    if (modName != null && unrunPlanSet.contains(modName))
                        continue; // explicitly stopped early by --fail-fast, not a crash
                    failures++; // task crashed: the dispatcher printed the cause
                    continue;
                }
                runs.add(run);
                if (!"skipped".equals(run.kind))
                    recordLastFailed(engine, run.module, run);
                if (run.exitCode != Commands.EXIT_OK)
                    failures++;
            }
        for (TestRun run : runs)
            report(engine, run, json, out, log);
        if (!unrunPlanSet.isEmpty())
            emitFailFastModulesSummary(new ArrayList<>(unrunPlanSet), json, out, log);
        if (runs.stream().anyMatch(r -> r.exitCode == Commands.EXIT_MAVEN_TIMEOUT))
            return Commands.EXIT_MAVEN_TIMEOUT;
        return failures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
    }

    /**
     * One unit of the affected plan scope: a full-module run ({@code classes ==
     * null}), a selected-class run, an already-executed run ({@code done}), or a
     * per-module Maven delegation for a widened module without test products.
     */
    static final class PlanTask {
        final IbModule module;
        final List<String> classes;
        final int classCount;
        final boolean maven;
        final TestRun done;

        PlanTask(IbModule module, List<String> classes, int classCount, boolean maven) {
            this(module, classes, classCount, maven, null);
        }

        private PlanTask(IbModule module, List<String> classes, int classCount, boolean maven,
                         TestRun done) {
            this.module = module;
            this.classes = classes;
            this.classCount = classCount;
            this.maven = maven;
            this.done = done;
        }

        static PlanTask done(TestRun run) {
            return new PlanTask(null, null, 0, false, run);
        }

        static PlanTask maven(IbModule module) {
            return new PlanTask(module, null, 1, true);
        }
    }

    /** test seam: module execution inside the parallel dispatcher. */
    @FunctionalInterface
    interface ModuleRunFn {
        TestRun run(IbEngine engine, TestCacheStore cache, boolean force, IbModule module,
                    List<String> classes, String runner, boolean json, PrintWriter out,
                    PrintWriter err, int workers);

        default TestRun run(IbEngine engine, TestCacheStore cache, boolean force, IbModule module,
                            List<String> classes, String runner, boolean json, PrintWriter out,
                            PrintWriter err, int workers, boolean failFast) {
            return run(engine, cache, force, module, classes, runner, json, out, err, workers);
        }
    }

    static final ModuleRunFn DEFAULT_MODULE_RUN_FN = new ModuleRunFn() {
        @Override
        public TestRun run(IbEngine engine, TestCacheStore cache, boolean force, IbModule module,
                           List<String> classes, String runner, boolean json, PrintWriter out,
                           PrintWriter err, int workers) {
            return runModuleMaybeCached(engine, cache, force, module, classes, runner, json, out, err, workers, false);
        }

        @Override
        public TestRun run(IbEngine engine, TestCacheStore cache, boolean force, IbModule module,
                           List<String> classes, String runner, boolean json, PrintWriter out,
                           PrintWriter err, int workers, boolean failFast) {
            return runModuleMaybeCached(engine, cache, force, module, classes, runner, json, out, err, workers, failFast);
        }
    };

    static ModuleRunFn moduleRunFn = DEFAULT_MODULE_RUN_FN;

    /** LPT order: descending class count, ties keep plan order (stable). */
    static List<PlanTask> sortedForDispatch(List<PlanTask> pending) {
        List<PlanTask> order = new ArrayList<>(pending);
        order.sort((a, b) -> Integer.compare(b.classCount, a.classCount));
        return order;
    }

    static Map<PlanTask, TestRun> dispatchPlanTasks(IbEngine engine, List<PlanTask> tasks,
                                                    int budget, TestCacheStore cache,
                                                    boolean force, String runner, boolean json,
                                                    PrintWriter out, PrintWriter err,
                                                    int progressTotal,
                                                    java.util.concurrent.atomic.AtomicInteger progressDone) {
        return dispatchPlanTasks(engine, tasks, budget, cache, force, runner, json, out, err,
                progressTotal, progressDone, false, null);
    }

    static Map<PlanTask, TestRun> dispatchPlanTasks(IbEngine engine, List<PlanTask> tasks,
                                                    int budget, TestCacheStore cache,
                                                    boolean force, String runner, boolean json,
                                                    PrintWriter out, PrintWriter err,
                                                    int progressTotal,
                                                    java.util.concurrent.atomic.AtomicInteger progressDone,
                                                    boolean failFast, List<String> unrunModules) {
        Map<PlanTask, TestRun> results = new java.util.concurrent.ConcurrentHashMap<>();
        List<PlanTask> pending = new ArrayList<>();
        for (PlanTask t : tasks)
            if (t.done == null)
                pending.add(t);
        if (pending.isEmpty())
            return results;
        int effectiveBudget = Math.max(1, budget);
        java.util.concurrent.Semaphore permits =
                new java.util.concurrent.Semaphore(effectiveBudget, true);
        int fairShare = Math.max(1, effectiveBudget
                / Math.min(Math.max(pending.size(), 1), moduleSlots()));
        java.util.concurrent.atomic.AtomicBoolean cancelled =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicBoolean stopEarly =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        List<PlanTask> dispatchOrder = sortedForDispatch(pending);
        List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (PlanTask task : dispatchOrder) {
            int want = task.maven ? 0 : Math.max(1, Math.min(task.classCount, fairShare));
            futures.add(moduleTestPool().submit(() -> {
                if (cancelled.get() || Thread.currentThread().isInterrupted())
                    return;
                if (failFast && stopEarly.get()) {
                    recordUnrunTask(task, unrunModules);
                    return;
                }
                if (want > 0) {
                    try {
                        permits.acquire(want);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                try {
                    if (cancelled.get() || Thread.currentThread().isInterrupted())
                        return;
                    if (failFast && stopEarly.get()) {
                        recordUnrunTask(task, unrunModules);
                        return;
                    }
                    TestRun run = task.maven
                            ? runMavenModuleTest(engine, task.module, json, out, err)
                            : moduleRunFn.run(engine, cache, force, task.module, task.classes,
                                    runner, json, out, err, want, failFast);
                    results.put(task, run);
                    if (failFast && run.exitCode != Commands.EXIT_OK)
                        stopEarly.set(true);
                    if (engine != null)
                        reportProgress(engine, progressTotal, progressDone);
                } finally {
                    if (want > 0)
                        permits.release(want);
                }
            }));
        }
        awaitFuturesCancellable(futures, cancelled, engine != null ? engine.getRepoRoot() : null, err);
        return results;
    }

    private static void recordUnrunTask(PlanTask task, List<String> unrunModules) {
        if (unrunModules == null)
            return;
        String name = task.module != null ? task.module.getArtifactId()
                : (task.classes != null && !task.classes.isEmpty() ? task.classes.get(0) : "unknown");
        unrunModules.add(name);
    }

    private static void emitFailFastModulesSummary(List<String> unrunModules, boolean json,
                                                   PrintWriter out, RunLog log) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", false);
        m.put("partial", true);
        m.put("failFast", true);
        m.put("unrunModules", unrunModules);
        String line = json ? JsonOut.write(m)
                : "[nop-ib] fail-fast stopped early: skipped modules " + unrunModules;
        out.println(line);
        if (log != null)
            log.line(line);
    }

    static boolean allPlModulesWillRunMavenTest(IbEngine engine, IbModel model, String plModules) {
        if (plModules == null)
            return true;
        for (String raw : plModules.split(",")) {
            String id = raw.trim();
            if (id.startsWith(":"))
                id = id.substring(1);
            IbModule m = model.module(id);
            if (m == null || "true".equals(m.getSurefireSkipTests()))
                return false;
            if (m.getTestSourceDir() == null
                    || !Files.isDirectory(engine.getRepoRoot().resolve(m.getTestSourceDir())))
                return false;
        }
        return true;
    }

    static List<String> resolveChangedModules(IbModel model, List<String> changed) {
        Set<String> ids = new LinkedHashSet<>();
        for (String p : changed) {
            if (p == null)
                continue;
            String norm = p.replace('\\', '/');
            IbModule m = model.moduleForPath(norm);
            if (m != null)
                ids.add(m.getArtifactId());
        }
        return new ArrayList<>(ids);
    }

    private static List<String> allReactorModuleIds(IbModel model) {
        return model.getModules().stream().map(IbModule::getArtifactId).toList();
    }

    /**
     * DF-06 (CONC-01): awaits module-pool futures while propagating job
     * cancellation to every in-flight task and waiting (bounded) for them to
     * unwind before releasing the project lane.
     */
    private static boolean awaitFuturesCancellable(List<java.util.concurrent.Future<?>> futures,
                                                   java.util.concurrent.atomic.AtomicBoolean cancelled,
                                                   Path repoRoot, PrintWriter err) {
        boolean interrupted = false;
        for (var f : futures) {
            try {
                f.get();
            } catch (InterruptedException ie) {
                interrupted = true;
                cancelled.set(true);
                for (var other : futures)
                    other.cancel(true);
                if (repoRoot != null)
                    io.nop.ib.runtime.ProcessTracker.killAll(repoRoot);
                break;
            } catch (java.util.concurrent.CancellationException ignored) {
                // cancelled above
            } catch (Exception e) {
                err.println("module test failed: " + e);
                if (e.getCause() != null)
                    e.getCause().printStackTrace(err);
            }
        }
        if (interrupted) {
            // bounded drain so zombie module tasks finish unwinding before the lane starts the next job
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            for (var f : futures) {
                if (f.isDone())
                    continue;
                long remMs = Math.max(1L, java.util.concurrent.TimeUnit.NANOSECONDS
                        .toMillis(deadline - System.nanoTime()));
                try {
                    f.get(remMs, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    // best-effort bounded drain
                }
            }
            if (repoRoot != null)
                io.nop.ib.runtime.ProcessTracker.killAll(repoRoot);
            Thread.currentThread().interrupt();
        }
        return interrupted;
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
        return runModuleMaybeCached(engine, cache, force, module, classes, runner, json, out, err,
                workers, false);
    }

    static TestRun runModuleMaybeCached(IbEngine engine, TestCacheStore cache, boolean force,
                                        IbModule module, List<String> classes, String runner,
                                        boolean json, PrintWriter out, PrintWriter err,
                                        int workers, boolean failFast) {
        if (cache == null || force)
            return runModuleTests(engine, module, classes, runner, json, out, err, workers, failFast);
        String cacheKey = TestCacheStore.cacheKey(module.getArtifactId(), classes);
        String fp = cache.fingerprint(engine, module, classes);
        Map<String, Object> hit = cache.hit(cacheKey, fp);
        if (hit != null) {
            TestRun run = new TestRun(module.getArtifactId(), classes);
            run.kind = "cached-up-to-date";
            run.summary.add(new int[]{numOf(hit.get("tests")), numOf(hit.get("failed")),
                    numOf(hit.get("errors")), numOf(hit.get("skipped"))});
            run.warnings.add("cache hit (--cache): fingerprint unchanged since last GREEN run; "
                    + "use --force to re-execute");
            return run;
        }
        TestRun run = runModuleTests(engine, module, classes, runner, json, out, err, workers, failFast);
        if ("junit-fork".equals(run.kind)) {
            if (!run.partial && run.exitCode == Commands.EXIT_OK) {
                int t = 0, f = 0, e = 0, sk = 0;
                for (int[] s : run.summary) {
                    t += s[0];
                    f += s[1];
                    e += s[2];
                    sk += s[3];
                }
                // audit m9 (plan 2602): explicit fact instead of a warning-text substring probe
                boolean indexRecovered = run.indexRecovered;
                String recordFp = (fp != null && !indexRecovered)
                        ? fp : cache.fingerprint(engine, module, classes);
                cache.record(cacheKey, recordFp, 0, t, f, e, sk);
            } else {
                cache.record(cacheKey, fp, run.partial ? Commands.EXIT_FAILED : run.exitCode, 0, 0, 0, 0);
            }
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
        io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(256 * 1024); // IB-FIX-8: bounded, not an unbounded StringBuilder
        int code = fallback.delegate("-pl :" + module.getArtifactId()
                + " test-compile -q", mout, new io.nop.ib.util.BoundedTailBuffer(64 * 1024));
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
        return runModuleTests(engine, module, classes, runner, json, out, err, workerCount, false);
    }

    static TestRun runModuleTests(IbEngine engine, IbModule module, List<String> classes,
                                  String runner, boolean json, PrintWriter out, PrintWriter err,
                                  int workerCount, boolean failFast) {
        TestConfig cfg = TestConfig.load(engine, err);
        List<String> warnings = new ArrayList<>(cfg.warnings);
        workerCount = Math.min(workerCount, cfg.workerBudgetCap);
        // audit m9 (plan 2602): explicit fact instead of a warning-text probe
        boolean idxRecovered = false;
        if (!"junit".equals(runner))
            return runSurefire(engine, module, classes, json, out, err);
        if (!io.nop.ib.scope.ScopePlanner.hasStandardSourceRoots(module)) {
            TestRun run = runSurefire(engine, module, classes, json, out, err);
            run.kind = "surefire(custom-source-roots)";
            return run;
        }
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
                idxRecovered = true;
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
                    if (recovered != null) {
                        classes = recovered;
                        idxRecovered = true;
                    }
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
        List<String> resetters = cfg.resetters;
        java.util.function.Consumer<String> progress = line -> {
            synchronized (PROGRESS_LOG_LOCK) {
                out.println(line);
                out.flush();
            }
        };
        JUnitForkExecutor executor = new JUnitForkExecutor(engine.model()).resetters(resetters)
                .progress(progress);
        List<String> forkWarnings = new ArrayList<>();
        io.nop.ib.junit.JUnitWorkerPool pool;
        JUnitForkExecutor.ForkResult fork;
        if (cfg.useSingleFork) {
            List<String> allClasses = classes != null ? classes
                    : engine.index(module.getArtifactId()).testClasses().stream()
                            .map(io.nop.ib.index.ClassInfo::getClassName).collect(java.util.stream.Collectors.toList());
            fork = executeRerun(executor, module, cp, allClasses,
                    cfg.forkTimeoutMs / 1000, cfg.batchSize, forkWarnings);
            forkWarnings.add("single-fork mode: resident worker pool bypassed");
        } else try {
            pool = new io.nop.ib.junit.JUnitWorkerPool(
                    engine.model(), module, cp, resetters, workerCount,
                    cfg.workerMaxClasses, cfg.forkTimeoutMs, progress);
            fork = pool.run(classes, failFast);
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
        boolean perClassIsolation = cfg.workerMaxClasses == 1;
        boolean stoppedEarly = Boolean.TRUE.equals(fork.summary().get("partial"));
        if (stoppedEarly) {
            forkWarnings.add("fail-fast stopped early: differential rerun skipped (partial)");
        }
        if (!perClassIsolation && !stoppedEarly && fork.exitCode() == 1
                && hasTimedOut(fork.summary())) {
            forkWarnings.add("module differential rerun skipped: timed-out class(es) present"
                    + " (not rerunnable; worker results retained)");
        }
        if (shouldAttemptModuleRerun(fork, classes, perClassIsolation, stoppedEarly)) {
            long rerunCap = Long.getLong("nop.ib.moduleRerunTimeoutSeconds", 1800);
            if ("failed-only".equals(cfg.moduleRerunMode)
                    && failedClassesOf(fork.summary()) != null) {
                List<String> failedSubset = failedClassesOf(fork.summary());
                debug("rerun failed-only subset, classes="
                        + failedSubset.size() + " cap=" + rerunCap);
                long t0 = System.currentTimeMillis();
                JUnitForkExecutor.ForkResult subset = executor.execute(
                        module, cp, failedSubset, java.time.Duration.ofSeconds(rerunCap), "rerun");
                long subsetMs = System.currentTimeMillis() - t0;
                forkWarnings.add("failed-only rerun: subset=" + failedSubset.size()
                        + " classes, " + subsetMs + "ms, exit=" + subset.exitCode());
                if (subset.exitCode() != 0) {
                    forkWarnings.add("failed-only: subset reproduces failures -> genuine, full rerun skipped");
                    forkWarnings.addAll(subset.warnings());
                    Map<String, Object> mergedSummary = new LinkedHashMap<>(fork.summary());
                    if (subset.summary().get("forkLog") != null)
                        mergedSummary.put("forkLog", subset.summary().get("forkLog"));
                    fork = new JUnitForkExecutor.ForkResult(1, mergedSummary, fork.warnings());
                } else {
                    debug("rerun failed-only subset PASSED, executing full fresh fork (fail-safe)");
                    JUnitForkExecutor.ForkResult fresh = executeRerun(
                            executor, module, cp, classes, rerunCap, cfg.batchSize, forkWarnings);
                    forkWarnings.add("failed-only divergence probe: subset passed, full fork exit="
                            + fresh.exitCode());
                    forkWarnings.addAll(fresh.warnings());
                    fork = fresh;
                }
            } else {
            debug("rerun EXECUTING fresh full-module fork, cap=" + rerunCap);
            JUnitForkExecutor.ForkResult fresh = executeRerun(
                    executor, module, cp, classes, rerunCap, cfg.batchSize, forkWarnings);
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
        run.partial = Boolean.TRUE.equals(summary.get("partial"));
        run.failFast = Boolean.TRUE.equals(summary.get("failFast"));
        if (summary.get("quarantined") instanceof Map<?, ?> qm && !qm.isEmpty()) {
            // plan 2698 (WI-IB1): skip-not-fail quarantine facts surface in JSON
            for (Map.Entry<?, ?> en : qm.entrySet())
                run.quarantined.put(String.valueOf(en.getKey()), en.getValue());
            run.quarantinedCount = qm.size();
            run.warnings.add("quarantined " + qm.size() + " test class(es) "
                    + "(hard-watchdog-kill history; skipped, not failed)");
        }
        if (summary.get("unrunClasses") instanceof Iterable<?> iter) {
            for (Object o : iter)
                run.unrunClasses.add(String.valueOf(o));
        }
        if (summary.get("forkLog") != null)
            run.forkLog = String.valueOf(summary.get("forkLog"));
        appendFailedEntries(run, summary);
        if (fork.exitCode() == 2 && !summary.isEmpty()) {
            // missing classes: one test-compile retry via Maven, then re-execute ONLY missingClasses
            io.nop.ib.compile.MavenFallback fallback =
                    new io.nop.ib.compile.MavenFallback(engine.getRepoRoot());
            io.nop.ib.util.BoundedTailBuffer mout = new io.nop.ib.util.BoundedTailBuffer(256 * 1024); // IB-FIX-8: bounded, not an unbounded StringBuilder
            // plan 2601 Phase 4 (Wave7 E1 follow-up): snapshot test-classes BEFORE
            // the Maven test-compile so the retry can prove nothing but the missing
            // classes' bytecode changed — the gate for re-executing only the missing
            // classes instead of the whole module (fail-safe: any other change falls
            // back to the full-list retry below).
            Map<String, String> testClassesBefore = snapshotTestClassHashes(engine.getRepoRoot(), module);
            int code = fallback.delegate("-pl :" + module.getArtifactId() + " test-compile -q",
                    mout, new io.nop.ib.util.BoundedTailBuffer(64 * 1024));
            if (code == 0) {
                List<String> missing = missingClassesOf(summary);
                boolean partialRetry = classes != null && missing != null && !missing.isEmpty()
                        && missing.size() < classes.size()
                        && testClassesChangedOnlyFor(engine.getRepoRoot(), module, testClassesBefore, missing);
                List<String> retryTargets = partialRetry ? missing : (classes == null ? List.of() : classes);
                fork = executor.execute(module, cp, retryTargets);
                Map<String, Object> s2 = fork.summary();
                if (fork.exitCode() == -3 || s2.isEmpty()) {
                    TestRun fb = runSurefire(engine, module, classes, json, out, err);
                    fb.kind = "surefire(missing-class-retry-unusable)";
                    fb.warnings.addAll(warnings);
                    return fb;
                }
                if (partialRetry) {
                    warnings.add("missing-class partial retry: re-executed only " + missing.size()
                            + " missing class(es); " + tests + " tests reused from the first fork");
                }
                mergeExit2Retry(run, tests, failed, skipped, partialRetry, fork, warnings);
                return run;
            }
            run.warnings.addAll(warnings);
            run.warnings.add("missing-class Maven test-compile retry failed (exit " + code + ")");
            run.exitCode = Commands.EXIT_FAILED;
            return run;
        }
        run.exitCode = fork.exitCode() == 0 && !run.partial ? Commands.EXIT_OK : Commands.EXIT_FAILED;
        run.indexRecovered = idxRecovered;
        return run;
    }

    /** missing classes from a fork summary, or null when the summary carries none. */
    static List<String> missingClassesOf(Map<String, Object> summary) {
        Object raw = summary.get("missingClasses");
        if (!(raw instanceof Iterable<?> iter))
            return null;
        List<String> out = new ArrayList<>();
        for (Object o : iter) {
            String s = String.valueOf(o).trim();
            if (!s.isEmpty())
                out.add(s);
        }
        return out.isEmpty() ? null : out;
    }

    static void appendFailedEntries(TestRun run, Map<String, Object> summary) {
        Object failedList = summary.get("failed");
        if (!(failedList instanceof Iterable<?> iter))
            return;
        StringBuilder sb = new StringBuilder(run.output == null ? "" : run.output);
        for (Object o : iter) {
            sb.append(o).append('\n');
            if (o instanceof Map<?, ?> m) {
                Map<String, String> entry = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet())
                    entry.put(String.valueOf(e.getKey()), e.getValue() == null ? "" : String.valueOf(e.getValue()));
                run.failedEntries.add(entry);
            }
        }
        run.output = sb.toString();
    }

    static void mergeExit2Retry(TestRun run, int prevTests, int prevFailed, int prevSkipped,
                                boolean partialRetry, JUnitForkExecutor.ForkResult retryFork,
                                List<String> extraWarnings) {
        Map<String, Object> s2 = retryFork.summary();
        int t2 = numOf(s2.get("tests"));
        int f2 = numOf(s2.get("failures"));
        int sk2 = numOf(s2.get("skipped"));
        int totalT = partialRetry ? prevTests + t2 : t2;
        int totalF = partialRetry ? prevFailed + f2 : f2;
        int totalSk = partialRetry ? prevSkipped + sk2 : sk2;
        run.summary.clear();
        run.summary.add(new int[]{totalT, totalF, 0, totalSk});
        if (!partialRetry) {
            run.failedEntries.clear();
            run.output = "";
        }
        appendFailedEntries(run, s2);
        if (s2.get("forkLog") != null)
            run.forkLog = String.valueOf(s2.get("forkLog"));
        if (extraWarnings != null)
            run.warnings.addAll(extraWarnings);
        if (retryFork.exitCode() == 2) {
            run.warnings.add("missing classes persist after Maven test-compile retry: "
                    + (s2.get("missingClasses") != null ? s2.get("missingClasses") : "unknown"));
            run.exitCode = Commands.EXIT_FAILED;
            return;
        }
        run.exitCode = (retryFork.exitCode() == 0 && totalF == 0 && totalT > 0)
                ? Commands.EXIT_OK : Commands.EXIT_FAILED;
    }

    private static int numOf(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    /**
     * plan 2601 Phase 4: relative path → content hash for every {@code .class}
     * file under the module's test output dir; {@code null} when the module has
     * no test output dir OR the walk fails — either way the gate cannot prove
     * locality and the caller falls back to the full-list retry.
     *
     * <p>audit IB-A-004 (plan 2602): module output dirs are repo-relative, so the
     * caller MUST pass the repo root — the service process cwd is not the project
     * root, and resolving against it silently degraded the gate to the full-list
     * retry (or worse, hashed an unrelated same-named directory under cwd). The
     * single-arg overload keeps the pre-2602 contract for tests whose modules
     * carry absolute output dirs.
     */
    static Map<String, String> snapshotTestClassHashes(IbModule module) {
        return snapshotTestClassHashes(null, module);
    }

    static Map<String, String> snapshotTestClassHashes(Path repoRoot, IbModule module) {
        String dir = module.getTestOutputDir();
        if (dir == null) {
            return null;
        }
        Path root = resolveAgainstRepoRoot(repoRoot, dir);
        if (!Files.isDirectory(root)) {
            return null;
        }
        Map<String, String> hashes = new LinkedHashMap<>();
        if (!collectClassHashes(root, "test:", hashes)) {
            return null;
        }
        // plan 2601 closure-audit: the Maven test-compile retry also rebuilds MAIN
        // classes (target/classes) — a changed main class would stale the first
        // fork's results just like a changed test class, so the gate must cover it
        String mainDir = module.getOutputDir();
        if (mainDir != null) {
            Path mainRoot = resolveAgainstRepoRoot(repoRoot, mainDir);
            if (Files.isDirectory(mainRoot) && !collectClassHashes(mainRoot, "main:", hashes)) {
                return null;
            }
        }
        return hashes;
    }

    private static Path resolveAgainstRepoRoot(Path repoRoot, String dir) {
        Path p = Path.of(dir);
        return p.isAbsolute() || repoRoot == null ? p : repoRoot.resolve(p);
    }

    private static boolean collectClassHashes(Path root, String prefix, Map<String, String> hashes) {
        try (var stream = Files.walk(root)) {
            for (Path p : stream.toList()) {
                if (!p.toString().endsWith(".class")) {
                    continue;
                }
                // normalize separators so Windows backslash paths compare equal
                // to the gate's allowed-set keys
                hashes.put(prefix + root.relativize(p).toString().replace('\\', '/'),
                        io.nop.ib.util.FastHash.hexOf(p));
            }
        } catch (IOException e) {
            return false;
        }
        return true;
    }

    /**
     * plan 2601 Phase 4 gate: true iff the Maven test-compile changed ONLY class
     * files belonging to the missing classes ({@code Name.class} and
     * {@code Name$*.class}). Any other change (deletion included) means the
     * already-executed first-fork results may be stale → the caller must fall
     * back to the full-list retry. {@code before == null} (no snapshot) ⇒ false.
     */
    static boolean testClassesChangedOnlyFor(IbModule module, Map<String, String> before,
                                             List<String> missing) {
        return testClassesChangedOnlyFor(null, module, before, missing);
    }

    static boolean testClassesChangedOnlyFor(Path repoRoot, IbModule module, Map<String, String> before,
                                             List<String> missing) {
        if (before == null || missing == null || missing.isEmpty()) {
            return false;
        }
        Map<String, String> after = snapshotTestClassHashes(repoRoot, module);
        if (after == null) {
            return false;
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (String cls : missing) {
            String file = "test:" + cls.replace('.', '/') + ".class";
            allowed.add(file);
            allowed.add(file.substring(0, file.length() - ".class".length()) + "$");
        }
        for (Map.Entry<String, String> e : after.entrySet()) {
            String key = e.getKey();
            boolean changed = !e.getValue().equals(before.get(key));
            if (!changed) {
                continue;
            }
            // any MAIN class change disqualifies: the first fork's results are stale
            if (key.startsWith("main:")) {
                return false;
            }
            boolean isMissingClassFile = allowed.contains(key)
                    || allowed.stream().anyMatch(p -> p.endsWith("$") && key.startsWith(p));
            if (!isMissingClassFile) {
                return false;
            }
        }
        // deletions also disqualify: removed bytecode means the compile touched
        // an already-executed class
        for (String key : before.keySet()) {
            if (!after.containsKey(key)
                    && (key.startsWith("main:")
                        || (!allowed.contains(key)
                            && allowed.stream().noneMatch(p -> p.endsWith("$") && key.startsWith(p))))) {
                return false;
            }
        }
        return true;
    }

    /**
     * plan 2601 Phase 4: merges the first fork's already-executed summary with the
     * retry fork's missing-class summary — counts add, the raw failure entries
     * (stackTrace intact) concatenate in fork order. Pure and side-effect free so
     * the merge semantics are directly pinnable.
     */
    static Map<String, Object> mergedRetrySummary(Map<String, Object> first, Map<String, Object> second) {
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.put("tests", numOf(first.get("tests")) + numOf(second.get("tests")));
        merged.put("failures", numOf(first.get("failures")) + numOf(second.get("failures")));
        merged.put("skipped", numOf(first.get("skipped")) + numOf(second.get("skipped")));
        List<Object> failed = new ArrayList<>();
        appendRawFailures(first, failed);
        appendRawFailures(second, failed);
        merged.put("failed", failed);
        return merged;
    }

    private static void appendRawFailures(Map<String, Object> summary, List<Object> out) {
        if (summary.get("failed") instanceof Iterable<?> iter) {
            for (Object o : iter) {
                out.add(o);
            }
        }
    }

    /** appends raw failure entries (maps with stackTrace intact) to {@code sb}. */
    private static void collectRawFailures(Map<String, Object> summary, StringBuilder sb) {
        if (summary.get("failed") instanceof Iterable<?> iter) {
            for (Object o : iter) {
                sb.append(o).append('\n');
            }
        }
    }

    /** failed classes from a worker summary ("failed" entries carry class=), or null when absent. */
    /**
     * A module-level differential rerun is only meaningful when it can finish:
     * a class killed by the per-class watchdog would burn the whole rerun cap
     * again (1800s default) and fail the same way. Timed-out classes are not
     * rerunnable; the worker results stay authoritative (fail-safe).
     */
    static boolean shouldAttemptModuleRerun(JUnitForkExecutor.ForkResult fork, List<String> classes,
                                            boolean perClassIsolation, boolean stoppedEarly) {
        if (perClassIsolation || stoppedEarly || classes == null || classes.isEmpty())
            return false;
        if (fork.exitCode() != 1)
            return false;
        return !hasTimedOut(fork.summary());
    }

    /** True when the run carries a watchdog timeout (summary flag or failed detail). */
    static boolean hasTimedOut(Map<String, Object> summary) {
        if (Boolean.TRUE.equals(summary.get("timedOut")))
            return true;
        Object failed = summary.get("failed");
        if (failed instanceof Iterable<?> iter) {
            for (Object o : iter) {
                if (o instanceof Map<?, ?> m) {
                    Object v = m.get("timedOut");
                    if (Boolean.TRUE.equals(v) || "true".equals(String.valueOf(v)))
                        return true;
                }
            }
        }
        return false;
    }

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

    static JUnitForkExecutor.ForkResult executeRerun(JUnitForkExecutor executor,
                                                     IbModule module,
                                                     ClasspathMaterializer.Materialized cp,
                                                     List<String> classes,
                                                     long rerunCap,
                                                     int batch,
                                                     List<String> warnings) {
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
        return SurefireBridge.mergeBatches(batches);
    }

    static JUnitForkExecutor.ForkResult mergeBatches(List<JUnitForkExecutor.ForkResult> batches) {
        return SurefireBridge.mergeBatches(batches);
    }

    static boolean batchCoversCompileModules(IbModel model, PlanResult plan, java.util.Set<String> widened) {
        return SurefireBridge.batchCoversCompileModules(model, plan, widened);
    }

    static String artifactOfGa(String ga) {
        return SurefireBridge.artifactOfGa(ga);
    }

    static void fillPreBatched(IbEngine engine, IbModel model, List<String> candidateModules,
                               Map<String, TestRun> preBatched, boolean json, PrintWriter out, RunLog log) {
        SurefireBridge.fillPreBatched(engine, model, candidateModules, preBatched, json, out, log);
    }

    static TestRun runMavenModuleTest(IbEngine engine, IbModule module, boolean json,
                                      PrintWriter out, PrintWriter err) {
        return SurefireBridge.runMavenModuleTest(engine, module, json, out, err);
    }

    static String surefireFallbackArgs(IbModule module, List<String> testClasses) {
        return SurefireReportParser.surefireFallbackArgs(module, testClasses, null);
    }

    static String surefireFallbackArgs(IbModule module, List<String> testClasses, Path includesFile) {
        return SurefireReportParser.surefireFallbackArgs(module, testClasses, includesFile);
    }

    static TestRun runSurefire(IbEngine engine, IbModule module, List<String> testClasses,
                               boolean json, PrintWriter out, PrintWriter err) {
        return SurefireBridge.runSurefire(engine, module, testClasses, json, out, err);
    }

    static void recordLastFailed(IbEngine engine, String moduleId, TestRun run) {
        RerunFailedStore.recordLastFailed(engine, moduleId, run);
    }

    static Map<String, List<String>> readLastFailed(IbEngine engine) {
        return RerunFailedStore.readLastFailed(engine);
    }

    static List<int[]> extractSummaries(String output) {
        return SurefireReportParser.extractSummaries(output);
    }

    static int[] surefireReportsSummary(IbModel model, List<String> moduleIds) {
        return SurefireReportParser.surefireReportsSummary(model, moduleIds);
    }

    private static void emitPlanSurface(PlanResult plan, boolean json, PrintWriter out, RunLog log) {
        TestReporter.emitPlanSurface(plan, json, out, log);
    }

    private static void report(IbEngine engine, TestRun run, boolean json, PrintWriter out, RunLog log) {
        TestReporter.report(run, json, out, log);
    }

    static final class TestRun {
        final String module;
        final List<String> selectedClasses;
        String kind = "surefire";
        int exitCode = Commands.EXIT_OK;
        List<int[]> summary = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final List<Map<String, String>> failedEntries = new ArrayList<>();
        final List<String> unrunClasses = new ArrayList<>();
        String forkLog;
        boolean partial;
        boolean failFast;
        // audit m9 (plan 2602): explicit fact replacing the fragile warning-text probe
        boolean indexRecovered;
        String output = "";
        long durationMs;
        // plan 2698 (WI-IB1): quarantined classes skipped this run — surfaced in
        // the response JSON as `quarantined` {class: evidence} + quarantinedCount
        final Map<String, Object> quarantined = new LinkedHashMap<>();
        int quarantinedCount;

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
