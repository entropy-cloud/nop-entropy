package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.service.ServiceCore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 10 phase-2 pins: the HTTP surface (design 07 §2.1) — loopback JSON in /
 * JSON out, payload isomorphic with the CLI {@code --json} output, explicit
 * error codes (400 invalid input, 404 unknown job, 409 cancel-running), and
 * the wait=true path riding the same ServiceCore submission path as async.
 */

@SuppressWarnings("unchecked")
@org.junit.jupiter.api.Timeout(value = 30, unit = java.util.concurrent.TimeUnit.SECONDS)
class TestServeHttp {
    private static Path repo;
    private static ServiceCore core;
    private static int port;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws Exception {
        repo = Files.createTempDirectory("ib-http");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        model.put("modules", List.of());
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        Process p = new ProcessBuilder("git", "init", "-q").directory(repo.toFile()).start();
        p.waitFor();
        new ProcessBuilder("git", "config", "user.email", "t@t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "config", "user.name", "t").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "add", "-A").directory(repo.toFile()).start().waitFor();
        new ProcessBuilder("git", "commit", "-qm", "init").directory(repo.toFile()).start().waitFor();

        core = new ServiceCore(4, io.nop.ib.NopIbMain::run);
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        serverHandle = ServeHttp.start(core, port, System.out, System.err);
    }

    private static AutoCloseable serverHandle;

    @AfterAll
    static void stop() throws Exception {
        if (serverHandle != null)
            serverHandle.close();
    }

    private static HttpResponse<String> post(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** wait=true run: 200 + exit field + payload parsed as the CLI JSON object. */
    @Test
    void syncRunReturnsCliIsomorphicPayload() throws Exception {
        HttpResponse<String> res = post("/v1/run",
                "{\"projectDir\":\"" + jsonDir() + "\",\"cmd\":\"status\",\"wait\":true}");
        assertEquals(200, res.statusCode());
        Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(res.body());
        assertEquals(0, ((Number) body.get("exit")).intValue(), "status job exits OK");
        assertEquals("done", body.get("state"));
        // payload isomorphic with the CLI --json output for the same command
        ByteArrayOutputStream cli = new ByteArrayOutputStream();
        java.io.PrintStream cliOut = new java.io.PrintStream(cli, true, StandardCharsets.UTF_8);
        int cliExit = Commands.status(new IbEngine(repo), cliOut, true);
        assertEquals(0, cliExit);
        Map<String, Object> cliJson = io.nop.ib.json.JsonIn.readAsMap(cli.toString());
        Map<String, Object> payload = (Map<String, Object>) body.get("payload");
        assertNotNull(payload, "payload parses into the CLI JSON object");
        assertEquals(cliJson.keySet(), payload.keySet(),
                "HTTP payload fields == CLI --json fields (design 07 §2.1)");
    }

    /** invalid inputs are explicit 4xx, never silent accepts. */
    @Test
    void invalidInputsRejectedExplicitly() throws Exception {
        assertEquals(400, post("/v1/run", "not-json").statusCode());
        assertEquals(400, post("/v1/run", "{\"cmd\":\"status\"}").statusCode(),
                "missing projectDir is a 400");
        assertEquals(400, post("/v1/run",
                "{\"projectDir\":\"/tmp\",\"cmd\":\"deploy\"}").statusCode(),
                "non-Maven dir AND unsupported cmd is a 400");
    }

    /** async submit + job polling + 404 + DELETE of a finished job = 409. */
    @Test
    void asyncJobLifecycleObservable() throws Exception {
        HttpResponse<String> res = post("/v1/run",
                "{\"projectDir\":\"" + jsonDir() + "\",\"cmd\":\"status\",\"wait\":false}");
        assertEquals(200, res.statusCode());
        Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(res.body());
        String id = (String) body.get("id");
        assertNotNull(id, "async run returns a job id");
        // poll to terminal state
        String state = "";
        for (int i = 0; i < 50; i++) {
            Map<String, Object> snap = io.nop.ib.json.JsonIn.readAsMap(get("/v1/job/" + id).body());
            state = (String) snap.get("state");
            if ("done".equals(state) || "failed".equals(state))
                break;
            Thread.sleep(50);
        }
        assertEquals("done", state, "async job reaches done through the same core");
        assertEquals(409, HTTP.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/v1/job/" + id))
                .DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode(),
                "DELETE on a finished job is already-terminal (409)");
        assertEquals(404, get("/v1/job/nope").statusCode(), "unknown job is 404");
    }

    /** plan 2583 pin: an over-limit request body is rejected 413 at READ time. */
    @Test
    void oversizedBodyRejectedWith413() throws Exception {
        byte[] big = new byte[ServiceCore.MAX_PAYLOAD_BYTES + 1];
        java.util.Arrays.fill(big, (byte) 'x');
        HttpResponse<String> res = HTTP.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/v1/run"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(big)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(413, res.statusCode(),
                "body over the payload cap must be rejected before any processing");
        assertTrue(res.body().contains("payload limit"), res.body());
    }

    /** health exposes version/cores/workerBudget/activeJobs (design 07 §2.1). */
    @Test
    void healthExposesBudgetFacts() throws Exception {
        HttpResponse<String> res = get("/v1/health");
        assertEquals(200, res.statusCode());
        Map<String, Object> health = io.nop.ib.json.JsonIn.readAsMap(res.body());
        assertEquals(4, ((Number) health.get("cores")).intValue());
        assertEquals(2, ((Number) health.get("workerBudget")).intValue(), "max(2, cores/2)");
        assertNotNull(health.get("activeJobs"));
        assertTrue(((Number) health.get("pendingTotal")).intValue() >= 0);
    }

    /** wave 11: GET /v1/jobs returns recent job summaries, limit honored, 400 on bad limit. */
    @Test
    @SuppressWarnings("unchecked")
    void jobsEndpointReturnsSummariesWithLimit() throws Exception {
        // ensure at least one finished job exists (earlier tests submitted some)
        post("/v1/run", "{\"projectDir\":\"" + jsonDir() + "\",\"cmd\":\"status\",\"wait\":true}");
        HttpResponse<String> res = get("/v1/jobs");
        assertEquals(200, res.statusCode());
        Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(res.body());
        List<Map<String, Object>> jobs = (List<Map<String, Object>>) body.get("jobs");
        assertNotNull(jobs, "jobs array present");
        assertFalse(jobs.isEmpty(), "at least the just-finished job is listed");
        Map<String, Object> s = jobs.get(0);
        for (String field : List.of("id", "cmd", "projectDir", "state", "exit",
                "queuedAt", "startedAt", "finishedAt", "durationMs"))
            assertTrue(s.containsKey(field), "summary carries " + field);
        assertEquals("status", s.get("cmd"));
        assertEquals("done", s.get("state"));
        assertTrue(((Number) s.get("durationMs")).longValue() >= 0);
        // limit truncates; most recent first
        List<Map<String, Object>> capped =
                (List<Map<String, Object>>) io.nop.ib.json.JsonIn.readAsMap(get("/v1/jobs?limit=1").body()).get("jobs");
        assertEquals(1, capped.size());
        assertEquals(s.get("id"), capped.get(0).get("id"), "limit keeps the newest job");
        assertEquals(400, get("/v1/jobs?limit=abc").statusCode(), "bad limit is a 400");
        assertEquals(405, HTTP.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/v1/jobs"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode(), "POST /v1/jobs is 405");
    }

    /** wave 11 doc surface: GET /v1/help self-describes the contract for zero-prior integrators. */
    @Test
    void helpEndpointSelfDescribesContract() throws Exception {
        HttpResponse<String> res = get("/v1/help");
        assertEquals(200, res.statusCode());
        Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(res.body());
        assertEquals("nop-ib", body.get("service"));
        Map<String, Object> run = (Map<String, Object>) body.get("run");
        assertNotNull(run.get("body"), "run contract present");
        Map<String, Object> runBody = (Map<String, Object>) run.get("body");
        assertTrue(String.valueOf(runBody.get("cmd")).contains("explain"),
                "/v1/help cmd whitelist must include explain: " + runBody.get("cmd"));
        Map<String, Object> endpoints = (Map<String, Object>) body.get("endpoints");
        for (String ep : List.of("GET /v1/job/{id}", "GET /v1/jobs?limit=N&state=S&projectDir=P", "GET /v1/queue",
                "GET /v1/health", "DELETE /v1/job/{id}", "GET /v1/telemetry?projectDir=P&limit=N"))
            assertTrue(endpoints.containsKey(ep), "endpoint documented: " + ep);
        Map<String, Object> tasks = (Map<String, Object>) body.get("tasksDeclaration");
        assertTrue(String.valueOf(tasks.get("file")).startsWith("nop-ib.tasks.json"),
                "task declaration contract carries the branded file name");
        assertEquals(405, HTTP.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/v1/help"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode(), "POST /v1/help is 405");
    }

    /** wave 11: /v1/queue lanes expose root, depth, runningCmd (self-contained, DF-13a/TEST-08). */
    @Test
    @SuppressWarnings("unchecked")
    void queueEndpointExposesLaneDepthAndRunningCmd() throws Exception {
        // ensure the fixture lane exists even when this test method runs standalone
        HttpResponse<String> seed = post("/v1/run",
                "{\"projectDir\":\"" + jsonDir() + "\",\"cmd\":\"status\",\"args\":[],\"wait\":true}");
        assertEquals(200, seed.statusCode());
        HttpResponse<String> res = get("/v1/queue");
        assertEquals(200, res.statusCode());
        Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(res.body());
        List<Map<String, Object>> lanes = (List<Map<String, Object>>) body.get("lanes");
        assertNotNull(lanes, "lanes list present");
        // after prior sync runs the fixture lane exists and must be idle
        assertFalse(lanes.isEmpty(), "fixture root appears as a lane");
        boolean fixtureLaneSeen = false;
        for (Map<String, Object> lane : lanes) {
            assertTrue(lane.containsKey("root"));
            assertTrue(lane.containsKey("depth"), "lane exposes depth");
            assertTrue(lane.containsKey("runningCmd"), "lane exposes runningCmd");
            assertTrue(lane.containsKey("pending"));
            assertTrue(((Number) lane.get("depth")).intValue() >= 0);
            if (((String) lane.get("root")).equals(repo.toRealPath().toString())) {
                fixtureLaneSeen = true;
                assertEquals(0, ((Number) lane.get("depth")).intValue(),
                        "idle lane depth is 0");
                assertNull(lane.get("runningCmd"), "idle lane runningCmd is null");
            }
        }
        assertTrue(fixtureLaneSeen, "fixture root lane present");
    }

    /** execution telemetry: GET /v1/telemetry?projectDir=P returns recorded runs + summary. */
    @Test
    @SuppressWarnings("unchecked")
    void telemetryEndpointReturnsRecordsAndSummary() throws Exception {
        // seed one durable record for this root (the CLI/service write paths have
        // their own unit tests; this pins the HTTP read plumbing)
        java.util.Map<String, Object> rec = new java.util.LinkedHashMap<>();
        rec.put("projectDir", repo.toRealPath().toString());
        rec.put("cmd", "check");
        rec.put("exitCode", 0);
        rec.put("outcome", "fast-path");
        rec.put("durationMs", 42);
        new io.nop.ib.service.RunTelemetry(repo.toRealPath()).append(rec);

        HttpResponse<String> res = get("/v1/telemetry?projectDir=" + repo.toRealPath());
        assertEquals(200, res.statusCode(), res.body());
        Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(res.body());
        List<Map<String, Object>> records = (List<Map<String, Object>>) body.get("records");
        assertNotNull(records);
        assertFalse(records.isEmpty(), "the seeded record is returned");
        assertEquals("fast-path", records.get(0).get("outcome"));
        assertTrue(body.containsKey("summary"), "summary present");
        Map<String, Object> summary = (Map<String, Object>) body.get("summary");
        assertTrue(((Number) summary.get("total")).longValue() >= 1);
        // missing projectDir is a 400; unknown root is a 400
        assertEquals(400, get("/v1/telemetry").statusCode(), "projectDir required");
        assertEquals(400, get("/v1/telemetry?projectDir=/no/such/project").statusCode(),
                "non-Maven root is a 400");
    }

    /** DF-13b (TEST-12): DELETE /v1/job/{id} cancels a QUEUED job with HTTP 200; lane overflow returns HTTP 429. */
    @Test
    void deleteQueuedJobReturns200AndQueueOverflowReturns429() throws Exception {
        Path isolatedRepo = Files.createTempDirectory("ib-http-429");
        Files.writeString(isolatedRepo.resolve("pom.xml"), "<project/>");
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ServiceCore localCore = new ServiceCore(2, (args, engine, root, out, err, budget) -> {
            entered.countDown();
            try {
                release.await(15, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return 0;
        });
        int localPort;
        try (ServerSocket ss = new ServerSocket(0)) {
            localPort = ss.getLocalPort();
        }
        try (AutoCloseable ignored = ServeHttp.start(localCore, localPort,
                new java.io.PrintStream(new java.io.ByteArrayOutputStream()),
                new java.io.PrintStream(new java.io.ByteArrayOutputStream()))) {
            HttpResponse<String> head = HTTP.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + localPort + "/v1/run"))
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"projectDir\":\"" + jsonDirOf(isolatedRepo) + "\",\"cmd\":\"status\",\"args\":[\"head\"],\"wait\":false}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, head.statusCode());
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));

            // 1. Submit one queued job and cancel it via DELETE -> HTTP 200
            HttpResponse<String> q1 = HTTP.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + localPort + "/v1/run"))
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"projectDir\":\"" + jsonDirOf(isolatedRepo) + "\",\"cmd\":\"status\",\"args\":[\"q-cancel\"],\"wait\":false}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, q1.statusCode());
            String cancelId = String.valueOf(io.nop.ib.json.JsonIn.readAsMap(q1.body()).get("id"));
            HttpResponse<String> del = HTTP.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + localPort + "/v1/job/" + cancelId))
                    .DELETE().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, del.statusCode(), "DELETE on QUEUED job must return 200: " + del.body());

            // 2. Fill the remaining lane capacity (MAX_QUEUE=32) and verify overflow -> HTTP 429
            //    with observable queueDepth/queueLimit in the body (plan 2609 W5)
            Map<String, Object> body429 = null;
            for (int i = 0; i < 40; i++) {
                HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + localPort + "/v1/run"))
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"projectDir\":\"" + jsonDirOf(isolatedRepo) + "\",\"cmd\":\"status\",\"args\":[\"fill-" + i + "\"],\"wait\":false}"))
                        .build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 429) {
                    body429 = io.nop.ib.json.JsonIn.readAsMap(r.body());
                    break;
                }
            }
            assertNotNull(body429, "exceeding per-project MAX_QUEUE must return HTTP 429");
            assertTrue(((Number) body429.get("queueLimit")).intValue() == 32,
                    "429 body must carry queueLimit: " + body429);
            assertTrue(((Number) body429.get("queueDepth")).intValue() >= 0,
                    "429 body must carry live queueDepth: " + body429);
            assertTrue(String.valueOf(body429.get("error")).contains("queue full"),
                    "429 error must describe queue-full: " + body429);
        } finally {
            release.countDown();
        }
    }

    /** Windows paths contain backslashes — illegal JSON escapes. Normalize to '/'. */
    private static String jsonDir() {
        return jsonDirOf(repo);
    }

    private static String jsonDirOf(Path p) {
        return p.toString().replace('\\', '/');
    }

    /** audit F-part1-06: malformed percent-encoding answers 400, never 500+stack. */
    @Test
    void malformedProjectDirEncodingIsABadRequest() throws Exception {
        assertNull(ServeHttp.urlDecode("%zz"), "decoder reports malformed encoding as null");
        assertEquals("/tmp/x", ServeHttp.urlDecode("%2Ftmp%2Fx"), "valid escapes still decode");
        for (String path : List.of("/v1/jobs?projectDir=%zz", "/v1/telemetry?projectDir=%2Fno%2Fsuch%20dir%22")) {
            String raw = rawGet(path);
            // the JDK HttpServer rejects invalid escapes before the handlers run;
            // the handler-level guard (JSON 400 body) covers direct decode paths
            assertTrue(raw.startsWith("HTTP/1.1 400"), path + " -> 400, got: " + firstLine(raw));
            assertFalse(raw.startsWith("HTTP/1.1 500"), path + " must never 500: " + firstLine(raw));
        }
    }

    private static String firstLine(String raw) {
        return raw.split("\r?\n", 2)[0];
    }

    /** raw socket GET: java.net.HTTPClient quotes invalid escapes, so hand-roll the line. */
    private static String rawGet(String pathAndQuery) throws Exception {
        try (java.net.Socket s = new java.net.Socket("127.0.0.1", port)) {
            s.setSoTimeout(10_000);
            s.getOutputStream().write(("GET " + pathAndQuery + " HTTP/1.1\r\n"
                    + "Host: 127.0.0.1\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = s.getInputStream().read(chunk)) >= 0)
                buf.write(chunk, 0, n);
            return buf.toString(StandardCharsets.UTF_8);
        }
    }

    /** audit F-part1-04: the 33rd concurrent wait=true caller gets an immediate pending snapshot instead of hanging forever. */
    @Test
    void runWaitSaturationAnswersPendingSnapshotInsteadOfHanging() throws Exception {
        int lanes = ServeHttp.RUN_WAIT_THREADS + 1;
        Path[] dirs = new Path[lanes];
        for (int i = 0; i < lanes; i++) {
            dirs[i] = Files.createTempDirectory("ib-rw-sat-" + i);
            Files.writeString(dirs[i].resolve("pom.xml"), "<project/>");
        }
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        ServiceCore localCore = new ServiceCore(8, (args, engine, root, out, err, budget) -> {
            try {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return 0;
        });
        int localPort;
        try (ServerSocket probe = new ServerSocket(0)) {
            localPort = probe.getLocalPort();
        }
        java.io.PrintStream sink = new java.io.PrintStream(new ByteArrayOutputStream(), true,
                StandardCharsets.UTF_8);
        try (AutoCloseable ignored = ServeHttp.start(localCore, localPort, sink, sink)) {
            List<java.util.concurrent.CompletableFuture<HttpResponse<String>>> futures =
                    new java.util.ArrayList<>();
            for (Path dir : dirs) {
                futures.add(HTTP.sendAsync(HttpRequest.newBuilder()
                                .uri(URI.create("http://127.0.0.1:" + localPort + "/v1/run"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        "{\"projectDir\":\"" + jsonDirOf(dir)
                                                + "\",\"cmd\":\"status\",\"wait\":true}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString()));
            }
            int done = 0;
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                done = 0;
                for (var f : futures)
                    if (f.isDone())
                        done++;
                if (done >= 1)
                    break;
                Thread.sleep(50);
            }
            assertEquals(1, done,
                    "exactly the over-permit wait=true caller answers before the blocked jobs finish");
            HttpResponse<String> immediate = futures.stream()
                    .filter(java.util.concurrent.CompletableFuture::isDone)
                    .findFirst().orElseThrow().get();
            assertEquals(200, immediate.statusCode());
            Map<String, Object> body = io.nop.ib.json.JsonIn.readAsMap(immediate.body());
            assertTrue(body.containsKey("state"), "pending snapshot carries state: " + body);
            assertFalse(body.containsKey("exit"),
                    "no fabricated terminal exit: " + body);
            release.countDown();
            for (var f : futures) {
                HttpResponse<String> r = f.get(20, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, r.statusCode());
            }
        } finally {
            release.countDown();
        }
    }

}
