/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.ops;

import io.nop.stream.runtime.protocol.JobStatus;
import io.nop.stream.runtime.protocol.JobStatusResponse;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_JOB_ALREADY_HOSTED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_ILLEGAL_HEALTH_TRANSITION;
import io.nop.core.lang.json.JsonTool;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;

import io.nop.stream.core.metrics.StreamMetricsRegistries;
import io.nop.stream.core.util.NopStreamThreadFactory;

/**
 * Item 16 (P-REQ-3/6): the ops HTTP server hosted in the coordinator process
 * (JDK built-in HttpServer — zero new framework dependency for the
 * independent-process runtime).
 *
 * <p>Endpoints (item 16 Phase 3; job lifecycle endpoints arrive with the ops
 * manager in Phase 4):
 * <ul>
 *   <li>{@code GET /metrics} — Prometheus scrape of all {@code nop.stream.*}
 *       meters. Default exposition is Prometheus TextFormat 0.0.4; an
 *       {@code Accept: application/openmetrics-text} header negotiates the
 *       OpenMetrics format.</li>
 *   <li>{@code GET /jobs/{jobId}/checkpoints} — checkpoint overview (counters,
 *       latest duration/size, failure cause) + bounded observation history
 *       (each FAILED/ABORTED entry carries its failure cause).</li>
 * </ul>
 *
 * <p>Explicit-off semantics: constructing with a disabled config and calling
 * {@link #start()} throws {@link IllegalStateException} — the launch path
 * fails fast instead of silently serving nothing. Unknown job ids answer 404
 * with a structured error body; malformed requests answer 400.
 *
 * <p>The Prometheus registry is attached to the process composite registry at
 * server start; meters incremented before attachment are not replayed into it
 * (standard Prometheus member semantics — enable the endpoint before starting
 * jobs to observe counters from zero).
 */
public class StreamOpsHttpServer {

    public static final String CONTENT_TYPE_TEXT_004 = "text/plain; version=0.0.4; charset=utf-8";
    public static final String CONTENT_TYPE_OPENMETRICS = "application/openmetrics-text; version=1.0.0; charset=utf-8";
    public static final String ACCEPT_OPENMETRICS = "application/openmetrics-text";

    private final StreamOpsConfig config;
    private final IOpsJobRegistry jobRegistry;
    /** Optional lifecycle manager — present in multi-job coordinator processes. */
    private final OpsJobManager jobManager;

    /**
     * WI14 (plan 2340): optional task-manager reference for the keyed-state-lite
     * read endpoint ({@code GET /jobs/{jobId}/vertices/{vertexId}/subtasks/{idx}/state}).
     * Null on a JC-only server — that process has no keyed state and the endpoint
     * answers 503, mirroring the /jobs family semantics.
     */
    private final io.nop.stream.runtime.taskmanager.TaskManager taskManager;

    private HttpServer httpServer;
    private java.util.concurrent.ExecutorService httpExecutor;
    /** Dedicated executor for terminal stop (DRAIN/SUSPEND) processing — see start(). */
    private java.util.concurrent.ExecutorService lifecycleExecutor;
    private PrometheusMeterRegistry prometheusRegistry;

    public StreamOpsHttpServer(StreamOpsConfig config, IOpsJobRegistry jobRegistry) {
        this(config, jobRegistry, null, null);
    }

    public StreamOpsHttpServer(StreamOpsConfig config, IOpsJobRegistry jobRegistry,
                               OpsJobManager jobManager) {
        this(config, jobRegistry, jobManager, null);
    }

    public StreamOpsHttpServer(StreamOpsConfig config, IOpsJobRegistry jobRegistry,
                               OpsJobManager jobManager,
                               io.nop.stream.runtime.taskmanager.TaskManager taskManager) {
        this.config = config;
        this.jobRegistry = jobRegistry;
        this.jobManager = jobManager;
        this.taskManager = taskManager;
    }

    public synchronized void start() throws IOException {
        if (httpServer != null) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "StreamOpsHttpServer already started");
        }
        if (!config.isEnabled()) {
            // Explicit-off: never a silent no-op listener (plan guide #24).
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "StreamOpsHttpServer is disabled by config (" + StreamOpsConfig.KEY_ENABLED + "=false); "
                            + "refusing to start an empty server. Enable it or do not construct it.");
        }
        // F-09b: cross-machine exposure REQUIRES a token — a non-loopback ops endpoint
        // without authentication is an unauthenticated job-lifecycle/threaddump/metrics
        // surface; fail fast instead of silently serving.
        if (!config.isLoopbackBind() && !config.isAuthRequired()) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "StreamOpsHttpServer refuses to start: bind address " + config.getBindAddress()
                            + " is not loopback and no auth token is configured. Set "
                            + StreamOpsConfig.KEY_AUTH_TOKEN + " to a secret (required for any "
                            + "non-loopback bind; requests must carry 'Authorization: Bearer <token>').");
        }
        if (config.isMetricsEnabled()) {
            prometheusRegistry = new PrometheusMeterRegistry(
                    io.micrometer.prometheusmetrics.PrometheusConfig.DEFAULT);
            StreamMetricsRegistries.addMember(prometheusRegistry);
        }

        httpServer = HttpServer.create(new InetSocketAddress(config.getBindAddress(), config.getPort()), 0);
        // Audit 2026-12-30 (runtime finding 8): terminal stop (DRAIN/SUSPEND) blocks a
        // worker for up to the whole terminal-savepoint timeout. The 4 shared threads
        // must stay free for /metrics + /jobs + the keyed-state query (Prometheus
        // scraping must not starve exactly during incidents), so lifecycle-heavy
        // stop requests run on a dedicated executor; the documented synchronous
        // response contract (200 + 作业摘要) is unchanged.
        httpExecutor = Executors.newFixedThreadPool(4,
                NopStreamThreadFactory.named("stream-ops-http"));
        lifecycleExecutor = Executors.newFixedThreadPool(2,
                NopStreamThreadFactory.named("stream-ops-lifecycle"));
        httpServer.setExecutor(httpExecutor);
        // F-09b: the auth guard is enforced at EVERY entry point — /metrics, /jobs and
        // the catch-all below (a guard on only some endpoints would be a bypass).
        httpServer.createContext("/metrics", ex -> {
            if (!authorized(ex)) {
                return;
            }
            handleMetrics(ex);
        });
        httpServer.createContext("/jobs", ex -> {
            if (!authorized(ex)) {
                return;
            }
            handleJobs(ex);
        });
        // catch-all: unknown paths answer a structured 404 (the JDK server's
        // built-in 404 is opaque plain text)
        httpServer.createContext("/", ex -> {
            if (!authorized(ex)) {
                return;
            }
            sendError(ex, 404, "NOT_FOUND",
                    "Unknown ops path: " + ex.getRequestURI().getPath()
                            + " (served paths: /metrics, /jobs, /jobs/{jobId}, "
                            + "/jobs/{jobId}/stop, /jobs/{jobId}/checkpoints, /jobs/{jobId}/threaddump, /jobs/{jobId}/vertices/{vertexId}/subtasks/{idx}/state)");
        });
        httpServer.start();
    }

    /**
     * F-09b: minimal bearer-token gate. Active only when a token is configured (always
     * the case for non-loopback binds — enforced at start()); loopback default keeps the
     * zero-auth behavior (back-compat). Missing/wrong credentials answer a structured
     * 401, never a silent pass-through.
     */
    private boolean authorized(HttpExchange exchange) throws IOException {
        if (!config.isAuthRequired()) {
            return true;
        }
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        String expected = "Bearer " + config.getAuthToken();
        // Audit 2026-12-30 (runtime finding 6): constant-time comparison — the plain
        // equals() early-exits on the first mismatched char, letting a network-adjacent
        // attacker recover the token byte-by-byte via response timing on the
        // non-loopback bind face (the one that REQUIRES the token).
        if (header != null && MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                header.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            return true;
        }
        sendError(exchange, 401, "UNAUTHORIZED",
                "Missing or invalid Authorization header (expected 'Authorization: Bearer <token>'; "
                        + "configure the token via " + StreamOpsConfig.KEY_AUTH_TOKEN + ")");
        exchange.close();
        return false;
    }

    public synchronized void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        // Audit 2026-12-30 (runtime finding 5): JDK HttpServer does NOT own the
        // executor set via setExecutor — the pre-fix stop leaked 4 parked daemon
        // threads per stop/start cycle. Shut both pools down with the server.
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
            httpExecutor = null;
        }
        if (lifecycleExecutor != null) {
            lifecycleExecutor.shutdownNow();
            lifecycleExecutor = null;
        }
        if (prometheusRegistry != null) {
            StreamMetricsRegistries.removeMember(prometheusRegistry);
            prometheusRegistry.close();
            prometheusRegistry = null;
        }
    }

    public boolean isRunning() {
        return httpServer != null;
    }

    /** Actual bound port (useful when configured with port 0 for tests). */
    public synchronized int getBoundPort() {
        return httpServer != null ? httpServer.getAddress().getPort() : -1;
    }

    // ==================== /metrics ====================

    private void handleMetrics(HttpExchange exchange) throws IOException {
        try {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "METHOD_NOT_ALLOWED",
                        "Only GET is supported on /metrics");
                return;
            }
            if (prometheusRegistry == null) {
                // Explicit-off, not silent empty output.
                sendError(exchange, 404, "METRICS_DISABLED",
                        "Metrics exposure is disabled by config ("
                                + StreamOpsConfig.KEY_METRICS_ENABLED + "=false)");
                return;
            }
            String accept = exchange.getRequestHeaders().getFirst("Accept");
            boolean openMetrics = accept != null && accept.contains(ACCEPT_OPENMETRICS);
            String body = openMetrics ? prometheusRegistry.scrape(accept) : prometheusRegistry.scrape();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type",
                    openMetrics ? CONTENT_TYPE_OPENMETRICS : CONTENT_TYPE_TEXT_004);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } catch (Exception e) {
            sendError(exchange, 500, "INTERNAL_ERROR", String.valueOf(e));
        } finally {
            exchange.close();
        }
    }

    // WI14 (plan 2340): keyed-state-lite read path
    static final java.util.regex.Pattern STATE_PATH_PATTERN = java.util.regex.Pattern.compile(
            "([^/]+)/vertices/([^/]+)/subtasks/(\\d+)/state");

    /**
     * WI14 (plan 2340): read-only keyed-state snapshot for one running subtask. Only
     * meaningful on a TM-hosted server (the keyed state lives in the TM's operator
     * chain); a JC-only server answers 503, mirroring the /jobs family semantics.
     * No write-back (queryable-state-lite ruling).
     */
    private void handleKeyedStateQuery(HttpExchange exchange, String jobId, String vertexId,
                                       int subtaskIndex, String stateName) throws IOException {
        if (taskManager == null) {
            sendError(exchange, 503, "TASK_MANAGER_UNAVAILABLE",
                    "No task manager hosted in this process — keyed state is only queryable "
                            + "on a TM-hosted ops server");
            return;
        }
        Map<String, Object> stateData;
        try {
            io.nop.stream.core.common.state.backend.StateSnapshot snapshot =
                    taskManager.keyedStateSnapshot(jobId, vertexId, subtaskIndex);
            stateData = snapshot.getStateData();
        } catch (StreamException e) {
            // W-09 (CRA 8.41 R4-01, ruling D.2.5): dispatch by error code —
            // TASK_NOT_FOUND is a 404 (zero-regression), the bounded state-query
            // timeout is a typed 503, and any other read failure is a 500. The
            // pre-fix shape answered 404 for EVERY StreamException, misclassifying
            // concurrent-snapshot failures of a RUNNING task as task-not-found.
            if (NopStreamErrors.ERR_STREAM_TASK_NOT_FOUND.getErrorCode().equals(e.getErrorCode())) {
                sendError(exchange, 404, "TASK_NOT_FOUND", String.valueOf(e));
            } else if (NopStreamErrors.ERR_STREAM_STATE_QUERY_TIMEOUT.getErrorCode().equals(e.getErrorCode())) {
                sendError(exchange, 503, "STATE_QUERY_TIMEOUT", String.valueOf(e));
            } else {
                sendError(exchange, 500, "STATE_QUERY_FAILED", String.valueOf(e));
            }
            return;
        }
        if (stateName != null && stateData.containsKey(stateName)) {
            Map<String, Object> single = new java.util.LinkedHashMap<>();
            single.put(stateName, stateData.get(stateName));
            stateData = single;
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("jobId", jobId);
        out.put("vertexId", vertexId);
        out.put("subtaskIndex", subtaskIndex);
        out.put("keyedState", stateData);
        sendJson(exchange, 200, out);
    }

    // ==================== /jobs ====================

    private void handleJobs(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod().toUpperCase();

            // /jobs — list (GET) or submit (POST)
            if ("/jobs".equals(path) || "/jobs/".equals(path)) {
                if ("GET".equals(method)) {
                    handleJobList(exchange);
                } else if ("POST".equals(method)) {
                    handleSubmit(exchange);
                } else {
                    sendError(exchange, 405, "METHOD_NOT_ALLOWED",
                            "/jobs supports GET (list) and POST (submit)");
                }
                return;
            }

            if (path.startsWith("/jobs/")) {
                String rest = path.substring("/jobs/".length());

                // POST /jobs/{jobId}/stop
                if (rest.endsWith("/stop")) {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "METHOD_NOT_ALLOWED", "Only POST is supported on stop");
                        return;
                    }
                    String jobId = rest.substring(0, rest.length() - "/stop".length());
                    handleStop(exchange, jobId);
                    return;
                }

                // GET /jobs/{jobId}/threaddump
                if (rest.endsWith("/threaddump")) {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "METHOD_NOT_ALLOWED", "Only GET is supported on threaddump");
                        return;
                    }
                    handleThreadDump(exchange);
                    return;
                }

                // GET /jobs/{jobId}/checkpoints
                if (rest.endsWith("/checkpoints")) {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "METHOD_NOT_ALLOWED", "Only GET is supported here");
                        return;
                    }
                    handleCheckpointQuery(exchange, rest.substring(0, rest.length() - "/checkpoints".length()));
                    return;
                }

                // WI14 (plan 2340): GET /jobs/{jobId}/vertices/{vertexId}/subtasks/{idx}/state
                java.util.regex.Matcher stateMatcher = STATE_PATH_PATTERN.matcher(rest);
                if (stateMatcher.matches()) {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "METHOD_NOT_ALLOWED", "Only GET is supported on state");
                        return;
                    }
                    Map<String, java.util.List<String>> query = parseQuery(exchange.getRequestURI().getRawQuery());
                    java.util.List<String> stateNames = query.get("stateName");
                    String stateName = stateNames == null || stateNames.isEmpty() ? null : stateNames.get(0);
                    handleKeyedStateQuery(exchange, stateMatcher.group(1),
                            stateMatcher.group(2), Integer.parseInt(stateMatcher.group(3)), stateName);
                    return;
                }

                // GET /jobs/{jobId} — job detail
                if (!rest.contains("/") && "GET".equals(method)) {
                    handleJobDetail(exchange, rest);
                    return;
                }
            }

            sendError(exchange, 404, "NOT_FOUND", "Unknown ops path: " + path);
        } catch (Exception e) {
            sendError(exchange, 500, "INTERNAL_ERROR", String.valueOf(e));
        } finally {
            exchange.close();
        }
    }

    // ==================== lifecycle endpoints (P-REQ-5) ====================

    private void handleJobList(HttpExchange exchange) throws IOException {
        if (jobRegistry == null) {
            sendError(exchange, 503, "REGISTRY_UNAVAILABLE", "No job registry hosted in this process");
            return;
        }
        java.util.List<Map<String, Object>> list = new java.util.ArrayList<>();
        for (String jobId : new java.util.TreeSet<>(jobRegistry.jobIds())) {
            io.nop.stream.runtime.coordinator.JobCoordinator c = jobRegistry.coordinator(jobId);
            if (c != null) {
                list.add(jobSummary(c));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobs", list);
        sendJson(exchange, 200, body);
    }

    private Map<String, Object> jobSummary(io.nop.stream.runtime.coordinator.JobCoordinator c) {
        io.nop.stream.runtime.protocol.JobStatusResponse status = c.getJobStatus();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("jobId", c.getJobId());
        summary.put("jobStatus", status.getJobStatus() == null ? null : status.getJobStatus().name());
        summary.put("health", c.getHealth().name());
        summary.put("running", c.isRunning());
        summary.put("restartCount", c.getRestartCount());
        summary.put("fencingEpoch", c.getFencingEpoch());
        return summary;
    }

    private void handleSubmit(HttpExchange exchange) throws IOException {
        if (jobManager == null) {
            sendError(exchange, 503, "SUBMIT_UNAVAILABLE",
                    "Job submission is not enabled on this endpoint (single-job launch mode)");
            return;
        }
        // W-01 (CRA 8.42 R4-02, ruling A.1): double-check body-size gate BEFORE any
        // body materialization. The pre-fix readAllBytes path let a single request
        // materialize ~3x its body size (byte[] + String + JSON tree) and take down
        // the coordinator heap. Two legs:
        // 1) Content-Length pre-check — an over-limit DECLARED body is rejected
        //    before reading a single body byte;
        // 2) bounded read — a chunked / missing / malformed Content-Length request
        //    cannot bypass the gate: at most (limit + 1) bytes are ever read, and
        //    reading that many is itself a typed 413.
        int limit = config.getMaxBodyBytes();
        String declaredLength = exchange.getRequestHeaders().getFirst("Content-Length");
        if (declaredLength != null && !declaredLength.isBlank()) {
            try {
                if (Long.parseLong(declaredLength.trim()) > limit) {
                    sendError(exchange, 413, "SUBMIT_BODY_TOO_LARGE",
                            "Declared Content-Length " + declaredLength.trim()
                                    + " exceeds the submission body bound (" + limit
                                    + " bytes; tune " + StreamOpsConfig.KEY_MAX_BODY_BYTES + ")");
                    return;
                }
            } catch (NumberFormatException e) {
                // malformed Content-Length — fall through to the bounded read leg
            }
        }
        byte[] bodyBytes = exchange.getRequestBody().readNBytes(limit + 1);
        if (bodyBytes.length > limit) {
            sendError(exchange, 413, "SUBMIT_BODY_TOO_LARGE",
                    "Request body exceeds the submission body bound (" + limit
                            + " bytes; tune " + StreamOpsConfig.KEY_MAX_BODY_BYTES + ")");
            return;
        }
        String requestBody = new String(bodyBytes, StandardCharsets.UTF_8);
        JobSubmissionSpec spec;
        try {
            spec = io.nop.core.lang.json.JsonTool.parseBeanFromText(
                    requestBody, JobSubmissionSpec.class);
        } catch (Exception e) {
            sendError(exchange, 400, "BAD_SUBMISSION_BODY",
                    "Failed to parse submission body as JobSubmissionSpec: " + e);
            return;
        }
        if (spec == null || spec.getJobId() == null || spec.getJobId().isBlank()) {
            sendError(exchange, 400, "BAD_SUBMISSION_BODY", "jobId is required");
            return;
        }
        try {
            io.nop.stream.runtime.coordinator.JobCoordinator coordinator = jobManager.submit(spec);
            Map<String, Object> body = jobSummary(coordinator);
            sendJson(exchange, 201, body);
        } catch (StreamException e) {
            // typed 错误码分流（消除 instanceof + 消息内容嗅探）：already-hosted → 409，其余提交校验 → 400
            boolean duplicateJobId = NopStreamErrors.ERR_STREAM_JOB_ALREADY_HOSTED.getErrorCode().equals(e.getErrorCode());
            sendError(exchange, duplicateJobId ? 409 : 400, "SUBMIT_REJECTED", String.valueOf(e));
        }
    }

    private void handleStop(HttpExchange exchange, String jobId) throws IOException {
        if (jobManager == null) {
            sendError(exchange, 503, "STOP_UNAVAILABLE",
                    "Job lifecycle management is not enabled on this endpoint");
            return;
        }
        java.util.Map<String, java.util.List<String>> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String modeStr = query.getOrDefault("mode", java.util.List.of("CANCEL")).get(0);
        io.nop.stream.core.checkpoint.JobTerminationMode mode;
        try {
            mode = io.nop.stream.core.checkpoint.JobTerminationMode.valueOf(modeStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            sendError(exchange, 400, "BAD_STOP_MODE",
                    "Unknown stop mode '" + modeStr + "' (supported: CANCEL, DRAIN, SUSPEND)");
            return;
        }
        try {
            // Audit 2026-12-30 (runtime finding 8): DRAIN/SUSPEND block for up to the
            // whole terminal-savepoint timeout — run them on the dedicated lifecycle
            // executor so the shared 4-thread pool keeps serving /metrics, /jobs and
            // the keyed-state query during the wait. The synchronous response contract
            // (200 + 作业摘要) is unchanged; the HTTP thread still awaits the result.
            java.util.concurrent.Future<io.nop.stream.runtime.coordinator.JobCoordinator> stopFuture;
            if (lifecycleExecutor != null
                    && mode != io.nop.stream.core.checkpoint.JobTerminationMode.CANCEL) {
                stopFuture = lifecycleExecutor.submit(() -> jobManager.stop(jobId, mode));
            } else {
                stopFuture = java.util.concurrent.CompletableFuture.completedFuture(
                        jobManager.stop(jobId, mode));
            }
            io.nop.stream.runtime.coordinator.JobCoordinator coordinator;
            try {
                coordinator = stopFuture.get();
            } catch (java.util.concurrent.ExecutionException ee) {
                Throwable cause = ee.getCause();
                if (cause instanceof StreamException) {
                    throw (StreamException) cause;
                }
                throw (cause instanceof RuntimeException runtimeEx)
                        ? runtimeEx : new IllegalStateException("terminal stop failed", cause);
            }
            if (coordinator == null) {
                sendError(exchange, 404, "JOB_NOT_FOUND", "Unknown jobId '" + jobId + "'");
                return;
            }
            sendJson(exchange, 200, jobSummary(coordinator));
        } catch (StreamException e) {
            // Item 16 (P-REQ-7): stop during an in-flight RECOVERING window —
            // the health machine rejects the terminal transition; retry after
            // the recovery completes (millisecond-scale window).
            boolean stateConflict = NopStreamErrors.ERR_STREAM_ILLEGAL_HEALTH_TRANSITION.getErrorCode().equals(e.getErrorCode());
            sendError(exchange, stateConflict ? 409 : 400, stateConflict ? "JOB_STATE_CONFLICT" : "STOP_REJECTED", String.valueOf(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 500, "STOP_INTERRUPTED", "stop processing interrupted");
        } catch (RuntimeException e) {
            sendError(exchange, 500, "STOP_FAILED", "terminal stop failed: " + e);
        }
    }

    private void handleJobDetail(HttpExchange exchange, String jobId) throws IOException {
        io.nop.stream.runtime.coordinator.JobCoordinator coordinator =
                jobRegistry != null ? jobRegistry.coordinator(jobId) : null;
        if (coordinator == null) {
            sendError(exchange, 404, "JOB_NOT_FOUND", "Unknown jobId '" + jobId + "'");
            return;
        }
        Map<String, Object> body = jobSummary(coordinator);
        io.nop.stream.runtime.protocol.JobStatusResponse status = coordinator.getJobStatus();
        body.put("failureCause", status.getFailureCause());
        var snapshot = coordinator.getCheckpointCoordinator().getMetrics().snapshot();
        body.put("checkpointOverview", Map.of(
                "numCompletedCheckpoints", snapshot.getNumCompletedCheckpoints(),
                "numFailedCheckpoints", snapshot.getNumFailedCheckpoints(),
                "numAbortedCheckpoints", snapshot.getNumAbortedCheckpoints(),
                "latestCheckpointDuration", snapshot.getLatestCheckpointDuration()));
        sendJson(exchange, 200, body);
    }

    private void handleThreadDump(HttpExchange exchange) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (java.lang.management.ThreadInfo info :
                java.lang.management.ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
            sb.append(info.toString());
        }
        byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static java.util.Map<String, java.util.List<String>> parseQuery(String rawQuery) {
        java.util.Map<String, java.util.List<String>> result = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return result;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = java.net.URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
            String value = java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            result.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(value);
        }
        return result;
    }

    private void handleCheckpointQuery(HttpExchange exchange, String jobId) throws IOException {
        io.nop.stream.runtime.coordinator.JobCoordinator coordinator =
                jobRegistry != null ? jobRegistry.coordinator(jobId) : null;
        if (coordinator == null) {
            sendError(exchange, 404, "JOB_NOT_FOUND",
                    "Unknown jobId '" + jobId + "' hosted in this coordinator process");
            return;
        }
        io.nop.stream.runtime.checkpoint.metrics.CheckpointMetricsSnapshot overview =
                coordinator.getCheckpointCoordinator().getMetrics().snapshot();
        var history = coordinator.getCheckpointCoordinator().getCheckpointHistory();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobId", jobId);
        Map<String, Object> overviewMap = new LinkedHashMap<>();
        overviewMap.put("numCompletedCheckpoints", overview.getNumCompletedCheckpoints());
        overviewMap.put("numFailedCheckpoints", overview.getNumFailedCheckpoints());
        overviewMap.put("numAbortedCheckpoints", overview.getNumAbortedCheckpoints());
        overviewMap.put("latestCheckpointSize", overview.getLatestCheckpointSize());
        overviewMap.put("latestCheckpointDuration", overview.getLatestCheckpointDuration());
        overviewMap.put("lastCheckpointTimestamp", overview.getLastCheckpointTimestamp());
        overviewMap.put("failureCause", overview.getFailureCause());
        body.put("overview", overviewMap);
        body.put("historySize", history.size());
        body.put("history", history);
        sendJson(exchange, 200, body);
    }

    // ==================== helpers ====================

    private void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        String json = io.nop.core.lang.json.JsonTool.stringify(body);
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void sendError(HttpExchange exchange, int status, String errorCode, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", errorCode);
        body.put("message", message);
        body.put("status", status);
        sendJson(exchange, status, body);
    }
}
