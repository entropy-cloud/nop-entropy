package io.nop.ib.cli;

import io.nop.ib.NopIbUsageException;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.service.BuildJob;
import io.nop.ib.service.ServiceCore;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Wave 10 HTTP access (design 07 IB-S2/S5): loopback-only JDK HttpServer.
 * Callers POST {@code /v1/run {"projectDir","cmd","args","wait"}} and get the
 * same JSON contract the CLI prints — the service core funnels everything
 * through {@code NopIbMain.run}, so there is no second execution semantics.
 * {@code wait=true} (default) awaits the job inside the handler; the handler
 * pool is fixed with a floor above the queue face so long builds never starve
 * the read endpoints (/v1/queue, /v1/health).
 */
public final class ServeHttp {
    public static final int DEFAULT_PORT = 8188;
    public static final int HANDLER_THREADS = 16;
    /** plan 2588: dedicated long-poll pool; read endpoints stay on the main pool. */
    public static final int LONG_POLL_THREADS = 4;
    /** DF-14 (AR-11/CONC-11): dedicated pool for blocking wait=true /v1/run waiters so read endpoints never starve. */
    public static final int RUN_WAIT_THREADS = 32;
    private static final long MAX_LOG_TAIL_SCAN_BYTES = 2L * 1024 * 1024;
    /**
     * plan 2588 (user adjudication 2026-11-21): waitMs is minute-level by
     * default — absent = block up to 1 minute (AI tool calls default to a
     * 120s read timeout, so the server must return well inside it); the upper
     * clamp is 5 minutes, covering a typical check/compile in one blocking
     * call. waitMs=0 stays a pure snapshot. logTail clamp.
     */
    public static final long MAX_WAIT_MS = 300_000L;
    public static final long DEFAULT_WAIT_MS = 60_000L;
    public static final int MAX_LOG_TAIL = 500;

    private ServeHttp() {
    }

    /** Starts the HTTP server and returns a closeable handle for clean teardown in tests/embedders (DF-14). */
    public static AutoCloseable start(ServiceCore core, int port,
                                      java.io.PrintStream out, java.io.PrintStream err) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 64);
        ExecutorService pool = Executors.newFixedThreadPool(HANDLER_THREADS, r -> {
            Thread t = new Thread(r, "nop-ib-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(pool);
        ExecutorService longPoll = Executors.newFixedThreadPool(LONG_POLL_THREADS, r -> {
            Thread t = new Thread(r, "nop-ib-longpoll");
            t.setDaemon(true);
            return t;
        });
        ExecutorService runWait = Executors.newFixedThreadPool(RUN_WAIT_THREADS, r -> {
            Thread t = new Thread(r, "nop-ib-run-wait");
            t.setDaemon(true);
            return t;
        });
        java.util.concurrent.Semaphore longPollPermits = new java.util.concurrent.Semaphore(LONG_POLL_THREADS);
        server.createContext("/v1/run", ex -> {
            try {
                handleRunAsync(core, ex, runWait, err);
            } catch (Exception e) {
                err.println("http handler error: " + e);
                e.printStackTrace(err);
                try {
                    reply(ex, 500, Map.of("error", String.valueOf(e)));
                } catch (IOException ignored) {
                    // headers already sent
                }
                ex.close();
            }
        });
        server.createContext("/v1/jobs", ex -> safe(ex, err, () -> handleJobs(core, ex)));
        server.createContext("/v1/telemetry", ex -> safe(ex, err, () -> handleTelemetry(core, ex)));
        server.createContext("/v1/queue", ex -> safe(ex, err, () -> handleQueue(core, ex)));
        server.createContext("/v1/health", ex -> safe(ex, err, () -> handleHealth(core, ex)));
        server.createContext("/v1/job", ex -> {
            try {
                handleJob(core, ex, longPoll, longPollPermits);
            } catch (Exception e) {
                err.println("http handler error: " + e);
                e.printStackTrace(err);
                try {
                    reply(ex, 500, Map.of("error", String.valueOf(e)));
                } catch (IOException ignored) {
                    // headers already sent
                }
                ex.close();
            }
        });
        server.createContext("/v1/help", ex -> safe(ex, err, () -> handleHelp(ex)));
        server.start();
        Map<String, Object> hello = new LinkedHashMap<>();
        hello.put("event", "hello");
        hello.put("mode", "http");
        hello.put("port", port);
        hello.put("bind", "127.0.0.1");
        hello.put("health", "http://127.0.0.1:" + port + "/v1/health");
        out.println(JsonOut.write(hello));
        return () -> {
            server.stop(0);
            pool.shutdownNow();
            longPoll.shutdownNow();
            runWait.shutdownNow();
        };
    }

    public static int serve(ServiceCore core, int port, java.io.PrintStream out, java.io.PrintStream err) {
        try {
            start(core, port, out, err);
            return Commands.EXIT_OK; // blocked in server.start() daemon threads
        } catch (IOException e) {
            err.println("serve --http failed to bind 127.0.0.1:" + port + ": " + e);
            return Commands.EXIT_FAILED;
        }
    }

    private interface Thunk {
        void run() throws IOException;
    }

    private static void safe(HttpExchange ex, java.io.PrintStream err, Thunk t) throws IOException {
        try {
            t.run();
        } catch (Exception e) {
            // full stack: toString-only made NPEs were undiagnosable (2026-11-22 live audit)
            err.println("http handler error: " + e);
            e.printStackTrace(err);
            reply(ex, 500, Map.of("error", String.valueOf(e)));
        } finally {
            ex.close();
        }
    }

    // ---- endpoints -------------------------------------------------------

    /**
     * GET /v1/help — machine-readable self-description so any AI/program can
     * integrate with zero prior knowledge (complements the packaged README).
     */
    static void handleHelp(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            reply(ex, 405, Map.of("error", "GET only"));
            return;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("service", "nop-ib");
        m.put("desc", "stateless incremental build & test service for Maven projects; "
                + "per-project serial lane + cross-project CPU-budgeted parallelism");
        m.put("run", Map.of(
                "method", "POST /v1/run",
                "body", Map.of("projectDir", "repo root | module dir | symlink (normalized to one lane)",
                        "cmd", "status|plan|explain|compile|test|check|model|clean|mvn|classpath",
                        "args", "CLI arg list, e.g. [\"--paths\",\"src/Foo.java\",\"--json\"]",
                        "wait", "true (blocking) | false (returns job id)",
                        "clientRequestId", "optional idempotency key; a retry with the same "
                                + "(projectDir, clientRequestId) returns the existing job "
                                + "with replayed:true instead of queueing again")));
        m.put("coalescing", "a submission identical (projectDir+cmd+args) to a QUEUED (not yet "
                + "started) job coalesces onto it: replayed:true + coalesced:true — the queued "
                + "job executes against the latest source, so the coalesced agent gets the "
                + "same up-to-date result instead of paying the build twice. A RUNNING job "
                + "never absorbs submissions: the identical command re-enqueues and, if "
                + "nothing changed meanwhile, hits the test cache on the fast path");
        m.put("endpoints", Map.of(
                "GET /v1/job/{id}", "job result: {state, exit, payload, stderr, logPath}; "
                        + "optional waitMs=N (absent=60s default; 0=pure snapshot; clamp 300000; "
                        + "long poll: returns HTTP 200 intermediate "
                        + "{id,state,phase:queued|running,queueAhead,queueAheadIds?,runningJobId?,"
                        + "cmd,queueWaitMs?|runMs?,elapsedMs,progress?,logPath,waitedMs} — never an "
                        + "error; loop until terminal) and logTail=N (0..500 lines of the job log; "
                        + "logTail/progress appear only when THIS job is running, never while queued)",
                "GET /v1/jobs?limit=N&state=S&projectDir=P", "recent job summaries (exit/durationMs); "
                        + "state filters queued|running|done|failed|cancelled; projectDir filters by repo root; "
                        + "running jobs add phase (maven-delegate/test/compile) and resource "
                        + "(childProcesses/pids of the job's live child JVMs)",
                "GET /v1/queue", "per-project lanes: {root, depth, runningCmd, runningJobId, "
                        + "pending}; depth = QUEUED-only count (excludes the running job); "
                        + "pending = running + queued total; runningJobId links to /v1/job/{id}",
                "GET /v1/telemetry?projectDir=P&limit=N", "DURABLE per-project execution record "
                        + "(survives restart): newest N run records {projectDir, cmd, args, "
                        + "durationMs, queueWaitMs, exitCode, outcome:fast-path|maven-delegation|fallback, "
                        + "fallbackReason, modulesFast/modulesDelegated, jobId, workers, coalesced, logPath} "
                        + "plus summary {total, byOutcome, byCmd, failures, fallbacks, avgDurationMs, "
                        + "maxDurationMs} — the endpoint to answer \"was ib effective?\"",
                "GET /v1/health", "service vitals + resources (workerPermitsInUse/Free, "
                        + "lanesRunning, jobsQueuedTotal, serviceThreads, heapMaxMb, "
                        + "systemLoadAverage) + per-lane live facts",
                "DELETE /v1/job/{id}", "cancel a QUEUED or RUNNING job — running cancel kills "
                        + "the registered child process tree (descendants first) and marks the "
                        + "job cancelled (exit=-1); terminal jobs return 409 already-terminal"));
        m.put("exitCodes", Map.of("0", "ok", "1", "build/test failed", "3", "usage/config error",
                "6", "partial", "75", "fallback Maven process timeout"));
        m.put("semantics", List.of(
                "fallback.reason non-null = this round ran real Maven (and why)",
                "cached:true = test cache hit (tests did NOT execute); --force escapes",
                "compiled:true|false|\"skipped\" = test pre-compile state (--no-compile disables)",
                "failFast/partial:true = --fail-fast stopped after first failure (exit 1, never cached)",
                "tasks:[{name,kind:skipped|executed|failed}] = declared codegen task outcomes"));
        m.put("queueing", Map.of(
                "model", "one serial lane per project (same project FIFO-queues) + "
                        + "cross-project parallelism within a global worker budget (cores/2)",
                "capacity", "max 32 queued jobs per project lane; overflow answers HTTP 429 (new submissions "
                + "are rejected, queued ones are NEVER dropped — waiting agents must not see their job vanish). "
                + "The 429 body carries queueDepth/queueLimit (plan 2609 W5): back off, then retry "
                + "with the SAME clientRequestId so the retry is idempotent",
                "agentEtiquette", "a queued job's snapshot shows queueAhead/queueAheadIds/"
                        + "runningJobId — keep polling GET /v1/job/{id}?waitMs=N until terminal; "
                        + "do NOT resubmit (use clientRequestId to make retries idempotent)",
                "elapsedFields", "queueWaitMs = time spent queued; runMs = execution time so far; "
                        + "elapsedMs = time since submit (both phases)",
                "history", "terminal job statuses are retained IN MEMORY: last 100 across all "
                        + "projects, queryable via GET /v1/jobs — check it before submitting to "
                        + "gauge lane congestion and typical durations (memory-only: a service "
                        + "restart clears it)",
                "modelRefreshCost", "model refresh runs several full Maven subprocess passes: "
                        + "~10s on a small single-module project, minutes on a large reactor, and "
                        + "can stretch much longer when other Maven processes compete for the "
                        + "machine — plan its lane time accordingly"));
        m.put("tasksDeclaration", Map.of(
                "file", "nop-ib.tasks.json (repo root or any module basedir; module-level same-name overrides root-level)",
                "shape", "[{name, trigger: before-compile|after-compile, inputs:[glob], outputs:[glob], "
                        + "exec:{type: java|xscript, mainClass, script?, arguments?, classpathScope: compile|runtime|test(default)}}]",
                "note", "codegen runs on the ib fast path; fingerprints live under target/nop-ib/tasks (mvn clean removes)"));
        m.put("onboarding", List.of(
                "start service: <dist>/bin/start.sh",
                "refresh & index via HTTP facade: <dist>/bin/ib-run --dir <project root> model refresh && <dist>/bin/ib-run --dir <project root> model index",
                "then use <dist>/bin/ib-run check/test/compile or POST /v1/run with projectDir"));
        m.put("mvnPassthrough", "cmd=mvn, whitelist goals: install|package|clean|dependency:*|surefire:* "
                + "(same lane, exit code passthrough; others rejected with exit 3)");
        reply(ex, 200, m);
    }

    static void handleRun(ServiceCore core, HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            reply(ex, 405, Map.of("error", "POST only"));
            return;
        }
        String body;
        try {
            // plan 2583: read-side cap — readAllBytes on an unbounded body let a
            // single request OOM the service before any size check ran
            body = readBodyLimited(ex, ServiceCore.MAX_PAYLOAD_BYTES);
        } catch (IOException e) {
            // the exception text (message + class) IS the 413 diagnostic
            // payload — this handler has no logger parameter; the safe()
            // wrapper prints full traces for handler-level errors
            reply(ex, 413, Map.of("error", String.valueOf(e)));
            return;
        }
        Map<String, Object> req;
        try {
            req = JsonIn.readAsMap(body);
        } catch (Exception e) {
            reply(ex, 400, Map.of("error", "unparseable JSON body"));
            return;
        }
        String projectDir = str(req.get("projectDir"));
        String cmd = str(req.get("cmd"));
        if (projectDir == null || cmd == null) {
            reply(ex, 400, Map.of("error", "projectDir and cmd are required"));
            return;
        }
        List<String> args = new ArrayList<>();
        Object rawArgs = req.get("args");
        if (rawArgs instanceof List<?> l)
            for (Object o : l)
                args.add(String.valueOf(o));
        boolean wait = !Boolean.FALSE.equals(req.get("wait"));
        // plan 2588: optional idempotency key — AI-side timeout retries with the
        // same key hit the existing job instead of queueing a duplicate build
        String clientRequestId = str(req.get("clientRequestId"));

        BuildJob job;
        try {
            job = core.submit(projectDir, cmd, args, wait, clientRequestId);
        } catch (NopIbUsageException | IllegalArgumentException e) {
            reply(ex, 400, Map.of("error", String.valueOf(e)));
            return;
        } catch (io.nop.ib.service.QueueFullException e) {
            // plan 2609 W5: observable backpressure — depth/limit in the body
            reply(ex, 429, Map.of("error", String.valueOf(e),
                    "queueDepth", e.getQueueDepth(), "queueLimit", e.getQueueLimit()));
            return;
        } catch (IllegalStateException e) {
            reply(ex, 429, Map.of("error", String.valueOf(e)));
            return;
        }
        if (wait)
            core.await(job);
        writeRunResponse(core, ex, job);
    }

    /**
     * DF-14 (AR-11/CONC-11): offloads blocking {@code wait=true} awaits from the
     * main HTTP handler pool onto {@code runWait} so read/health/cancel endpoints
     * are never starved during concurrent builds.
     */
    private static void handleRunAsync(ServiceCore core, HttpExchange ex, ExecutorService runWait,
                                       java.io.PrintStream err) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            replyAndClose(ex, 405, Map.of("error", "POST only"));
            return;
        }
        String body;
        try {
            body = readBodyLimited(ex, ServiceCore.MAX_PAYLOAD_BYTES);
        } catch (IOException e) {
            replyAndClose(ex, 413, Map.of("error", String.valueOf(e)));
            return;
        }
        Map<String, Object> req;
        try {
            req = JsonIn.readAsMap(body);
        } catch (Exception e) {
            replyAndClose(ex, 400, Map.of("error", "unparseable JSON body"));
            return;
        }
        String projectDir = str(req.get("projectDir"));
        String cmd = str(req.get("cmd"));
        if (projectDir == null || cmd == null) {
            replyAndClose(ex, 400, Map.of("error", "projectDir and cmd are required"));
            return;
        }
        List<String> args = new ArrayList<>();
        Object rawArgs = req.get("args");
        if (rawArgs instanceof List<?> l) {
            for (Object o : l)
                args.add(String.valueOf(o));
        }
        boolean wait = !Boolean.FALSE.equals(req.get("wait"));
        String clientRequestId = str(req.get("clientRequestId"));

        BuildJob job;
        try {
            job = core.submit(projectDir, cmd, args, wait, clientRequestId);
        } catch (NopIbUsageException | IllegalArgumentException e) {
            replyAndClose(ex, 400, Map.of("error", String.valueOf(e)));
            return;
        } catch (io.nop.ib.service.QueueFullException e) {
            // plan 2609 W5: observable backpressure — depth/limit in the body
            replyAndClose(ex, 429, Map.of("error", String.valueOf(e),
                    "queueDepth", e.getQueueDepth(), "queueLimit", e.getQueueLimit()));
            return;
        } catch (IllegalStateException e) {
            replyAndClose(ex, 429, Map.of("error", String.valueOf(e)));
            return;
        }
        if (!wait || job.isTerminal()) {
            try {
                writeRunResponse(core, ex, job);
            } finally {
                ex.close();
            }
            return;
        }
        runWait.submit(() -> {
            try {
                core.await(job);
                writeRunResponse(core, ex, job);
            } catch (Exception e) {
                err.println("http run-wait error: " + e);
                try {
                    reply(ex, 500, Map.of("error", String.valueOf(e)));
                } catch (IOException ignored) {
                    // client closed
                }
            } finally {
                ex.close();
            }
        });
    }

    private static void writeRunResponse(ServiceCore core, HttpExchange ex, BuildJob job) throws IOException {
        Map<String, Object> snap = job.isTerminal() ? jobSnapshot(job) : core.pendingSnapshot(job, 0);
        if (job.replayed)
            snap.put("replayed", true);
        if (job.coalesced)
            snap.put("coalesced", true);
        reply(ex, 200, snap);
    }

    /**
     * plan 2583: bounded body read — reads at most {@code limit + 1} bytes and
     * rejects with an explicit error when the limit is exceeded (HTTP caller
     * gets 413 from the handleRun guard).
     */
    static String readBodyLimited(HttpExchange ex, int limit) throws IOException {
        byte[] bytes = ex.getRequestBody().readNBytes(limit + 1);
        if (bytes.length > limit)
            throw new IOException("request body exceeds the "
                    + limit + " byte payload limit");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Overload kept for the stdio/test surface: no long polling. */
    static void handleJob(ServiceCore core, HttpExchange ex) throws IOException {
        handleJob(core, ex, null, null);
    }

    /**
     * plan 2588: GET /v1/job/{id}?waitMs=N&logTail=N — long poll with an
     * explicit intermediate state (design 09 §2) or a pure snapshot when
     * waitMs=0 is a pure snapshot; absent waits 60s; DELETE cancels QUEUED and RUNNING jobs.
     */
    static void handleJob(ServiceCore core, HttpExchange ex,
                          java.util.concurrent.ExecutorService longPoll,
                          java.util.concurrent.Semaphore longPollPermits) throws IOException {
        String path = ex.getRequestURI().getPath(); // /v1/job/{id}
        String id = path.substring(path.lastIndexOf('/') + 1);
        BuildJob job = core.job(id);
        if (job == null) {
            replyAndClose(ex, 404, Map.of("error", "unknown job: " + id));
            return;
        }
        String method = ex.getRequestMethod().toUpperCase(java.util.Locale.ROOT);
        if ("DELETE".equals(method)) {
            String result = core.cancel(id);
            if (!"cancelled".equals(result))
                replyAndClose(ex, 409, Map.of("result", result));
            else
                replyAndClose(ex, 200, Map.of("result", "cancelled", "state", "cancelled", "id", id));
            return;
        }
        if (!"GET".equals(method)) {
            replyAndClose(ex, 405, Map.of("error", "GET or DELETE only"));
            return;
        }
        // plan 2588 (user adjudication): absent waitMs = DEFAULT_WAIT_MS (1 min);
        // explicit waitMs=0 stays a pure snapshot; upper clamp 5 minutes
        long waitMs = DEFAULT_WAIT_MS;
        int logTail = 0;
        String query = ex.getRequestURI().getRawQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("waitMs=")) {
                    try {
                        waitMs = Long.parseLong(pair.substring("waitMs=".length()));
                    } catch (NumberFormatException e) {
                        replyAndClose(ex, 400, Map.of("error", "waitMs must be an integer"));
                        return;
                    }
                } else if (pair.startsWith("logTail=")) {
                    try {
                        logTail = Integer.parseInt(pair.substring("logTail=".length()));
                    } catch (NumberFormatException e) {
                        replyAndClose(ex, 400, Map.of("error", "logTail must be an integer"));
                        return;
                    }
                } else if (!pair.isEmpty()) {
                    // closure gate: unknown query params are explicit 400s, never ignored
                    replyAndClose(ex, 400, Map.of("error", "unsupported query parameter: "
                            + pair + " (supported: waitMs, logTail)"));
                    return;
                }
            }
        }
        waitMs = Math.max(0, Math.min(waitMs, MAX_WAIT_MS));
        logTail = Math.max(0, Math.min(logTail, MAX_LOG_TAIL));
        final long fWaitMs = waitMs;
        final int fLogTail = logTail;

        if (job.isTerminal()) {
            // finished job: full result snapshot + requested log tail
            replyAndClose(ex, 200, snapshotWithTail(job, fLogTail));
            return;
        }
        if (fWaitMs <= 0) {
            // pure snapshot for a live job — same field set as the long-poll
            // intermediate state (2026-11-22 audit: waitMs=0 used to answer the
            // bare job snapshot, so pollers without waitMs never saw
            // queueAhead/runningJobId and ib-run showed "running: -")
            Map<String, Object> snap = core.pendingSnapshot(job, 0);
            if (fLogTail > 0 && job.state == BuildJob.State.RUNNING && job.logFile != null) {
                String tail = logTail(job.logFile, fLogTail);
                if (tail != null)
                    snap.put("logTail", tail);
            }
            replyAndClose(ex, 200, snap);
            return;
        }
        // long poll: needs the dedicated pool; without it fall back to snapshot
        if (longPoll == null || longPollPermits == null) {
            replyAndClose(ex, 200, core.pendingSnapshot(job, 0));
            return;
        }
        if (!longPollPermits.tryAcquire()) {
            // pool saturated: return the immediate snapshot, never queue
            replyAndClose(ex, 200, core.pendingSnapshot(job, 0));
            return;
        }
        longPoll.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                core.waitForChange(job, fWaitMs);
                long waited = System.currentTimeMillis() - t0;
                if (job.isTerminal())
                    replyAndClose(ex, 200, snapshotWithTail(job, fLogTail));
                else
                    replyAndClose(ex, 200, core.pendingSnapshot(job, waited));
            } catch (Exception e) {
                try {
                    reply(ex, 500, Map.of("error", String.valueOf(e)));
                } catch (IOException ignored) {
                    // client gone
                }
                ex.close();
            } finally {
                longPollPermits.release();
            }
        });
    }

    /** terminal snapshot plus the requested log tail (≤ {@link #MAX_LOG_TAIL}). */
    private static Map<String, Object> snapshotWithTail(BuildJob job, int logTail) {
        Map<String, Object> snap = jobSnapshot(job);
        if (logTail > 0 && job.logFile != null) {
            String tail = logTail(job.logFile, logTail);
            if (tail != null)
                snap.put("logTail", tail);
        }
        return snap;
    }

    /**
     * Last N lines of the job log, read backward from EOF in bounded chunks
     * (DF-14 / CONC-12: avoids loading multi-hundred-MB logs into heap).
     */
    static String logTail(java.nio.file.Path file, int lines) {
        if (lines <= 0 || file == null || !java.nio.file.Files.isRegularFile(file))
            return null;
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long len = raf.length();
            if (len == 0)
                return "";
            long scanStart = Math.max(0L, len - MAX_LOG_TAIL_SCAN_BYTES);
            long pos = len;
            int foundNewlines = 0;
            byte[] buf = new byte[8192];
            // skip a single trailing newline when counting lines
            boolean trailingNlChecked = false;
            long cutPos = scanStart;
            while (pos > scanStart) {
                int toRead = (int) Math.min(buf.length, pos - scanStart);
                pos -= toRead;
                raf.seek(pos);
                raf.readFully(buf, 0, toRead);
                for (int i = toRead - 1; i >= 0; i--) {
                    if (!trailingNlChecked) {
                        trailingNlChecked = true;
                        if (buf[i] == '\n')
                            continue;
                    }
                    if (buf[i] == '\n') {
                        foundNewlines++;
                        if (foundNewlines >= lines) {
                            cutPos = pos + i + 1;
                            pos = scanStart; // stop outer loop
                            break;
                        }
                    }
                }
            }
            int size = (int) (len - cutPos);
            byte[] tailBytes = new byte[size];
            raf.seek(cutPos);
            raf.readFully(tailBytes);
            String s = new String(tailBytes, StandardCharsets.UTF_8);
            if (s.endsWith("\n"))
                s = s.substring(0, s.length() - 1);
            if (s.endsWith("\r"))
                s = s.substring(0, s.length() - 1);
            return s;
        } catch (IOException e) {
            return null;
        }
    }

    static void handleQueue(ServiceCore core, HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            reply(ex, 405, Map.of("error", "GET only"));
            return;
        }
        // wave 11: each lane is an object {root, depth, runningCmd, pending}
        reply(ex, 200, Map.of("lanes", core.queueLanes()));
    }

    /** wave 11 observability: GET /v1/jobs?limit=N&state=S — recent job summaries. */
    static void handleJobs(ServiceCore core, HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            reply(ex, 405, Map.of("error", "GET only"));
            return;
        }
        // no /v1/jobs/{id} route — an id-suffixed path used to silently answer
        // the whole list (2026-11-22 audit)
        if (!ex.getRequestURI().getPath().equals("/v1/jobs")) {
            replyAndClose(ex, 404, Map.of("error", "unknown endpoint: " + ex.getRequestURI().getPath()
                    + " — use GET /v1/jobs for the list or GET /v1/job/{id} for one job"));
            return;
        }
        int limit = ServiceCore.DEFAULT_JOBS_LIMIT;
        String state = null;
        String projectDir = null;
        java.util.Set<String> allowed = java.util.Set.of("queued", "running", "done", "failed", "cancelled");
        String query = ex.getRequestURI().getRawQuery();
        if (query != null)
            for (String pair : query.split("&")) {
                if (pair.startsWith("limit=")) {
                    try {
                        limit = Integer.parseInt(pair.substring("limit=".length()));
                    } catch (NumberFormatException e) {
                        reply(ex, 400, Map.of("error", "limit must be an integer"));
                        return;
                    }
                } else if (pair.startsWith("state=")) {
                    state = pair.substring("state=".length());
                    if (!allowed.contains(state)) {
                        reply(ex, 400, Map.of("error",
                                "state must be one of " + allowed));
                        return;
                    }
                } else if (pair.startsWith("projectDir=")) {
                    projectDir = URLDecoder.decode(pair.substring("projectDir=".length()), StandardCharsets.UTF_8);
                } else if (!pair.isEmpty()) {
                    reply(ex, 400, Map.of("error", "unsupported query parameter: "
                            + pair + " (supported: limit, state, projectDir)"));
                    return;
                }
            }
        reply(ex, 200, Map.of("jobs", core.recentJobs(limit, state, projectDir)));
    }

    static void handleHealth(ServiceCore core, HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            reply(ex, 405, Map.of("error", "GET only"));
            return;
        }
        reply(ex, 200, core.health());
    }

    /**
     * GET /v1/telemetry?projectDir=P&limit=N — the durable, restart-surviving
     * execution record for one project root: the newest {@code limit} run records
     * plus an effectiveness summary (outcome counts, fail/fallback counts, mean
     * duration). This is the endpoint an audit hits to answer "was ib effective?".
     */
    static void handleTelemetry(ServiceCore core, HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            reply(ex, 405, Map.of("error", "GET only"));
            return;
        }
        int limit = ServiceCore.DEFAULT_JOBS_LIMIT;
        String projectDir = null;
        String query = ex.getRequestURI().getRawQuery();
        if (query != null)
            for (String pair : query.split("&")) {
                if (pair.startsWith("limit=")) {
                    try {
                        limit = Integer.parseInt(pair.substring("limit=".length()));
                    } catch (NumberFormatException e) {
                        reply(ex, 400, Map.of("error", "limit must be an integer"));
                        return;
                    }
                } else if (pair.startsWith("projectDir=")) {
                    projectDir = URLDecoder.decode(pair.substring("projectDir=".length()), StandardCharsets.UTF_8);
                } else if (!pair.isEmpty()) {
                    reply(ex, 400, Map.of("error", "unsupported query parameter: "
                            + pair + " (supported: limit, projectDir)"));
                    return;
                }
            }
        if (projectDir == null || projectDir.isBlank()) {
            reply(ex, 400, Map.of("error", "projectDir is required (the repo root to report on)"));
            return;
        }
        java.nio.file.Path root;
        try {
            root = io.nop.ib.engine.IbEngine.discoverRepoRoot(java.nio.file.Paths.get(projectDir)).toRealPath();
        } catch (Exception e) {
            reply(ex, 400, Map.of("error", "not a Maven project: " + projectDir));
            return;
        }
        reply(ex, 200, core.telemetry(root, limit));
    }

    // ---- helpers ---------------------------------------------------------

    /**
     * payload parsed into JSON when possible (same contract as stdio serve).
     * CLI output is NDJSON (plan line + per-module report lines): single line
     * -> object, multiple lines -> array of objects, unparseable -> raw string.
     */
    static Map<String, Object> jobSnapshot(BuildJob job) {
        Map<String, Object> snap = job.snapshot();
        String payload = job.payload;
        if (payload != null) {
            Object parsed = parseCliOutput(payload);
            snap.put("payload", parsed != null ? parsed : payload);
        }
        if (job.stderr != null)
            snap.put("stderr", job.stderr);
        return snap;
    }

    private static Object parseCliOutput(String payload) {
        // stdout carries non-JSON progress lines too ("[nop-ib] log: ..."):
        // drop bracketed progress lines before the sequence parse
        StringBuilder json = new StringBuilder(payload.length());
        for (String line : payload.split("\n")) {
            if (line.startsWith("[nop-ib]"))
                continue;
            json.append(line).append('\n');
        }
        return JsonIn.silentParseSequence(json.toString());
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static void reply(HttpExchange ex, int code, Map<String, Object> body) throws IOException {
        byte[] bytes = JsonOut.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    /** reply + close for /v1/job, whose handler owns the exchange lifecycle. */
    private static void replyAndClose(HttpExchange ex, int code, Map<String, Object> body) throws IOException {
        reply(ex, code, body);
        ex.close();
    }
}
