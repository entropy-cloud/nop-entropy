package io.nop.ib.util;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.NopIbMain;
import io.nop.ib.cli.ServeHttp;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.service.BuildJob;
import io.nop.ib.service.ServiceCore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2601 Phase 2 pins (G3):
 * <ul>
 *   <li>{@link AtomicFiles#writeString} creates parent dirs, replaces atomically, leaves zero temp files,
 *       and produces valid parseable JSON under concurrent writes;</li>
 *   <li>{@link ServiceCore} allows {@code explain} end-to-end through {@link NopIbMain#run}.</li>
 * </ul>
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestAtomicFiles {

    @Test
    void writeStringCreatesParentsReplacesAndLeavesNoTempFiles(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("nested/state/model.json");
        AtomicFiles.writeString(target, "{\"v\":1}");
        assertEquals("{\"v\":1}", Files.readString(target, StandardCharsets.UTF_8));

        AtomicFiles.writeString(target, "{\"v\":2,\"name\":\"updated\"}");
        assertEquals("{\"v\":2,\"name\":\"updated\"}", Files.readString(target, StandardCharsets.UTF_8));

        try (Stream<Path> s = Files.list(target.getParent())) {
            List<String> files = s.map(p -> p.getFileName().toString()).toList();
            assertEquals(List.of("model.json"), files, "no leftover .tmp files allowed: " + files);
        }
    }

    @Test
    void concurrentWritesNeverProduceHalfWrittenJson(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("state.json");
        int threads = 4;
        int iterations = 15;
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Thread> workers = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            Thread th = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < iterations; i++) {
                        String payload = "{\"thread\":" + id + ",\"iter\":" + i
                                + ",\"pad\":\"" + "x".repeat(200) + "\"}";
                        try {
                            AtomicFiles.writeString(target, payload);
                        } catch (java.io.IOException ignoredOnWindowsLockContention) {
                            // Windows rename can transiently fail when two writers collide;
                            // target file itself must remain a valid complete JSON document.
                        }
                        if (Files.isRegularFile(target)) {
                            String raw;
                            try {
                                raw = Files.readString(target, StandardCharsets.UTF_8);
                            } catch (java.nio.file.AccessDeniedException | java.nio.file.NoSuchFileException ignoredWindowsShare) {
                                continue;
                            }
                            Map<String, Object> parsed = JsonIn.readAsMap(raw);
                            assertNotNull(parsed.get("thread"));
                            assertNotNull(parsed.get("pad"));
                        }
                    }
                } catch (Throwable e) {
                    errors.add(e);
                }
            });
            th.start();
            workers.add(th);
        }
        start.countDown();
        for (Thread th : workers)
            th.join();
        assertTrue(errors.isEmpty(), "concurrent atomic writes corrupted state: " + errors);
        Map<String, Object> finalDoc = JsonIn.readAsMap(Files.readString(target, StandardCharsets.UTF_8));
        assertNotNull(finalDoc.get("thread"));
    }

    @Test
    void serviceCoreAllowsExplainEndToEnd(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Map<String, Object> mod = new LinkedHashMap<>();
        mod.put("groupId", "demo");
        mod.put("artifactId", "mod-a");
        mod.put("version", "1.0");
        mod.put("packaging", "jar");
        mod.put("basedir", "mod-a");
        mod.put("sourceDirectory", "mod-a/src/main/java");
        mod.put("outputDirectory", "mod-a/target/classes");
        mod.put("dependencies", List.of());
        mod.put("compilerExecutions", List.of());
        mod.put("execExecutionIds", List.of());
        mod.put("surefire", Map.of());
        mod.put("externalArtifacts", List.of());
        mod.put("resources", List.of());
        mod.put("testResources", List.of());
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", Map.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));

        ServiceCore core = new ServiceCore(2, NopIbMain::run);
        BuildJob job = core.submit(repo.toString(), "explain", List.of("mod-a"), true);
        core.await(job);
        assertEquals(BuildJob.State.DONE, job.state, "explain must succeed via ServiceCore: " + job.stderr);
        assertEquals(0, job.exit);
        Map<String, Object> payload = JsonIn.readAsMap(job.payload);
        assertEquals(Boolean.TRUE, payload.get("ok"));
        assertEquals("mod-a", payload.get("module"));

        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        HttpClient http = HttpClient.newHttpClient();
        try (AutoCloseable ignored = ServeHttp.start(core, port,
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(new ByteArrayOutputStream()))) {
            HttpResponse<String> help = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/v1/help"))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, help.statusCode());
            assertTrue(help.body().contains("explain"), "/v1/help must list explain: " + help.body());

            Map<String, Object> req = new LinkedHashMap<>();
            req.put("projectDir", repo.toString());
            req.put("cmd", "explain");
            req.put("args", List.of("mod-a"));
            req.put("wait", true);
            HttpResponse<String> res = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/v1/run"))
                    .POST(HttpRequest.BodyPublishers.ofString(JsonOut.write(req), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, res.statusCode(), res.body());
            Map<String, Object> body = JsonIn.readAsMap(res.body());
            assertEquals(0, ((Number) body.get("exit")).intValue(), res.body());
        }
    }
}
