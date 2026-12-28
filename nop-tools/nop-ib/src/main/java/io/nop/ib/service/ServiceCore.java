package io.nop.ib.service;

import io.nop.ib.NopIbUsageException;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.runtime.IbRuntimeConstants;
import io.nop.ib.runtime.ProcessTracker;
import io.nop.ib.runtime.ProgressRegistry;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Stateless service core (design 07 IB-S1): all build state lives in each
 * project's .nop-ib directory; this object holds only the engine cache, the
 * job registry and the queues — a restarted service re-derives everything and
 * resubmitted requests replay idempotently. Execution goes through the injected
 * {@link CliRunner} entry — there is no second execution path.
 */
public final class ServiceCore {
    public static final int MAX_PAYLOAD_BYTES = 8 * 1024 * 1024;
    public static final int DEFAULT_JOBS_LIMIT = 50;
    public static final int MAX_JOBS_LIMIT = 500;
    /** wave 11 item 3: idle engines are reaped after this TTL (30 minutes). */
    public static final long DEFAULT_ENGINE_IDLE_TTL_MILLIS = 30 * 60 * 1000L;
    /** reap cadence for the background sweeper. */
    static final long REAP_PERIOD_MILLIS = 60_000L;
    /**
     * IB-FIX-6 (2026-12-06): a RUNNING job whose lane thread has stopped writing its
     * log for this long is declared FAILED by the watchdog.
     *
     * <p>Why: the {@code catch (Throwable)} added by IB-FIX-1 only covers the case where
     * the lane thread dies by <em>throwing</em>. Observed live, a job can hang with the
     * lane thread alive-or-gone but the build never progressing: a {@code test} job sat
     * at {@code stage=compile} for 1,398 s while {@code ps} showed <em>zero</em>
     * Maven/surefire processes — nothing would ever have killed it, and the lane slot
     * stayed occupied so every later submit queued behind a corpse.
     *
     * <p>Default 30 min matches {@code ib-run}'s client timeout, so a client giving up
     * and the server declaring the job dead agree. Deliberately generous: a healthy
     * Maven module build writes progress far more often than this.
     */
    public static final long DEFAULT_JOB_STALL_TIMEOUT_MILLIS =
            io.nop.ib.runtime.IbTimeouts.DEFAULT_JOB_STALL_TIMEOUT_MILLIS;
    public static final Set<String> ALLOWED_CMDS =
            Set.of("status", "plan", "explain", "compile", "test", "check", "model", "clean",
                    // wave 11 item 2: whitelisted real-Maven passthrough —
                    // same lane, so mvn jobs serialize against test/check jobs
                    "mvn",
                    // read-only classpath export (dev launcher): still goes
                    // through the same lane to reuse the shared model cache
                    "classpath");

    private final JobRegistry registry = new JobRegistry();
    private final ProjectQueue queue;
    private final JobBudget budget;
    private final int cores;
    /**
     * plan 2583 test seam: the CLI invocation injected by the service launcher.
     * Pins record the per-job budget the core hands to each invocation.
     */
    private static final CliRunner UNCONFIGURED_CLI = (args, engine, root, out, err, workerBudget) -> {
        throw new UnsupportedOperationException(
                "ServiceCore CliRunner not configured — pass a CliRunner to ServiceCore constructor");
    };

    // audit IB-A-027 (plan 2602): assigned by the launcher thread, read by lane
    // execution threads — volatile gives the needed happens-before edge
    public volatile CliRunner cli;

    /** shape of {@code cli.run(args, engine, root, out, err, workerBudget)}. */
    public interface CliRunner {
        int run(String[] args, IbEngine engine, Path root,
                java.io.PrintStream out, java.io.PrintStream err, int workerBudget);
    }
    /** injectable clock for the TTL pins; millis since epoch. */
    private final LongSupplier clock;
    private final long engineIdleTtlMillis;
    /** IB-FIX-6: RUNNING jobs silent for longer than this are declared stalled. */
    private final long jobStallTimeoutMillis;
    private final long startedAtMillis;
    /** last access time per cached root (millis, per {@code clock}). */
    private final Map<Path, Long> lastAccess = new ConcurrentHashMap<>();

    // audit IB-A-029: nanoTime-domain twin of lastAccess for TTL math
    private final ScheduledExecutorService reaper;

    private static final int MAX_CACHED_ENGINES = 8;
    /** per-root submit monitor so idempotency/coalescing lookup + enqueue is atomic (DF-14/CONC-19). */
    private final Map<Path, Object> submitLocks = new ConcurrentHashMap<>();
    /** engine cache (IB-S6): access-order LRU; eviction scans for oldest evictable root (DF-14/AR-10). */
    private final Map<Path, IbEngine> engines = new LinkedHashMap<>(16, 0.75f, true);

    /**
     * audit M3 guard, extracted for pins: a root with queued/running jobs holds
     * a live engine — evicting it would fork a second instance with its own
     * caches. Package-private for the LRU pins.
     */
    boolean isEvictable(Path root) {
        return queue.pending(root) == 0;
    }

    public ServiceCore(int cores) {
        this(cores, UNCONFIGURED_CLI);
    }

    public ServiceCore(int cores, CliRunner cli) {
        this(cores, new ProjectQueue(), System::currentTimeMillis, cli);
    }

    /** Package-private: pins inject a lane with pre-seeded pending jobs. */
    ServiceCore(int cores, ProjectQueue queue) {
        this(cores, queue, System::currentTimeMillis, UNCONFIGURED_CLI);
    }

    ServiceCore(int cores, ProjectQueue queue, CliRunner cli) {
        this(cores, queue, System::currentTimeMillis, cli);
    }

    ServiceCore(int cores, ProjectQueue queue, LongSupplier clock) {
        this(cores, queue, clock, UNCONFIGURED_CLI);
    }

    /**
     * wave 11 item 3: pins inject a clock so TTL expiry is deterministic.
     */
    ServiceCore(int cores, ProjectQueue queue, LongSupplier clock, CliRunner cli) {
        this.cores = cores;
        this.queue = queue;
        this.clock = clock;
        this.cli = cli != null ? cli : UNCONFIGURED_CLI;
        this.budget = JobBudget.fromSystem(cores);
        this.engineIdleTtlMillis = ttlFromSystem();
        this.jobStallTimeoutMillis = jobStallTimeoutFromSystem();
        this.startedAtMillis = clock.getAsLong();
        this.reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "nop-ib-engine-reaper");
            t.setDaemon(true);
            return t;
        });
        this.reaper.scheduleWithFixedDelay(() -> {
            reapIdleEngines();
            // audit IB-A-012 (plan 2602): reclaim lanes idle past their TTL —
            // a multi-project service no longer accumulates one thread per root
            queue.reapIdleLanes(System.currentTimeMillis());
            // audit IB-A-013 (plan 2602): prune orphan job logs of tracked roots
            pruneOrphanJobLogs();
            // plan 2588: terminal jobs and their log files are pruned on the
            // periodic reaper — cleanup never waits for the next submit
            registry.prune();
            // IB-FIX-6 (2026-12-06): a RUNNING job that stopped producing output is
            // declared dead — otherwise it holds its lane slot forever and every later
            // submit queues behind a corpse. Runs AFTER the reaps so a job about to be
            // reaped is not double-handled.
            reapStalledJobs();
        }, REAP_PERIOD_MILLIS, REAP_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
    }

    private static long ttlFromSystem() {
        long v = Long.getLong("nop.ib.engineIdleTtlMillis", DEFAULT_ENGINE_IDLE_TTL_MILLIS);
        return v > 0 ? v : DEFAULT_ENGINE_IDLE_TTL_MILLIS;
    }

    private static long jobStallTimeoutFromSystem() {
        return io.nop.ib.runtime.IbTimeouts.jobStallTimeoutMillis();
    }

    /**
     * IB-FIX-6 (2026-12-06): declares RUNNING jobs that stopped producing output as
     * FAILED, so they release their lane slot.
     *
     * <p>The evidence this exists for: a {@code test} job sat at {@code stage=compile}
     * for 1,398 s with zero Maven/surefire processes alive. {@code catch (Throwable)}
     * (IB-FIX-1) cannot see that shape — nothing threw, the lane thread simply stopped
     * making progress, and {@code finally} never ran.
     *
     * <p>Liveness signal = the job's own log file length, not the process table: the
     * lane may legitimately run a long Maven build whose child processes are named
     * anything, while every real build writes to its log continuously.
     *
     * <p>Deliberately conservative: a job is only reclaimed after {@code
     * nop.ib.jobStallTimeoutMillis} (default 30 min) of <em>no log growth at all</em>.
     * A false positive would kill a genuinely slow build, which is worse than a slow
     * reclaim — so the timeout is long and the signal is required to be truly silent.
     *
     * @return the number of jobs declared stalled. Package-private for pins.
     */
    synchronized int reapStalledJobs() {
        long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(jobStallTimeoutMillis);
        long now = System.nanoTime();
        int stalled = 0;
        for (BuildJob job : registry.all()) {
            if (job.isTerminal() || job.state != BuildJob.State.RUNNING || job.cancelRequested)
                continue;
            // A job that never reached its first log write is judged by start time.
            long last = job.lastActivityNanos != 0L ? job.lastActivityNanos : jobStartNanos(job);
            if (last == 0L) {
                continue; // not started yet (RUNNING is only set with startedAt, defensive)
            }
            if (now - last < timeoutNanos)
                continue;
            synchronized (job) {
                if (job.isTerminal() || job.cancelRequested)
                    continue;
                job.exit = IbRuntimeConstants.EXIT_MAVEN_TIMEOUT;
                job.error = "job declared stalled: no output for "
                        + TimeUnit.NANOSECONDS.toSeconds(now - last) + "s (IB-FIX-6)"
                        + " — the lane thread stopped making progress; see .nop-ib/jobs/"
                        + job.id + ".log";
                job.state = BuildJob.State.FAILED;
                job.finishedAt = System.currentTimeMillis();
                job.notifyAll();
            }
            // Kill whatever is left of its process tree before releasing the lane, so a
            // half-dead build cannot keep writing into the next job's results.
            ProcessTracker.killAll(job.repoRoot);
            // F-part5-02: same reclamation as cancel() — the lane thread must be
            // interrupted too, or it holds the slot until it dies on its own.
            Thread t = job.thread;
            if (t != null)
                t.interrupt();
            stalled++;
        }
        return stalled;
    }

    /** Start-time fallback in the nanoTime domain (lastActivityNanos is 0 until first write). */
    private static long jobStartNanos(BuildJob job) {
        // startedAt is wall clock; only used to seed liveness for a job that produced no
        // output yet, so a coarse conversion is fine and still monotone in practice.
        return job.startedAt == 0L
                ? 0L
                : System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis() - job.startedAt);
    }

    /**
     * Validates and enqueues one build request. Throws IllegalArgumentException
     * when projectDir is not a Maven project (caller maps to 400) or the cmd is
     * not serviceable; returns null when the queue lane is full (caller maps to
     * 429). Returns the job otherwise; for wait=false the caller returns the id
     * immediately, for wait=true it should then call {@link #await(BuildJob)}.
     */
    public BuildJob submit(String projectDir, String cmd, List<String> args, boolean wait) {
        return submit(projectDir, cmd, args, wait, null);
    }

    /**
     * plan 2588 idempotent submit (design 09 §2): an optional clientRequestId
     * dedupes retries against the key (repoRoot, clientRequestId) — an existing
     * non-terminal job is returned as-is (replayed=true, nothing re-enqueued),
     * a terminal one is returned as the replayable snapshot. The old overload
     * keeps its exact behavior.
     */
    public BuildJob submit(String projectDir, String cmd, List<String> args, boolean wait,
                           String clientRequestId) {
        if (cmd == null || !ALLOWED_CMDS.contains(cmd))
            throw new NopIbUsageException("unsupported service cmd: " + cmd
                    + " (allowed: " + ALLOWED_CMDS + ")");
        if (projectDir == null || projectDir.isBlank())
            throw new NopIbUsageException("projectDir is required");
        Path root;
        try {
            root = IbEngine.discoverRepoRoot(Path.of(projectDir)).toRealPath();
        } catch (NopIbUsageException e) {
            throw e;
        } catch (Exception e) {
            throw new NopIbUsageException("not a Maven project: " + projectDir, e);
        }
        Object lock = submitLocks.computeIfAbsent(root, k -> new Object());
        synchronized (lock) {
            if (clientRequestId != null && !clientRequestId.isBlank()) {
                BuildJob existing = registry.findIdempotent(root, clientRequestId);
                if (existing != null) {
                    existing.replayed = true;
                    return existing;
                }
            }
            BuildJob inflight = registry.findActive(root, cmd, args);
            if (inflight != null) {
                inflight.replayed = true;
                inflight.coalesced = true;
                return inflight;
            }
            BuildJob job = registry.create(projectDir, cmd, root, args, wait, clientRequestId);
            job.logFile = jobLogFile(root, job.id);
            ProgressRegistry.watch(root, job);
            boolean accepted = queue.submit(job, () -> execute(job));
            if (!accepted) {
                ProgressRegistry.unwatch(job.repoRoot, job);
                registry.cancel(job, false); // never-executed job: no history pollution
                // plan 2609 W5: typed rejection carries live lane depth for the 429 body
                throw new QueueFullException(projectDir, queue.pending(root),
                        ProjectQueue.MAX_QUEUE);
            }
            registry.prune();
            return job;
        }
    }

    /** plan 2588: durable per-job log location (dir created lazily on first write). */
    static Path jobLogFile(Path root, String jobId) {
        return root.resolve(".nop-ib").resolve("jobs").resolve(jobId + ".log");
    }

    /** audit IB-A-013 (plan 2602): job logs of terminal jobs older than this are orphans. */
    static final long JOB_LOG_TTL_MILLIS = 24 * 60 * 60 * 1000L;

    /**
     * audit IB-A-013 (plan 2602): the in-memory registry is empty after a service
     * restart, so {@link JobRegistry#prune()} can never see logs written by the
     * previous incarnation — they accumulated forever. Sweep the tracked roots'
     * {@code .nop-ib/jobs/} on the reaper and delete logs past the TTL, skipping
     * job ids the current registry still knows (active or retained).
     */
    void pruneOrphanJobLogs() {
        long now = System.currentTimeMillis();
        java.util.Set<String> known = registry.knownJobIds();
        for (Path root : queue.laneRoots()) {
            Path dir = root.resolve(".nop-ib").resolve("jobs");
            if (!java.nio.file.Files.isDirectory(dir))
                continue;
            try (var stream = java.nio.file.Files.list(dir)) {
                for (Path p : stream.filter(f -> f.toString().endsWith(".log")).toList()) {
                    String name = p.getFileName().toString();
                    String id = name.substring(0, name.length() - ".log".length());
                    if (known.contains(id))
                        continue; // active or retained: owned by JobRegistry.prune()
                    try {
                        if (now - java.nio.file.Files.getLastModifiedTime(p).toMillis() >= JOB_LOG_TTL_MILLIS)
                            java.nio.file.Files.deleteIfExists(p);
                    } catch (java.io.IOException ignored) {
                        // best-effort: a log we cannot stat today is retried next pass
                    }
                }
            } catch (java.io.IOException ignored) {
                // unreadable dir: retry next reaper pass
            }
        }
    }

    /** The one execution path: budget -> override -> injected CLI runner on the job root. */
    private void execute(BuildJob job) {
        // audit IB-A-011 (plan 2602): lane threads are reused across jobs — a prior
        // cancel's interrupt flag must not poison the next job (budget.acquire
        // would fail immediately with InterruptedException). Clearing BEFORE the
        // synchronized(job) block keeps a concurrent cancel (which interrupts this
        // thread again) observable instead of swallowed.
        Thread.interrupted();
        synchronized (job) {
            if (job.state != BuildJob.State.QUEUED)
                return; // cancelled while queued — explicit, not a silent no-op
            // thread is registered BEFORE acquire so a cancel during the budget
            // wait can interrupt this thread; the RUNNING transition itself waits
            // until the budget is actually held (audit IB-A-030: a RUNNING job
            // that is still blocked on a worker permit reported runMs growth with
            // no progress/logTail —观测失真)
            job.thread = Thread.currentThread();
            job.notifyAll();
        }
        // plan 2588: durable per-job log — stdout+stderr tee with stream markers.
        // Job ids recycle after a service restart; a stale log from the previous
        // incarnation must not bleed into this job's logTail diagnostics.
        try {
            java.nio.file.Files.deleteIfExists(job.logFile);
        } catch (java.io.IOException ignored) {
            // best-effort: a stale log is noise, never a build failure
        }
        JobLog jobLog = new JobLog(job.logFile);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        LineTee outTee = new LineTee(buf, jobLog, "[out] ", MAX_PAYLOAD_BYTES, job);
        PrintStream out = new PrintStream(outTee, true, StandardCharsets.UTF_8);
        // stdout carries the --json payload; stderr diagnostics are captured separately
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        LineTee errTee = new LineTee(errBuf, jobLog, "[err] ", MAX_PAYLOAD_BYTES, job);
        PrintStream errOut = new PrintStream(errTee, true, StandardCharsets.UTF_8);
        List<String> allArgs = new ArrayList<>();
        allArgs.add(job.cmd);
        allArgs.add("--json");
        if (job.args != null)
            allArgs.addAll(job.args);
        int perJobWorkers = 0;
        // outcome captured in try/catch; the terminal transition happens in the
        // finally so it publishes atomically with the telemetry record (see below)
        int exitCode = -1;
        Throwable failure = null;
        boolean budgetAcquired = false;
        boolean recordedByExecute = false;
        // telemetry: the CLI verdict (outcome/fallback facts) captured during the
        // service-owned execution, merged into the single service record
        Map<String, Object> cliVerdict = null;
        try {
            perJobWorkers = budget.acquire();
            budgetAcquired = true;
            // audit IB-A-030: RUNNING only once the budget is actually held; a
            // cancel during the acquire window left the job terminal — bail out
            // explicitly instead of executing it
            synchronized (job) {
                if (job.state != BuildJob.State.QUEUED)
                    return; // cancelled while waiting for the budget
                job.state = BuildJob.State.RUNNING;
                job.startedAt = System.currentTimeMillis();
                // IB-FIX-6: seed the watchdog clock at the moment execution begins
                job.lastActivityNanos = System.nanoTime();
                job.notifyAll(); // plan 2588 wakeup: QUEUED→RUNNING wakes long-poll
            }
            // plan 2583: the per-job worker budget travels as an explicit parameter.
            // telemetry: mark this thread as service-owned so the CLI bridge hands
            // its verdict here instead of writing a second record.
            io.nop.ib.cli.RunTelemetryBridge.enterServiceJob();
            int code;
            try {
                code = cli.run(allArgs.toArray(new String[0]),
                        engineFor(job.repoRoot), job.repoRoot, out, errOut, perJobWorkers);
                cliVerdict = io.nop.ib.cli.RunTelemetryBridge.takeServiceJobVerdict();
                exitCode = code;
            } finally {
                io.nop.ib.cli.RunTelemetryBridge.exitServiceJob();
            }
        } catch (Throwable e) {
            // IB-FIX-1 (2026-12-06): catch Throwable, not Exception. An Error raised on the
            // lane thread (notably OutOfMemoryError from an unbounded Maven-output buffer)
            // escaped this handler; the finally block stamped finishedAt but left state
            // RUNNING, so /v1/job/{id} reported "running" forever with a frozen progress and
            // a growing runMs. Observed live: thread "nop-ib-build-<root>" dying with
            // "java.lang.OutOfMemoryError: Java heap space" while the job stayed RUNNING.
            failure = e;
            if (e instanceof Error) {
                // Let the caller's uncaught-error handling still see a fatal Error; the
                // terminal transition below (finally) runs first so the job is not left
                // RUNNING while the error propagates.
            }
        } finally {
            if (budgetAcquired)
                budget.release();
            if (job.finishedAt == 0L)
                job.finishedAt = System.currentTimeMillis();
            byte[] bytes = buf.toByteArray();
            job.payload = new String(bytes, StandardCharsets.UTF_8);
            job.truncated = outTee.isTruncated();
            String stderrText = errBuf.toString(StandardCharsets.UTF_8).trim();
            if (!stderrText.isEmpty())
                job.stderr = stderrText;
            jobLog.close();
            // audit IB-A-016 (plan 2602): a cancelled job's killAll raced a
            // snapshot taken before cli.run spawned its last subprocess — the
            // cancelled job's own execution thread does the final sweep here,
            // while the lane is still held by THIS job (single-threaded lane, so
            // no next-job process can be registered yet).
            if (job.state == BuildJob.State.CANCELLED)
                ProcessTracker.killAll(job.repoRoot);
            // plan 2588: progress facts are O(roots) and overwritten next build;
            // the job itself leaves the long-poll watcher list
            ProgressRegistry.unwatch(job.repoRoot, job);
            // Terminal transition, terminal-history entry and the service telemetry
            // record are published atomically under the job monitor: a submit→await
            // fast path must never observe DONE/FAILED without the telemetry record
            // (reactor-load flake: the lane reached terminal before the caller even
            // called await, which then returned without ever seeing the append).
            // DF-06 (CONC-05): same monitor also covers markCancelled, so a
            // concurrent cancel can never be overwritten with DONE/FAILED.
            synchronized (job) {
                if (!job.isTerminal() && !job.cancelRequested) {
                    job.exit = failure != null ? IbRuntimeConstants.EXIT_FAILED : exitCode;
                    if (failure != null)
                        job.error = String.valueOf(failure);
                    job.state = failure == null && exitCode == IbRuntimeConstants.EXIT_OK
                            ? BuildJob.State.DONE : BuildJob.State.FAILED;
                    recordedByExecute = true;
                }
                if (recordedByExecute)
                    registry.recordTerminal(job);
                // service-level telemetry: the CLI already wrote a bare record (source=cli);
                // this adds the job context a service audit needs — id, lane position,
                // worker budget, coalesce, cancel — while sharing one rolling segment.
                recordServiceTelemetry(job, perJobWorkers, cliVerdict);
                job.notifyAll();
            }
            if (failure instanceof Error) {
                // Let the caller's uncaught-error handling still see a fatal Error, but only
                // after the job is terminal — otherwise the hang reappears.
                throw (Error) failure;
            }
        }
    }

    /**
     * Service-overlay telemetry: one record per completed job, appended to the
     * job's rolling segment. Carries what the CLI cannot know — the job id, queue
     * wait, worker budget and coalesce/cancel facts — so a service-effectiveness
     * audit can answer "did queueing/budgeting waste capacity on this project?".
     * Best-effort: telemetry never fails a job.
     */
    private void recordServiceTelemetry(BuildJob job, int workers, Map<String, Object> cliVerdict) {
        try {
            // start from the CLI verdict (outcome/fallback/exit from the actual run)
            // so the service record answers "did it go to Maven" too; the job fields
            // below overwrite with authoritative service facts
            Map<String, Object> r = cliVerdict != null ? new LinkedHashMap<>(cliVerdict)
                    : new LinkedHashMap<>();
            r.put("source", "service");
            r.put("jobId", job.id);
            r.put("projectDir", job.repoRoot.toString());
            r.put("cmd", job.cmd);
            r.put("args", job.args == null ? List.of() : job.args);
            r.put("state", job.state.name().toLowerCase(java.util.Locale.ROOT));
            r.put("exitCode", job.exit);
            r.put("ok", job.state == BuildJob.State.DONE);
            r.put("cancelled", job.state == BuildJob.State.CANCELLED);
            r.put("coalesced", job.coalesced);
            r.put("workers", workers);
            r.put("queueWaitMs", job.startedAt > 0 ? job.startedAt - job.queuedAt : 0);
            r.put("durationMs", job.startedAt > 0 && job.finishedAt > 0
                    ? job.finishedAt - job.startedAt : 0);
            r.put("totalMs", job.finishedAt > 0 ? job.finishedAt - job.queuedAt : 0);
            r.put("startedAt", job.startedAt > 0
                    ? java.time.Instant.ofEpochMilli(job.startedAt).toString() : null);
            if (job.error != null)
                r.put("error", job.error);
            if (job.logFile != null)
                r.put("logPath", job.logFile.toString());
            new RunTelemetry(job.repoRoot).append(r);
        } catch (RuntimeException ignored) {
            // best-effort: telemetry must never fail a job
        }
    }

    /**
     * plan 2588 tee: forwards every byte to the in-memory payload buffer while
     * writing whole lines to the job log with a stream marker — the payload
     * contract stays byte-exact, the log gains readable provenance.
     */
    static final class LineTee extends java.io.OutputStream {
        /**
         * Per-line retention cap. The mirror is already bounded, but the line
         * assembly was not: one unterminated multi-hundred-MB line OOM'd the
         * service (nop-ib.log, ServiceCore$LineTee.flushLine). A job log line is
         * diagnostic text, never payload, so cutting it is safe.
         */
        static final int MAX_LINE_BYTES = 64 * 1024;

        private final ByteArrayOutputStream mirror;
        private final JobLog log;
        private final String marker;
        private final int maxMirrorBytes;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private boolean truncated;
        private boolean lineTruncated;
        /** IB-FIX-6: the job this tee belongs to, so every write refreshes its liveness. */
        private final BuildJob job;

        LineTee(ByteArrayOutputStream mirror, JobLog log, String marker, int maxMirrorBytes) {
            this(mirror, log, marker, maxMirrorBytes, null);
        }

        LineTee(ByteArrayOutputStream mirror, JobLog log, String marker, int maxMirrorBytes,
                BuildJob job) {
            this.mirror = mirror;
            this.log = log;
            this.marker = marker;
            this.maxMirrorBytes = maxMirrorBytes;
            this.job = job;
        }

        boolean isTruncated() {
            return truncated;
        }

        /** test seam: the current (unterminated) line can never exceed the cap. */
        int bufferedLineBytes() {
            return line.size();
        }

        @Override
        public void write(int b) {
            // IB-FIX-6: any byte from the build is proof of life for the watchdog
            if (job != null)
                job.lastActivityNanos = System.nanoTime();
            if (mirror.size() < maxMirrorBytes)
                mirror.write(b);
            else
                truncated = true;
            if (b == '\n') {
                flushLine();
            } else if (line.size() < MAX_LINE_BYTES) {
                line.write(b);
            } else {
                lineTruncated = true;
            }
        }

        @Override
        public void write(byte[] src, int off, int len) {
            // F-part5-01: PrintStream routes real output through this bulk path —
            // it must refresh liveness exactly like write(int) does.
            if (job != null)
                job.lastActivityNanos = System.nanoTime();
            int rem = maxMirrorBytes - mirror.size();
            if (rem > 0) {
                int take = Math.min(len, rem);
                mirror.write(src, off, take);
                if (take < len)
                    truncated = true;
            } else if (len > 0) {
                truncated = true;
            }
            int start = off;
            for (int i = off; i < off + len; i++)
                if (src[i] == '\n') {
                    appendLineBytes(src, start, i - start);
                    flushLine();
                    start = i + 1;
                }
            if (start < off + len)
                appendLineBytes(src, start, off + len - start);
        }

        private void appendLineBytes(byte[] src, int off, int len) {
            int room = MAX_LINE_BYTES - line.size();
            if (room > 0)
                line.write(src, off, Math.min(room, len));
            if (len > room)
                lineTruncated = true;
        }

        private void flushLine() {
            String text = line.toString(StandardCharsets.UTF_8).trim();
            boolean cut = lineTruncated;
            line.reset();
            lineTruncated = false;
            if (cut)
                text = text + " ...[line truncated at " + MAX_LINE_BYTES + " bytes]";
            if (!text.isEmpty())
                log.line(marker, text);
        }

        @Override
        public void close() {
            flushLine();
        }
    }

    /** Blocks until the job leaves RUNNING/QUEUED (wait=true handler path). */
    public BuildJob await(BuildJob job) {
        synchronized (job) {
            while (job.state == BuildJob.State.QUEUED || job.state == BuildJob.State.RUNNING) {
                try {
                    job.wait(60_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return job;
                }
            }
        }
        return job;
    }

    /**
     * plan 2588 long-poll wait: blocks up to {@code waitMs} (segmented waits on
     * the job monitor) until the job reaches a terminal state. Wakeup points:
     * terminal finally, QUEUED cancel (plan 2583), QUEUED→RUNNING transition
     * and progress updates (both new in plan 2588).
     */
    public void waitForChange(BuildJob job, long waitMs) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, waitMs));
        synchronized (job) {
            while (!job.isTerminal()) {
                long leftNanos = deadlineNanos - System.nanoTime();
                if (leftNanos <= 0L)
                    return;
                long leftMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(leftNanos));
                try {
                    job.wait(Math.min(leftMs, 1000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * plan 2588: intermediate long-poll state with the position in the lane.
     * queueAhead counts same-root jobs still queued ahead of this one (lane is
     * FIFO by queuedAt); aheadIds/runningJobId give a waiting agent the concrete
     * "who is ahead / who is running" view (2026-11-22 audit gaps 2/3).
     */
    public Map<String, Object> pendingSnapshot(BuildJob job, long waitedMs) {
        int queueAhead = 0;
        List<String> aheadIds = new ArrayList<>();
        String runningJobId = null;
        long jobSeq = seqOf(job);
        for (BuildJob j : registry.all()) {
            if (!j.repoRoot.equals(job.repoRoot))
                continue;
            if (j.state == BuildJob.State.RUNNING && runningJobId == null)
                runningJobId = j.id;
            else if (j.state == BuildJob.State.QUEUED && seqOf(j) < jobSeq) {
                queueAhead++;
                aheadIds.add(j.id);
            }
        }
        return job.pendingSnapshot(queueAhead, aheadIds, runningJobId, waitedMs);
    }

    /**
     * lane order tie-break: queuedAt can tie within one millisecond.
     *
     * <p>IB-FIX-5 (2026-12-06): ids are now {@code job-<incarnation>-<seq>}, so the sequence is
     * the <em>last</em> dash-separated segment, not everything after {@code "job-"}. Parsing
     * the old way would throw for every id anddegrade the tie-break to MAX_VALUE, silently
     * destroying queue ordering. Both shapes are accepted so a persisted/legacy id still
     * orders correctly.
     */
    // package-private so TestJobIdIncarnation can pin both id shapes (IB-FIX-5 guard)
    static long seqOf(BuildJob job) {
        String id = job.id == null ? "" : job.id;
        int dash = id.lastIndexOf('-');
        if (dash < 0)
            return Long.MAX_VALUE;
        try {
            return Long.parseLong(id.substring(dash + 1));
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    public BuildJob job(String id) {
        return registry.get(id);
    }

    /** Package-private: pins seed the registry directly. */
    JobRegistry registry() {
        return registry;
    }

    /**
     * plan 2588: QUEUED cancel stays a registry no-op wake; RUNNING cancel is
     * collaborative — kill the root's whole registered process tree (children
     * first via descendants(), then the direct child), interrupt the job
     * thread, and mark the job CANCELLED with exit=-1 and a fail-loud log
     * record. Terminal jobs answer {@code already-terminal}.
     */
    public String cancel(String id) {
        BuildJob job = registry.get(id);
        if (job == null)
            return "unknown-job";
        if (job.state == BuildJob.State.RUNNING) {
            // plan 2602 flake fix: publish the cancel intent BEFORE the slow
            // process-tree kill. Otherwise the killed child can make cli.run
            // return normally and execute() would write FAILED (job not yet
            // terminal) before markCancelled ran — CANCELLED overwritten.
            synchronized (job) {
                job.cancelRequested = true;
                job.notifyAll();
            }
            int killed = ProcessTracker.killAll(job.repoRoot);
            // DF-06: mark CANCELLED under synchronized(job) BEFORE interrupting
            // the lane thread so the interrupted thread always observes
            // isTerminal()==true and can never race to write FAILED/DONE.
            registry.markCancelled(job, killed);
            Thread t = job.thread;
            if (t != null)
                t.interrupt();
            return "cancelled";
        }
        String result = registry.cancel(job);
        if (result == null)
            ProgressRegistry.unwatch(job.repoRoot, job);
        // null = queued-cancel success — normalize before the HTTP layer
        // (Map.of(value=null) throws NPE; live audit 2026-11-22: every QUEUED
        // cancel over HTTP answered 500-NPE while actually succeeding)
        return result == null ? "cancelled" : result;
    }

    public List<Map.Entry<String, Integer>> queueSnapshot() {
        List<Map.Entry<String, Integer>> out = new ArrayList<>();
        Map<Path, Integer> seen = new LinkedHashMap<>();
        for (BuildJob j : registry.all()) {
            seen.merge(j.repoRoot, 0, (a, b) -> a);
            if (j.state == BuildJob.State.QUEUED || j.state == BuildJob.State.RUNNING)
                seen.merge(j.repoRoot, 1, Integer::sum);
        }
        for (Map.Entry<Path, Integer> e : seen.entrySet())
            out.add(Map.entry(e.getKey().toString(), e.getValue()));
        return out;
    }

    /**
     * wave 11 observability: per-lane queue facts. depth counts jobs still
     * WAITING (the running one excluded), runningCmd is the cmd executing now
     * or null when the lane is idle. Roots union registry history with live
     * lanes so finished-work roots still show as idle lanes.
     */
    public List<Map<String, Object>> queueLanes() {
        Map<Path, Boolean> roots = new LinkedHashMap<>();
        for (BuildJob j : registry.all())
            roots.put(j.repoRoot, Boolean.TRUE);
        for (Path p : queue.laneRoots())
            roots.putIfAbsent(p, Boolean.TRUE);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Path root : roots.keySet()) {
            Map<String, Object> lane = new LinkedHashMap<>();
            lane.put("root", root.toString());
            lane.put("depth", queue.queuedDepth(root));
            lane.put("runningCmd", queue.runningCmd(root));
            BuildJob running = queue.runningJob(root);
            if (running != null)
                lane.put("runningJobId", running.id);
            lane.put("pending", queue.pending(root));
            out.add(lane);
        }
        return out;
    }

    /**
     * wave 11 observability: the most recent {@code limit} jobs (default
     * {@link #DEFAULT_JOBS_LIMIT}), newest submission first, as compact
     * summaries — no payloads. plan 2588: optional state filter
     * (queued|running|done|failed|cancelled; null = all).
     */
    /**
     * 2026-11-22: the answer merges the durable per-root history
     * ({@code .nop-ib/history.jsonl}, survives restarts) with the in-memory
     * registry (in-memory wins on id collision — it carries payload/stderr).
     * Newest first; state filter applies to the merged view.
     */
    public List<Map<String, Object>> recentJobs(int limit, String stateFilter) {
        return recentJobs(limit, stateFilter, null);
    }

    /** 2026-11-22: optional projectDir filter (multi-agent shared service). */
    public List<Map<String, Object>> recentJobs(int limit, String stateFilter, String projectDir) {
        if (limit <= 0)
            limit = DEFAULT_JOBS_LIMIT;
        limit = Math.min(limit, MAX_JOBS_LIMIT);
        Map<String, Map<String, Object>> merged = new java.util.LinkedHashMap<>();
        for (Map<String, Object> h : registry.terminalHistory())
            merged.put(String.valueOf(h.get("id")), h);
        List<BuildJob> all = new ArrayList<>(registry.all());
        // queuedAt can tie within one millisecond — break ties by id sequence so
        // "newest first" is total (registry.values() order is arbitrary)
        all.sort((a, b) -> {
            int byTime = Long.compare(b.queuedAt, a.queuedAt);
            return byTime != 0 ? byTime : b.id.compareTo(a.id);
        });
        for (BuildJob j : all)
            merged.put(j.id, j.summary());
        List<Map<String, Object>> sorted = new ArrayList<>(merged.values());
        sorted.sort((a, b) -> {
            long ta = asLong(a.get("queuedAt"));
            long tb = asLong(b.get("queuedAt"));
            int byTime = Long.compare(tb, ta);
            return byTime != 0 ? byTime
                    : String.valueOf(b.get("id")).compareTo(String.valueOf(a.get("id")));
        });
        List<Map<String, Object>> out = new ArrayList<>();
        // F-part5-03: normalize like submit() so symlink/relative queries match the
        // canonical repo root the jobs are recorded under; an unresolvable dir
        // cannot match any job.
        Path filterRoot = null;
        if (projectDir != null && !projectDir.isBlank()) {
            try {
                filterRoot = IbEngine.discoverRepoRoot(Path.of(projectDir)).toRealPath();
            } catch (Exception e) {
                return List.of();
            }
        }
        for (Map<String, Object> j : sorted) {
            if (stateFilter != null
                    && !stateFilter.equals(j.get("state")))
                continue;
            if (filterRoot != null) {
                Object pd = j.get("projectDir");
                String pds = pd == null ? "" : pd.toString();
                if (!filterRoot.toString().equals(pds))
                    continue;
            }
            if (out.size() >= limit)
                break;
            out.add(j);
        }
        return out;
    }

    private static long asLong(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    /** Old signature kept: no state filter. */
    public List<Map<String, Object>> recentJobs(int limit) {
        return recentJobs(limit, null);
    }

    /**
     * Execution telemetry for one project root (the rolling durable record): the
     * newest {@code limit} records plus an effectiveness summary. Unlike
     * {@link #recentJobs} (in-memory, lost on restart), this survives restarts
     * because it reads the on-disk segments. {@code null} root returns the
     * summary shape empty.
     */
    public Map<String, Object> telemetry(Path root, int limit) {
        RunTelemetry telemetry = new RunTelemetry(root);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectDir", root.toString());
        out.put("records", telemetry.tail(limit <= 0 ? DEFAULT_JOBS_LIMIT : Math.min(limit, MAX_JOBS_LIMIT)));
        out.put("summary", telemetry.summary());
        return out;
    }

    /**
     * LRU access is guarded — the eviction callback reads queue depth; each hit
     * refreshes the idle clock used by {@link #reapIdleEngines()}.
     * Package-private for pins.
     */
    synchronized IbEngine engineFor(Path root) {
        lastAccess.put(root, clock.getAsLong());
        IbEngine e = engines.get(root);
        if (e == null) {
            e = new IbEngine(root);
            engines.put(root, e);
            // DF-14 (AR-10): evict oldest EVICTABLE idle entry (not just eldest,
            // which stalled eviction whenever eldest happened to be busy).
            if (engines.size() > MAX_CACHED_ENGINES) {
                Iterator<Map.Entry<Path, IbEngine>> it = engines.entrySet().iterator();
                while (it.hasNext() && engines.size() > MAX_CACHED_ENGINES) {
                    Path candidate = it.next().getKey();
                    if (!candidate.equals(root) && isEvictable(candidate)) {
                        it.remove();
                        lastAccess.remove(candidate);
                    }
                }
            }
        }
        return e;
    }

    /**
     * wave 11 item 3 (resource recycling): drop engines idle beyond
     * {@code nop.ib.engineIdleTtlMillis} (default 30 minutes). Guarded by the
     * same {@link #isEvictable} rule as LRU eviction — a root with queued or
     * running jobs keeps its engine (a second instance would fork its own
     * caches). Removal is lossless: all build state lives in the project's
     * {@code .nop-ib/} directory, so the next request cold-loads an identical
     * engine. @return the number of engines reaped. Package-private for pins.
     */
    synchronized int reapIdleEngines() {
        long now = clock.getAsLong();
        // audit IB-A-029 adjudication (plan 2602 v2): the TTL stays on the
        // injected wall clock — the clock is the testability seam (pinned by
        // TestEngineIdleReap) and NTP step risk is watch-only (isEvictable
        // already guards against premature eviction of busy roots)
        int removed = 0;
        Iterator<Map.Entry<Path, IbEngine>> it = engines.entrySet().iterator();
        while (it.hasNext()) {
            Path root = it.next().getKey();
            Long last = lastAccess.get(root);
            if (last != null && now - last >= engineIdleTtlMillis && isEvictable(root)) {
                it.remove();
                lastAccess.remove(root);
                removed++;
            }
        }
        return removed;
    }

    /** synchronized (plan 2583): engines.size() reads the guarded LRU map. */
    public synchronized Map<String, Object> health() {
        reapIdleEngines();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", IbRuntimeConstants.VERSION);
        m.put("cores", cores);
        m.put("workerBudget", budget.permits);
        // plan 2699 D3/D4: effective defaults visible without reading code.
        // workerBudgetDefault = max(2, ceil(cores/2)); compression floor 1
        // (per-job <= permits, never raises); forkMaxHeap is HEAP-only.
        m.put("workerBudgetDefault", Math.max(2, (cores + 1) / 2));
        m.put("forkMaxHeap", System.getProperty("nop.ib.forkMaxHeap", "1g"));
        m.put("activeJobs", budget.activeJobs());
        m.put("pendingTotal", queue.pendingTotal());
        // wave 11 item 3 observability
        m.put("engines", engines.size());
        Runtime rt = Runtime.getRuntime();
        m.put("heapUsedMb", (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0));
        m.put("uptimeMs", clock.getAsLong() - startedAtMillis);
        // resource face: where the worker budget is being spent and what is left
        List<Map<String, Object>> lanes = queueLanes();
        int lanesRunning = 0;
        for (Map<String, Object> lane : lanes) {
            if (lane.get("runningCmd") != null)
                lanesRunning++;
        }
        Map<String, Object> resources = new LinkedHashMap<>();
        resources.put("workerPermitsInUse", budget.activeJobs());
        resources.put("workerPermitsFree", Math.max(0, budget.permits - budget.activeJobs()));
        resources.put("lanesRunning", lanesRunning);
        resources.put("jobsQueuedTotal", Math.max(0, queue.pendingTotal() - lanesRunning));
        resources.put("serviceThreads", Thread.activeCount());
        resources.put("heapMaxMb", rt.maxMemory() / (1024.0 * 1024.0));
        double load = java.lang.management.ManagementFactory.getOperatingSystemMXBean()
                .getSystemLoadAverage();
        if (load >= 0)
            resources.put("systemLoadAverage", load);
        m.put("resources", resources);
        // plan 2609 W2: single-source timeouts, published for the ib-run client
        m.put("timeouts", io.nop.ib.runtime.IbTimeouts.toMap());
        // per-lane live facts (root / runningCmd / runningJobId / depth / pending)
        m.put("lanes", lanes);
        return m;
    }
}
