package io.nop.ib.junit;

import io.nop.ib.NopIbException;
import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Persistent test worker JVMs (design 06 WR-D1/WR-D4): W long-lived forks pull
 * classes from the parent; between classes the generic reset layer (System
 * properties snapshot) and the configured resetters (reflection contract) run
 * inside the worker. Zero-fake-green guards: differential rerun in a fresh fork
 * for failed classes, worker retirement on reset-hook failure or after
 * maxClasses, reuse pay-off guard (degrade when reset cost exceeds fork startup).
 */
public final class JUnitWorkerPool {
    private final IbModel model;
    private final IbModule module;
    private final ClasspathMaterializer.Materialized classpath;
    private final List<String> resetters;
    private final int workers;
    private final int maxClassesPerWorker;
    /** per-job watchdog window; project-configurable so loaded hosts do not lose workers */
    private final long forkTimeoutMs;
    /** Streaming per-class start/end/failure lines (already formatted, `[nop-ib]` prefixed). */
    private final java.util.function.Consumer<String> progress;
    private final List<String> warnings = java.util.Collections.synchronizedList(new ArrayList<>());
    private volatile List<String> cmdPrefix;
    private final java.util.concurrent.atomic.AtomicBoolean closed =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.Set<Worker> created =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    /** plan 2698 (WI-IB1): per-class hard-kill quarantine state (.nop-ib/test-quarantine.json) */
    private final QuarantineStore quarantine;
    /** plan 2698 (WI-IB1): adaptive per-class watchdog budget (.nop-ib/test-fork-budget.json) */
    private final ForkBudgetStore budgets;

    public JUnitWorkerPool(IbModel model, IbModule module,
                           ClasspathMaterializer.Materialized classpath,
                           List<String> resetters, int workers, int maxClassesPerWorker,
                           long forkTimeoutMs) {
        this(model, module, classpath, resetters, workers, maxClassesPerWorker,
                forkTimeoutMs, null);
    }

    public JUnitWorkerPool(IbModel model, IbModule module,
                           ClasspathMaterializer.Materialized classpath,
                           List<String> resetters, int workers, int maxClassesPerWorker,
                           long forkTimeoutMs,
                           java.util.function.Consumer<String> progress) {
        this(model, module, classpath, resetters, workers, maxClassesPerWorker,
                forkTimeoutMs, progress,
                QuarantineStore.load(Path.of(model.getRepoRoot())),
                ForkBudgetStore.load(Path.of(model.getRepoRoot())));
    }

    /** Test seam: explicit store instances (shared pre-seeded state). */
    public JUnitWorkerPool(IbModel model, IbModule module,
                           ClasspathMaterializer.Materialized classpath,
                           List<String> resetters, int workers, int maxClassesPerWorker,
                           long forkTimeoutMs,
                           java.util.function.Consumer<String> progress,
                           QuarantineStore quarantine, ForkBudgetStore budgets) {
        this.model = model;
        this.module = module;
        this.classpath = classpath;
        this.resetters = resetters == null ? List.of() : resetters;
        this.workers = Math.max(1, workers);
        this.maxClassesPerWorker = Math.max(1, maxClassesPerWorker);
        this.forkTimeoutMs = forkTimeoutMs > 0 ? forkTimeoutMs : 300_000;
        this.progress = progress != null ? progress : line -> { };
        this.quarantine = quarantine != null ? quarantine
                : QuarantineStore.load(Path.of(model.getRepoRoot()));
        this.budgets = budgets != null ? budgets
                : ForkBudgetStore.load(Path.of(model.getRepoRoot()));
    }

    /** Emit one structured progress event through the shared renderer. */
    private void emit(java.util.Map<String, Object> event) {
        for (String line : renderEvent(module.getArtifactId(), event))
            progress.accept(line);
    }

    /**
     * Formats one test progress event as stable single-line job-log records.
     * Every line starts with {@code [nop-ib]} so the service's NDJSON payload
     * parser ignores it while the job log still receives it live (liveness).
     */
    static java.util.List<String> renderEvent(String module, java.util.Map<String, Object> ev) {
        String tag = "[nop-ib] [" + module + "] ";
        String kind = String.valueOf(ev.get("event"));
        String cls = String.valueOf(ev.getOrDefault("class", ""));
        if ("class-start".equals(kind))
            return java.util.List.of(tag + "RUN   " + cls);
        if ("failure".equals(kind)) {
            java.util.List<String> out = new ArrayList<>();
            String type = String.valueOf(ev.getOrDefault("type", ""));
            String msg = String.valueOf(ev.getOrDefault("message", ""));
            String method = String.valueOf(ev.getOrDefault("method", ""));
            String head = tag + "ERROR " + cls + (method.isBlank() ? "" : "." + method)
                    + " " + type + (msg.isBlank() ? "" : ": " + firstLine(msg));
            out.add(head);
            Object st = ev.get("stackTrace");
            if (st != null) {
                for (String l : String.valueOf(st).split("\r?\n")) {
                    if (!l.isBlank())
                        out.add(tag + "  " + l);
                }
            }
            return out;
        }
        if ("class-end".equals(kind)) {
            boolean timedOut = Boolean.TRUE.equals(ev.get("timedOut"));
            boolean failed = timedOut || numOf(ev.get("failures")) > 0;
            boolean missing = Boolean.TRUE.equals(ev.get("missing"));
            boolean excluded = Boolean.TRUE.equals(ev.get("excluded"));
            String status = timedOut ? "TIMEOUT" : failed ? "FAIL " : missing ? "MISS " : excluded ? "SKIP " : "PASS ";
            StringBuilder sb = new StringBuilder(tag).append(status).append(' ').append(cls)
                    .append(" (tests=").append(numOf(ev.get("tests")))
                    .append(", failures=").append(numOf(ev.get("failures")))
                    .append(", skipped=").append(numOf(ev.get("skipped")))
                    .append(", ").append(numOf(ev.get("timeMs"))).append("ms)");
            return java.util.List.of(sb.toString());
        }
        return java.util.List.of();
    }

    private static String firstLine(String s) {
        int n = s.indexOf('\n');
        return n >= 0 ? s.substring(0, n) : s;
    }

    /**
     * Per-class watchdog budget: clamp(maxObserved × safetyFactor,
     * pool/per-module floor, maxForkTimeout ceiling). No history → the flat
     * {@code forkTimeoutMs} floor (byte-identical to today).
     */
    private long budgetMsFor(String cls) {
        return budgets.budgetFor(module.getArtifactId(), cls, forkTimeoutMs,
                io.nop.ib.runtime.IbTimeouts.maxForkTimeoutSeconds() * 1000L);
    }

    /**
     * The +30s protocol-poll slack rides on the same per-class budget (not on
     * the flat pool timeout) — pinned by unit test (plan 2698 §3.2).
     */
    static long protocolDeadlineMs(long budgetMs) {
        return budgetMs + 30_000L;
    }

    /**
     * plan 2699 D4 (appr-1c/d): heap guard over the POST-TOKENIZATION cmd —
     * any token already starting with {@code -Xmx} (literal argLine or a
     * resolved ${...} token) wins; otherwise append the conservative default
     * from {@code nop.ib.forkMaxHeap} (1g). Heap-only: caps the fork's Java
     * heap, not RSS.
     */
    public static java.util.List<String> appendMaxHeapIfAbsent(java.util.List<String> cmd) {
        boolean hasXmx = false;
        for (String token : cmd) {
            if (token.startsWith("-Xmx")) {
                hasXmx = true;
                break;
            }
        }
        if (hasXmx)
            return new java.util.ArrayList<>(cmd);
        java.util.List<String> out = new java.util.ArrayList<>(cmd);
        out.add("-Xmx" + System.getProperty("nop.ib.forkMaxHeap", "1g"));
        return out;
    }

    /** plan 2699 D5/T5e: watchdog message carries the ACTUAL adaptive budget. */
    static String watchdogTimeoutMessage(long budgetMs, String cls) {
        return "worker watchdog timeout after " + budgetMs + "ms on " + cls;
    }

    public JUnitForkExecutor.ForkResult run(List<String> classes) {
        return run(classes, false);
    }

    public JUnitForkExecutor.ForkResult run(List<String> classes, boolean failFast) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("tests", 0);
        summary.put("failures", 0);
        summary.put("skipped", 0);
        List<Map<String, String>> failedDetails = new ArrayList<>();
        List<String> pollution = new ArrayList<>();
        if (classes.isEmpty())
            return new JUnitForkExecutor.ForkResult(0, summary, warnings);
        // G-C tail defect: nested helper classes with no test methods used to be
        // dispatched here (index-level testClasses() over-inclusion) and could
        // crash workers, stalling the sweep for a full watchdog period each.
        // Filtering now happens in the unit index (test marker + superclass chain).

        // Pre-compute command prefix once on the caller thread before parallel pre-spawn (DF-15).
        cmdPrefix();
        java.util.concurrent.BlockingQueue<Worker> idle = new LinkedBlockingQueue<>();
        // pre-spawn the pool in parallel: tasks submit faster than workers spawn,
        // so on-demand spawning degenerated into per-class cold JVMs (no reuse)
        int eager = Math.min(workers, classes.size());
        java.util.concurrent.ExecutorService spawner =
                java.util.concurrent.Executors.newFixedThreadPool(eager, r -> {
                    Thread t = new Thread(r, "nop-ib-worker-spawn");
                    t.setDaemon(true);
                    return t;
                });
        java.util.List<java.util.concurrent.Future<?>> spawnJobs = new ArrayList<>();
        long spawnT0 = System.currentTimeMillis();
        for (int i = 0; i < eager; i++) {
            spawnJobs.add(spawner.submit(() -> {
                try {
                    idle.put(spawn());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        for (var j : spawnJobs) {
            try {
                j.get();
            } catch (Exception e) {
                // full stack into the warning: a message-only record loses the
                // failure point (OpenPDF-html spawn NPE was undiagnosable)
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                warnings.add("worker pre-spawn failed: " + sw);
            }
        }
        spawner.shutdown();
        long startupMs = System.currentTimeMillis() - spawnT0;
        long startupThreshold = Math.max(400, startupMs);
        long totalResetMs = 0;
        int resetSamples = 0;
        boolean[] degrade = new boolean[]{false};
        java.util.concurrent.atomic.AtomicBoolean anyTimeout =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        Map<String, Map<String, Object>> results = new LinkedHashMap<>();
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(workers, r -> {
                    Thread t = new Thread(r, "nop-ib-worker-dispatch");
                    t.setDaemon(true);
                    return t;
                });
        java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        Object lock = new Object();
        java.util.concurrent.atomic.AtomicReference<Throwable> firstError =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean stopEarly =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        List<String> unrunClasses = java.util.Collections.synchronizedList(new ArrayList<>());
        // plan 2698: classes skipped because they are quarantined (skip-not-fail)
        List<String> skippedQuarantined =
                java.util.Collections.synchronizedList(new ArrayList<>());

        for (String cls : classes) {
            futures.add(pool.submit(() -> {
                if (firstError.get() != null)
                    return;
                if (failFast && stopEarly.get()) {
                    unrunClasses.add(cls);
                    return;
                }
                long t0 = System.currentTimeMillis();
                if (quarantine.shouldSkip(cls)) {
                    // plan 2698 (WI-IB1): quarantine is skip-not-fail — these
                    // classes are green under plain Maven, so a false red is
                    // worse than a recorded skip. One visible WARN line per run
                    // (correction C-6).
                    Map<String, Object> skipped = new LinkedHashMap<>();
                    skipped.put("tests", 0);
                    skipped.put("failures", 0);
                    skipped.put("skipped", 1);
                    skipped.put("timeMs", 0);
                    skipped.put("quarantined", true);
                    // explicit facts: a quarantined skip is neither missing
                    // (exit-2 retry gate) nor tag-excluded
                    skipped.put("missing", false);
                    skipped.put("excluded", false);
                    emit(java.util.Map.of("event", "class-start", "class", cls));
                    emitOutcome(cls, skipped, false);
                    synchronized (lock) {
                        results.put(cls, skipped);
                    }
                    skippedQuarantined.add(cls);
                    warnings.add("WARN: quarantined test class skipped (hard-watchdog-kill "
                            + "history; reset by deleting " + QuarantineStore.STATE_FILE
                            + " or NOP_IB_QUARANTINE=off): " + cls);
                    return;
                }
                // Surefire-like live progress: one RUN line before the class starts;
                // PASS/FAIL/TIMEOUT closes it; failures print their own detail lines.
                emit(java.util.Map.of("event", "class-start", "class", cls));
                // one self-heal retry on a fresh worker: transient spawn/EOF failures
                // under concurrent JVM startup storms must not abort the module
                for (int attempt = 0; attempt < 2; attempt++) {
                    if (failFast && stopEarly.get()) {
                        unrunClasses.add(cls);
                        return;
                    }
                    Worker w = null;
                    try {
                        w = idle.poll(5, TimeUnit.SECONDS);
                        if (w == null || w.dead) {
                            if (w != null)
                                w.kill();
                            w = spawn();
                        }
                        Map<String, Object> r = w.runClass(cls, budgetMsFor(cls));
                        w.classesRun++;
                        long wall = timeOf(r);
                        if (wall > 0 && numOf(r.get("failures")) == 0
                                && !Boolean.TRUE.equals(r.get("missing"))) {
                            // plan 2698: success observations feed the adaptive
                            // budget; a green completion resets the kill counter
                            // (never an active quarantine — the store keeps it)
                            budgets.recordSuccess(module.getArtifactId(), cls, wall);
                            quarantine.recordSuccess(cls);
                        }
                        boolean resetFailed = Boolean.TRUE.equals(r.get("resetFailed"));
                        if (resetFailed) {
                            // design 06 §六.2 (wave6 audit F1): a class that ran in a
                            // worker whose reset hook failed cannot be trusted green —
                            // the worker's statics are polluted by the previous class.
                            // Differential rerun in a fresh single-class fork is
                            // authoritative; an unusable fresh fork (-3) counts as
                            // failure (zero-fake-green, fail-safe direction).
                            JUnitForkExecutor.ForkResult fresh = differentialRerunExecutor()
                                    .execute(module, classpath, List.of(cls),
                                            // correction C-7: the authoritative fresh-fork
                                            // rerun rides the SAME per-class budget
                                            java.time.Duration.ofMillis(budgetMsFor(cls)),
                                            "rerun");
                            if (fresh.exitCode() == -3) {
                                Map<String, Object> fr = new LinkedHashMap<>(r);
                                fr.put("failures", Math.max(1, numOf(fr.get("failures"))));
                                Object failed = fr.get("failed");
                                if (failed == null || (failed instanceof List<?> l && l.isEmpty())) {
                                    Map<String, String> d = new LinkedHashMap<>();
                                    d.put("class", cls);
                                    d.put("method", "differential-rerun");
                                    d.put("type", "io.nop.ib.ResetHookRerunUnavailable");
                                    d.put("message", "fresh fork unusable: "
                                            + String.join("; ", fresh.warnings()));
                                    fr.put("failed", List.of(d));
                                }
                                r = fr;
                            } else {
                                r = new LinkedHashMap<>(fresh.summary());
                            }
                            warnings.add("reset hook failed for " + cls
                                    + ": differential rerun in fresh fork is authoritative");
                        }
                        boolean retire = resetFailed
                                || w.classesRun >= maxClassesPerWorker;
                        synchronized (lock) {
                            if (Boolean.TRUE.equals(r.get("resetFailed")))
                                pollution.add(cls);
                            if (r.get("resetMs") instanceof Number n && n.longValue() > startupThreshold)
                                degrade[0] = true;
                            results.put(cls, r);
                            if (failFast && numOf(r.get("failures")) > 0)
                                stopEarly.set(true);
                            if (Boolean.getBoolean("nop.ib.debugPerClass"))
                                System.err.println("nop-ib debug: class " + cls
                                        + " tests=" + r.get("tests") + " failures="
                                        + r.get("failures") + " skipped=" + r.get("skipped")
                                        + " full=" + r);
                        }
                        emitOutcome(cls, r, false);
                        if (retire)
                            w.kill();
                        else
                            idle.put(w);
                        return;
                    } catch (Throwable t) {
                        if (w != null)
                            w.kill();
                        boolean retryable = !(t instanceof WorkerAbortException)
                                || ((WorkerAbortException) t).retryable;
                        if (attempt == 1 || !retryable) {
                            boolean timeout = t instanceof WorkerTimeoutException;
                            if (timeout)
                                anyTimeout.set(true);
                            if (timeout) {
                                // plan 2698: only the confirmed watchdog
                                // (WorkerTimeoutException) path counts a kill;
                                // the dump (kill #1 of a window) was captured
                                // pre-kill in the watchdog task
                                quarantine.recordKill(cls,
                                        System.currentTimeMillis() - t0,
                                        w != null ? w.pendingDump : null);
                            }
                            warnings.add("class " + cls
                                    + (timeout ? " timed out (watchdog, not retried)"
                                    : retryable ? " failed twice (worker path)"
                                    : " aborted (not retried)")
                                    + ": " + t);
                            // DF-15 (AR-13): isolate single-class worker failures instead of
                            // aborting the entire module's remaining classes via firstError.
                            Map<String, Object> failSummary = new LinkedHashMap<>();
                            failSummary.put("tests", 0);
                            failSummary.put("failures", 1);
                            failSummary.put("skipped", 0);
                            if (timeout)
                                failSummary.put("timedOut", true);
                            Map<String, String> detail = new LinkedHashMap<>();
                            detail.put("class", cls);
                            detail.put("method", timeout ? "worker-timeout" : "worker-execution");
                            detail.put("type", t.getClass().getName());
                            detail.put("message", String.valueOf(t));
                            if (timeout)
                                detail.put("timedOut", "true");
                            failSummary.put("failed", List.of(detail));
                            synchronized (lock) {
                                results.put(cls, failSummary);
                            }
                            emitOutcome(cls, failSummary, timeout);
                            if (failFast)
                                stopEarly.set(true);
                            if (!retryable)
                                return;
                        }
                    }
                }
            }));
        }
        for (var f : futures) {
            try {
                f.get();
            } catch (InterruptedException ie) {
                closed.set(true);
                for (var other : futures)
                    other.cancel(true);
                Thread.currentThread().interrupt();
                firstError.compareAndSet(null, ie);
                break;
            } catch (Exception e) {
                firstError.compareAndSet(null, e);
            }
        }
        closed.set(true);
        pool.shutdownNow();
        // leak-proof: kill EVERY spawned worker (idle + in-flight + crash-quiet)
        for (Worker w : new ArrayList<>(created))
            w.kill();
        // BOUNDED convergence wait: a module-level differential rerun immediately
        // follows, in a fresh fork whose in-test embedded servers (Syncope ZK
        // TestingServer binds 2181) must not race a dying worker still holding
        // the port. Bounded per process so a wedged worker cannot stall teardown.
        for (Worker w : created) {
            // a spawn-failed worker registered itself via the instance
            // initializer but has no process — its NopIbException already
            // carries the diagnostics (stderr tail); waitFor would NPE here and
            // MASK that error (packaged-jar acceptance run, wave 11)
            if (w.process == null)
                continue;
            try {
                w.process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        if (firstError.get() != null) {
            warnings.add("worker pool aborted: " + firstError.get());
            summary.put("poolAborted", true);
            return new JUnitForkExecutor.ForkResult(1, summary, warnings);
        }

        int tests = 0, failures = 0, skipped = 0;
        List<Map<String, String>> failed = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        List<Object[]> slowAll = new ArrayList<>();
        List<String> slowNames = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : results.entrySet()) {
            Map<String, Object> r = e.getValue();
            slowNames.add(e.getKey());
            tests += numOf(r.get("tests"));
            failures += numOf(r.get("failures"));
            skipped += numOf(r.get("skipped"));
            if (r.get("resetMs") instanceof Number n) {
                totalResetMs += n.longValue();
                resetSamples++;
            }
            // audit IB-A-003: the runner document now carries explicit found/missing/
            // excluded facts; tests==0 alone conflated tag-excluded classes with
            // genuinely missing ones (which masked them from the parent's exit-2
            // retry gate). Documents from older runner binaries without the field
            // keep the legacy proxy, excluding classes that carry failures.
            if (r.containsKey("missing")) {
                if (Boolean.TRUE.equals(r.get("missing")))
                    missing.add(e.getKey());
                if (Boolean.TRUE.equals(r.get("excluded")))
                    excluded.add(e.getKey());
            } else if (numOf(r.get("tests")) == 0 && numOf(r.get("failures")) == 0) {
                missing.add(e.getKey());
            }
            if (r.get("failed") instanceof Iterable<?> iter) {
                for (Object o : iter) {
                    if (o instanceof Map<?, ?> m) {
                        Map<String, String> d = new LinkedHashMap<>();
                        d.put("class", String.valueOf(m.get("class")));
                        d.put("method", String.valueOf(m.get("method")));
                        d.put("type", String.valueOf(m.get("type")));
                        d.put("message", String.valueOf(m.get("message")));
                        // full stack from the runner's result document (failedDetail
                        // message stays truncated; the stack gives the root cause)
                        if (m.get("stackTrace") != null)
                            d.put("stackTrace", String.valueOf(m.get("stackTrace")));
                        d.put("timeMs", String.valueOf(r.get("timeMs")));
                        failed.add(d);
                    }
                }
            }
            slowAll.add(new Object[]{timeOf(r), slowNames.size() - 1});
        }
        if (degrade[0])
            warnings.add("reuse not profitable: reset cost exceeds fork startup ("
                    + startupMs + "ms) — differential rerun remains the pollution guard");
        if (!pollution.isEmpty())
            warnings.add("pollution guard triggered for: " + String.join(",", pollution));

        if (anyTimeout.get())
            summary.put("timedOut", true);
        if (!skippedQuarantined.isEmpty()) {
            // plan 2698: response JSON gains quarantined {class: evidence} + count
            summary.put("quarantined", quarantine.snapshot(skippedQuarantined));
            summary.put("quarantinedCount", skippedQuarantined.size());
        }
        summary.put("tests", tests);
        summary.put("failures", failures);
        summary.put("skipped", skipped);
        summary.put("failed", failed);
        summary.put("missingClasses", missing);
        if (!excluded.isEmpty())
            summary.put("excludedClasses", excluded);
        summary.put("startupMs", startupMs);
        slowAll.sort((a, b) -> Long.compare((long) b[0], (long) a[0]));
        List<String> slowest = new ArrayList<>();
        for (int i = 0; i < Math.min(5, slowAll.size()); i++)
            slowest.add(slowNames.get((int) slowAll.get(i)[1]) + "=" + slowAll.get(i)[0] + "ms");
        summary.put("slowest", slowest);
        if (resetSamples > 0)
            summary.put("avgResetMs", totalResetMs / resetSamples);
        if (failFast && stopEarly.get() && !unrunClasses.isEmpty()) {
            summary.put("partial", true);
            summary.put("failFast", true);
            summary.put("unrunClasses", new ArrayList<>(unrunClasses));
            warnings.add("fail-fast stopped early: " + unrunClasses.size() + " class(es) not executed");
        }
        // audit IB-A-002: mirror the single-fork exit contract — genuinely missing
        // classes (absent from the test classpath) yield exit 2 so the caller's
        // Maven test-compile retry fires instead of a silent green. Ruling (plan
        // 2602 Phase 1): real failures take precedence over a retry, and a
        // partial/fail-fast run never retries either.
        int exit;
        if (failures > 0 || Boolean.TRUE.equals(summary.get("partial")))
            exit = 1;
        else if (!missing.isEmpty())
            exit = 2;
        else
            exit = 0;
        return new JUnitForkExecutor.ForkResult(exit, summary, warnings);
    }

    /** Emits immediate failure details (if any) followed by the class end line. */
    private void emitOutcome(String cls, Map<String, Object> r, boolean timedOut) {
        Object failed = r.get("failed");
        if (failed instanceof Iterable<?> it) {
            for (Object o : it) {
                if (!(o instanceof Map<?, ?> m))
                    continue;
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("event", "failure");
                ev.put("class", m.get("class") != null ? String.valueOf(m.get("class")) : cls);
                ev.put("method", m.get("method") == null ? "" : String.valueOf(m.get("method")));
                ev.put("type", m.get("type") == null ? "" : String.valueOf(m.get("type")));
                ev.put("message", m.get("message") == null ? "" : String.valueOf(m.get("message")));
                if (m.get("stackTrace") != null)
                    ev.put("stackTrace", String.valueOf(m.get("stackTrace")));
                emit(ev);
            }
        }
        Map<String, Object> end = new LinkedHashMap<>();
        end.put("event", "class-end");
        end.put("class", cls);
        end.put("tests", numOf(r.get("tests")));
        end.put("failures", numOf(r.get("failures")));
        end.put("skipped", numOf(r.get("skipped")));
        end.put("timeMs", r.get("timeMs") != null ? numOf(r.get("timeMs")) : 0);
        if (timedOut)
            end.put("timedOut", true);
        if (Boolean.TRUE.equals(r.get("missing")))
            end.put("missing", true);
        if (Boolean.TRUE.equals(r.get("excluded")))
            end.put("excluded", true);
        emit(end);
    }

    /**
     * Worker death with a retry verdict: {@code retryable=false} covers the
     * deterministic causes (watchdog timeout, protocol overflow/nonce failure)
     * where a second 300s attempt cannot succeed.
     */
    static class WorkerAbortException extends IOException {
        final boolean retryable;

        WorkerAbortException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }
    }

    static final class WorkerTimeoutException extends WorkerAbortException {
        WorkerTimeoutException(String message) {
            super(message, false);
        }
    }

    private final class Worker {
        final Process process;
        final java.io.BufferedWriter stdin;
        {
            // registry for leak-proof teardown: every spawned worker is killed at
            // run() end whether idle, running, or crashed-quietly
            synchronized (JUnitWorkerPool.this) {
                created.add(this);
            }
        }
        /** protocol lines pushed by the stdout pump; never blocks the worker side */
        final java.util.concurrent.BlockingQueue<String> protocol =
                new LinkedBlockingQueue<>();
        /** last bytes of worker stderr: a crashed worker must explain itself */
        private final java.util.concurrent.atomic.AtomicReference<String> stderrTail =
                new java.util.concurrent.atomic.AtomicReference<>("");
        /**
         * Per-worker protocol nonce: test code shares this JVM's stdout, so a
         * prefix alone is forgeable by accident (leftover partial line) or by
         * a test writing the prefix. The nonce is echoed by the runner and
         * checked by the parent; a worker spawned by an OLD parent simply never
         * receives one (legacy mode on the runner side).
         */
        final String nonce = java.util.UUID.randomUUID().toString().replace("-", "");
        volatile boolean dead;
        /** set by the watchdog task before kill(), so the parent can classify */
        volatile boolean watchdogFired;
        /** the stdout-pump failure (bounded-line overflow, IO): classifies death */
        volatile Throwable pumpFailure;
        /** thread dump captured by the watchdog BEFORE the kill (kill #1 of window only) */
        volatile String pendingDump;
        int classesRun;

        String stderrTail() {
            return stderrTail.get();
        }

        /** keeps only the trailing ~4KB of stderr for failure diagnostics */
        private void appendStderr(String line) {
            stderrTail.accumulateAndGet(line, (cur, l) -> {
                String next = cur + l + "\n";
                return next.length() > 4096 ? next.substring(next.length() - 4096) : next;
            });
        }

        Worker() {
            try {
                ProcessBuilder pb = new ProcessBuilder(cmdPrefix());
                pb.directory(model.resolve(module.getBasedir())); // cwd = module basedir
                JUnitForkExecutor.applySurefireEnvironment(pb, module);
                pb.redirectErrorStream(false);
                // IB-FIX-11b: 常驻 worker 同为通道型 fork；stdin 由 kill() 关闭（既有）。
                process = pb.start();
                // plan 2588: registered while alive so a running-cancel can
                // tree-kill the resident worker JVM (teardown goes through
                // kill() below, which also unregisters)
                io.nop.ib.runtime.ProcessTracker.register(
                        java.nio.file.Path.of(model.getRepoRoot()), process);
                stdin = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                        process.getOutputStream(), StandardCharsets.UTF_8));
                java.io.BufferedReader stdout = new java.io.BufferedReader(new java.io.InputStreamReader(
                        process.getInputStream(), StandardCharsets.UTF_8));
                // stdout pump: test-code logging MUST be consumed continuously or the
                // 64KB pipe fills and the worker blocks forever on System.out.write
                Thread pump = new Thread(() -> {
                    try {
                        // bounded: one unterminated multi-MB line must not OOM
                        // the service; a protocol line over the cap is fatal
                        io.nop.ib.util.BoundedLines lines =
                                io.nop.ib.util.BoundedLines.strict(stdout, 16 * 1024 * 1024);
                        String line;
                        while ((line = lines.readLine()) != null) {
                            if (line.startsWith(IbJUnitRunner.PROTOCOL_PREFIX))
                                protocol.offer(line.substring(
                                        IbJUnitRunner.PROTOCOL_PREFIX.length()).trim());
                        }
                        dead = true;
                    } catch (Throwable t) {
                        // an Error here used to kill the pump silently and every
                        // later class in this worker stalled a full watchdog
                        pumpFailure = t;
                        dead = true;
                    }
                }, "nop-ib-worker-out");
                pump.setDaemon(true);
                pump.start();
                Thread t = new Thread(() -> {
                    try (var r = process.errorReader(StandardCharsets.UTF_8)) {
                        io.nop.ib.util.BoundedLines lines =
                                io.nop.ib.util.BoundedLines.truncating(r, 64 * 1024);
                        String line;
                        while ((line = lines.readLine()) != null)
                            appendStderr(line);
                    } catch (IOException ignored) {
                        // teardown
                    }
                }, "nop-ib-worker-err");
                t.setDaemon(true);
                t.start();
                // startup handshake: wait for the runner's hello before the worker
                // enters the idle pool — a JVM that dies at boot (classpath breakage,
                // crash in static init) fails spawn immediately with its stderr
                // instead of poisoning dispatch with a dead worker
                String hello;
                try {
                    hello = protocol.poll(WORKER_HELLO_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    dead = true;
                    kill();
                    throw new NopIbException("interrupted while waiting for worker hello", e);
                }
                if (hello == null) {
                    dead = true;
                    kill();
                    throw new NopIbException("test worker died at startup (exit "
                            + exitCodeUnchecked() + ") stderr tail:\n" + stderrTail());
                }
            } catch (IOException e) {
                throw new NopIbException("cannot spawn test worker", e);
            }
        }

        private int exitCodeUnchecked() {
            try {
                return process.exitValue();
            } catch (IllegalThreadStateException e) {
                return -1; // still alive but silent: hello timeout
            }
        }

        Map<String, Object> runClass(String cls) throws Exception {
            return runClass(cls, forkTimeoutMs);
        }

        Map<String, Object> runClass(String cls, long budgetMs) throws Exception {
            stdin.write("{\"cmd\":\"run\",\"class\":" + JsonOut.write(cls)
                    + ",\"nonce\":" + JsonOut.write(nonce) + "}");
            stdin.newLine();
            stdin.flush();
            // watchdog: a hung class gets its worker killed -> protocol EOF ->
            // differential rerun path; it can never block the module
            watchdogFired = false;
            java.util.concurrent.ScheduledFuture<?> watchdog = WATCHDOG.schedule(() -> {
                        watchdogFired = true;
                        // plan 2698 (correction C-3): full thread dump on kill #1 of
                        // a window only; later kills log one line (class, kill #,
                        // elapsed) — the dump still lands in the quarantine record
                        int killNo = quarantine.killNumberIfKilled(cls);
                        System.err.println("nop-ib worker watchdog: killing hung class "
                                + cls + " after " + budgetMs + "ms (kill #" + killNo
                                + " of window)");
                        // 诊断先于击杀：死锁与无限循环在栈上可区分（BLOCKED 锁环 vs
                        // RUNNING 同帧），无 dump 的 300s 静默无法定位责任帧
                        if (killNo == 1) {
                            try {
                                String dump = io.nop.ib.util.ThreadDumps.capture(
                                        process.pid(), 15_000L);
                                if (dump != null) {
                                    pendingDump = dump;
                                    System.err.println("[nop-ib] thread dump of hung worker (pid "
                                            + process.pid() + ", class " + cls + "):\n" + dump);
                                } else {
                                    System.err.println("[nop-ib] thread dump unavailable for hung worker (pid "
                                            + process.pid() + ", class " + cls + ")");
                                }
                            } catch (Throwable tdError) {
                                System.err.println("[nop-ib] thread dump capture failed: " + tdError);
                            }
                        } else {
                            System.err.println("[nop-ib] skipping thread dump for hung worker "
                                    + "(kill #" + killNo + " of window, class " + cls + ")");
                        }
                        kill();
                    }, budgetMs, TimeUnit.MILLISECONDS);
            try {
                long deadlineNanos = System.nanoTime()
                        + TimeUnit.MILLISECONDS.toNanos(protocolDeadlineMs(budgetMs));
                String line = null;
                while (line == null) {
                    long leftNanos = deadlineNanos - System.nanoTime();
                    if (leftNanos <= 0L)
                        break;
                    long leftMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(leftNanos));
                    line = protocol.poll(Math.min(500L, leftMs), TimeUnit.MILLISECONDS);
                    if (line == null && dead)
                        throw deathReason(cls, budgetMs);
                }
                if (line == null) {
                    dead = true;
                    throw deathReason(cls, budgetMs);
                }
                Map<String, Object> parsed = JsonIn.asMapOrEmpty(JsonIn.silentParse(line));
                Object respClass = parsed.get("class");
                if (respClass != null && !cls.equals(String.valueOf(respClass))) {
                    dead = true;
                    throw new WorkerAbortException("worker protocol desync: expected class "
                            + cls + " but got " + respClass, false);
                }
                Object respNonce = parsed.remove("nonce");
                if (respNonce == null || !nonce.equals(String.valueOf(respNonce))) {
                    dead = true;
                    throw new WorkerAbortException("worker protocol nonce mismatch on "
                            + cls, false);
                }
                return parsed;
            } finally {
                watchdog.cancel(false);
            }
        }

        /**
         * Classifies worker death: watchdog timeout and protocol overflow are
         * deterministic and must not be retried; plain EOF/IO is transient.
         */
        private WorkerAbortException deathReason(String cls, long budgetMs) {
            if (watchdogFired)
                return new WorkerTimeoutException(watchdogTimeoutMessage(budgetMs, cls));
            Throwable pf = pumpFailure;
            if (pf instanceof io.nop.ib.util.BoundedLines.LineTooLongException)
                return new WorkerAbortException("worker stdout line exceeded cap on "
                        + cls + ": " + pf.getMessage(), false);
            return new WorkerAbortException("worker died while running " + cls
                    + " stderr tail:\n" + stderrTail(), true);
        }

        void kill() {
            dead = true;
            // plan 2588: the worker leaves the cancel registry on any teardown
            if (process != null)
                io.nop.ib.runtime.ProcessTracker.unregister(
                        java.nio.file.Path.of(model.getRepoRoot()), process);
            // stdin may be null when the constructor failed mid-way (setup guard
            // threw after the created-registry initializer ran)
            if (stdin != null) {
                try {
                    stdin.close();
                } catch (IOException ignored) {
                    // already dead
                }
            }
            if (process == null)
                return;
            // test-spawned children must not outlive the worker (they hold
            // ports/locks and poison the next attempt): snapshot and kill them
            // before the retry path can spawn a replacement
            java.util.List<ProcessHandle> descendants = new ArrayList<>();
            try {
                process.descendants().forEach(descendants::add);
            } catch (Exception ignored) {
                // already dead
            }
            for (ProcessHandle h : descendants) {
                try {
                    h.destroyForcibly();
                } catch (Exception ignored) {
                    // best-effort
                }
            }
            // async teardown: closing stdin makes the worker loop exit. Give it a
            // short grace period to flush the already-produced result line before
            // force-killing — an immediate destroyForcibly raced the protocol pump
            // and turned normal per-class retirement into "worker died while running".
            // Never wait on the caller thread (a sequential 5s wait per worker used
            // to stall teardown for 75s).
            Thread reaper = new Thread(() -> {
                try {
                    if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS))
                        process.destroyForcibly();
                } catch (InterruptedException e) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
                for (ProcessHandle h : descendants) {
                    try {
                        if (h.isAlive())
                            h.destroyForcibly();
                    } catch (Exception ignored) {
                        // best-effort
                    }
                }
            }, "nop-ib-worker-reaper");
            reaper.setDaemon(true);
            reaper.start();
        }
    }

    private synchronized List<String> cmdPrefix() {
        if (cmdPrefix != null)
            return cmdPrefix;
        String platformVersion = detectPlatformVersion(classpath.entries());
        Path launcherJar = locateLauncherJar(platformVersion);
        if (launcherJar == null)
            throw new NopIbException("junit-platform-launcher jar unavailable");
        Path runnerClasses = locateRunnerClasses();
        if (runnerClasses == null)
            throw new NopIbException("nop-ib runner classes unavailable");
        Path repoRoot = Path.of(model.getRepoRoot());
        List<String> cp = new ArrayList<>();
        for (String entry : classpath.entries()) {
            Path p = Path.of(entry);
            cp.add(p.isAbsolute() ? entry : repoRoot.resolve(entry).toString());
        }
        // platform runtime set parity with the fork executor (JUnitForkExecutor):
        // jupiter-engine +, when the module declares only the API split,
        // junit-platform-engine — surefire supplies both implicitly at runtime
        if (cp.stream().noneMatch(e -> e.contains("junit-jupiter-engine"))) {
            String jupiterVersion = detectArtifactVersion(classpath.entries(), "junit-jupiter-");
            if (jupiterVersion != null) {
                Path engineJar = locateArtifactJar("org.junit.jupiter", "junit-jupiter-engine",
                        jupiterVersion, null);
                if (engineJar != null)
                    cp.add(engineJar.toString());
            }
        }
        if (cp.stream().noneMatch(e -> e.contains("junit-platform-engine"))) {
            Path platformEngine = locateArtifactJar("org.junit.platform", "junit-platform-engine",
                    platformVersion, null);
            if (platformEngine != null)
                cp.add(platformEngine.toString());
        }
        // vintage parity (defect 27): JUnit4 on the classpath requires
        // junit-vintage-engine at fork runtime — surefire's plugin dependencies
        // supply it (zeebe-build-tools); without it JUnit4 classes discover as
        // found-but-zero-tests and silently execute nothing
        boolean junit4 = cp.stream().anyMatch(e -> e.matches(".*junit-4[\\d.]*\\.jar"));
        if (junit4 && cp.stream().noneMatch(e -> e.contains("junit-vintage-engine"))) {
            Path vintage = locateArtifactJar("org.junit.vintage", "junit-vintage-engine",
                    platformVersion, null);
            if (vintage != null)
                cp.add(vintage.toString());
        }
        // guard: a launcher without any TestEngine fails at boot — callers fall
        // back to surefire on this exception (JUnit4-only or exotic stacks)
        if (cp.stream().noneMatch(e -> e.contains("junit-platform-engine"))) {
            throw new NopIbException("no JUnit Platform engine assemblable from the module "
                    + "test classpath (module: " + module.getArtifactId() + ")");
        }
        cp.add(launcherJar.toString());
        cp.add(runnerClasses.toString());
        // surefire parity (2026-12-26 fix): same property injection as the
        // single-fork executor — see JUnitForkExecutor.
        String cpString = String.join(java.io.File.pathSeparator, cp);

        List<String> cmd = new ArrayList<>();
        cmd.add(javaHomeBin("java"));
        cmd.add("-Dsurefire.test.class.path=" + cpString);
        String argLine = module.getSurefireArgLine();
        if (argLine != null && !argLine.isBlank()) {
            for (String token : JUnitForkExecutor.tokenizeArgLine(argLine)) {
                // @{...} late-binding dropped; ${g:a:type} resolved from classpath
                // (mockito javaagent — Activiti conformance requires it)
                if (token.contains("@{"))
                    continue;
                if (token.contains("${")) {
                    String resolved = JUnitForkExecutor.resolveArgLineToken(
                            token, classpath.entries());
                    if (resolved != null)
                        cmd.add(resolved);
                    continue;
                }
                cmd.add(token);
            }
        }
        cmd.add("-Dnop.autotest.force-save-output=" + Boolean.getBoolean("nop.ib.force-save"));
        // plan 2699 D4 (appr-1c): post-tokenization heap guard — scan the BUILT
        // cmd (argLine tokens already @{dropped}/${resolved}) for any -Xmx and
        // append the conservative default only when the module declared none.
        // in-place: cmd is captured by a lambda below (must stay effectively final)
        java.util.List<String> guarded = appendMaxHeapIfAbsent(cmd);
        cmd.clear();
        cmd.addAll(guarded);
        // JFR diagnostics: -Dnop.ib.jfr=<dir> enables per-fork recordings with
        // allocation + execution sampling (settings=profile).
        String jfrDir = System.getProperty("nop.ib.jfr");
        if (jfrDir != null && !jfrDir.isBlank()) {
            try {
                java.nio.file.Files.createDirectories(java.nio.file.Path.of(jfrDir));
                cmd.add("-XX:StartFlightRecording=dumponexit=true,settings=profile,"
                        + "filename=" + jfrDir + "/jfr-%p.jfr");
            } catch (Exception e) {
                warnings.add("JFR setup failed: " + e);
            }
        }
        cmd.add("-Dnop.autotest.disable-snapshot=false");
        module.getSurefireSystemProperties().forEach((k, v) -> cmd.add("-D" + k + "=" + v));
        // excludedGroups tag parity (defect 27): forwarded to the runner via a
        // system property (worker protocol unchanged)
        if (module.getSurefireExcludedGroups() != null)
            cmd.add("-Dnop.ib.excludeTags=" + module.getSurefireExcludedGroups());
        // groups tag parity (wave6 6A-2), same mechanism as the fork executor
        if (module.getSurefireGroups() != null)
            cmd.add("-Dnop.ib.includeTags=" + module.getSurefireGroups());
        cmd.add("-cp");
        cmd.add(cpString);
        cmd.add(IbJUnitRunner.class.getName());
        cmd.add("--worker");
        cmd.add(String.join(",", resetters));
        cmdPrefix = cmd;
        return cmd;
    }

    private Worker spawn() {
        if (closed.get())
            throw new NopIbException("worker pool already closed");
        Worker w = new Worker();
        if (closed.get()) {
            w.kill();
            throw new NopIbException("worker pool closed during spawn");
        }
        return w;
    }

    /** shared executor for reset-hook differential reruns (per-call timeout API). */
    private synchronized JUnitForkExecutor differentialRerunExecutor() {
        if (rerunExecutor == null)
            rerunExecutor = new JUnitForkExecutor(model);
        return rerunExecutor;
    }

    private volatile JUnitForkExecutor rerunExecutor;

    /** worker must say hello within this window or spawn fails (crash at boot) */
    private static final long WORKER_HELLO_TIMEOUT_MS =
            Long.getLong("nop.ib.workerHelloTimeoutMs", 60_000);

    /**
     * Pool-level watchdog executor: creating one per runClass leaked a thread per
     * class (43k classes = 43k parked threads) and froze the parent.
     */
    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "nop-ib-worker-watchdog");
                t.setDaemon(true);
                return t;
            });


    static long timeOf(Map<String, Object> r) {
        return r.get("timeMs") instanceof Number n ? n.longValue() : 0;
    }

    static int numOf(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    private String javaHomeBin(String tool) {
        String javaHome = System.getProperty("java.home");
        return javaHome != null ? Path.of(javaHome, "bin", tool).toString() : tool;
    }

    Path locateLauncherJar(String version) {
        return locateArtifactJar("org.junit.platform", "junit-platform-launcher", version, null);
    }

    Path locateArtifactJar(String group, String artifact, String version, String classifier) {
        if (version == null || version.isBlank())
            return null;
        String rel = relativeRepoPath(group, artifact, version, classifier);
        String common = commonRepo();
        Path jar = Path.of(common, rel);
        if (Files.isRegularFile(jar))
            return jar;
        if (model.getLocalRepo() == null || model.getLocalRepo().isBlank())
            return null;
        jar = Path.of(model.getLocalRepo(), rel);
        return Files.isRegularFile(jar) ? jar : null;
    }

    private String commonRepo() {
        String env = System.getenv("NOP_IB_COMMON_REPO");
        if (env != null && !env.isBlank())
            return env;
        return Path.of(System.getProperty("user.home"), ".m2", "repository").toString();
    }

    private String relativeRepoPath(String group, String artifact, String version, String classifier) {
        StringBuilder name = new StringBuilder(artifact).append('-').append(version);
        if (classifier != null && !classifier.isEmpty())
            name.append('-').append(classifier);
        name.append(".jar");
        return Path.of(group.replace('.', '/'), artifact, version, name.toString()).toString();
    }

    Path locateRunnerClasses() {
        // dev CLI: target/classes directory; packaged CLI (wave 11 shade): the
        // nop-ib.jar file itself — the runner lives in either container
        var pd = IbJUnitRunner.class.getProtectionDomain();
        if (pd.getCodeSource() != null && pd.getCodeSource().getLocation() != null) {
            Path p;
            try {
                p = Path.of(pd.getCodeSource().getLocation().toURI());
            } catch (Exception ignored) {
                p = Path.of(pd.getCodeSource().getLocation().getPath());
            }
            if (Files.isDirectory(p) || Files.isRegularFile(p))
                return p;
        }
        return null;
    }

    static String detectPlatformVersion(List<String> entries) {
        return detectArtifactVersion(entries, "junit-platform-commons-");
    }

    /** see JUnitForkExecutor.detectArtifactVersion: version = trailing token from
     *  the first digit (artifact ids may extend the prefix, junit-jupiter-API). */
    static String detectArtifactVersion(List<String> entries, String prefix) {
        for (String entry : entries) {
            int sep = Math.max(entry.lastIndexOf('/'), entry.lastIndexOf('\\'));
            String name = sep >= 0 ? entry.substring(sep + 1) : entry;
            if (name.startsWith(prefix) && name.endsWith(".jar")) {
                String rest = name.substring(prefix.length(), name.length() - ".jar".length());
                int firstDigit = -1;
                for (int i = 0; i < rest.length(); i++) {
                    if (Character.isDigit(rest.charAt(i))) {
                        firstDigit = i;
                        break;
                    }
                }
                return firstDigit >= 0 ? rest.substring(firstDigit) : rest;
            }
        }
        return null;
    }
}
