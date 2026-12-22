package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.NopIbMain;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.service.ServiceCore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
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
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Anti-Hollow End-to-End Closed-Loop Test (DF-13b / TEST-15):
 * HTTP {@code POST /v1/run} -> {@link ServiceCore} -> {@link NopIbMain} ->
 * real {@code javac} compile -> {@code UnitIndexer} -> real forked JUnit run ->
 * green cache hit -> {@code --no-cache} bypass -> break implementation -> red!
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class TestNopIbEndToEnd {

    private static List<String> junitExternalArtifacts() {
        List<String> out = new ArrayList<>();
        String m2 = Path.of(System.getProperty("user.home"), ".m2", "repository").toString();
        for (String entry : System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator))) {
            if (!entry.endsWith(".jar"))
                continue;
            if (!(entry.contains("junit") || entry.contains("opentest4j") || entry.contains("apiguardian")))
                continue;
            // parse maven repo path <m2>/<groupPath>/<artifact>/<version>/<artifact>-<version>.jar
            if (entry.startsWith(m2 + File.separator)) {
                String rel = entry.substring(m2.length() + 1).replace('\\', '/');
                String[] parts = rel.split("/");
                if (parts.length >= 4) {
                    String version = parts[parts.length - 2];
                    String artifact = parts[parts.length - 3];
                    StringBuilder group = new StringBuilder();
                    for (int i = 0; i < parts.length - 3; i++) {
                        if (i > 0)
                            group.append('.');
                        group.append(parts[i]);
                    }
                    out.add(group + ":" + artifact + ":jar:" + version + ":test");
                }
            }
        }
        return out;
    }

    private Path createProject(Path repo) throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.createDirectories(repo.resolve("mod/src/main/java/demo"));
        Files.createDirectories(repo.resolve("mod/src/test/java/demo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Files.writeString(repo.resolve("mod/pom.xml"), "<project/>");
        Files.writeString(repo.resolve("mod/src/main/java/demo/Calc.java"), """
                package demo;
                public class Calc {
                    public static int add(int a, int b) { return a + b; }
                }
                """);
        Files.writeString(repo.resolve("mod/src/test/java/demo/CalcTest.java"), """
                package demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                public class CalcTest {
                    @Test
                    void addsCorrectly() {
                        assertEquals(5, Calc.add(2, 3));
                    }
                }
                """);

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("localRepo", Path.of(System.getProperty("user.home"), ".m2", "repository").toString());
        model.put("pomHashes", new LinkedHashMap<>());
        Map<String, Object> mod = new LinkedHashMap<>();
        mod.put("groupId", "demo");
        mod.put("artifactId", "mod");
        mod.put("version", "1.0");
        mod.put("packaging", "jar");
        mod.put("basedir", "mod");
        mod.put("sourceDirectory", "mod/src/main/java");
        mod.put("testSourceDirectory", "mod/src/test/java");
        mod.put("outputDirectory", "mod/target/classes");
        mod.put("testOutputDirectory", "mod/target/test-classes");
        mod.put("dependencies", List.of());
        mod.put("compilerExecutions", List.of());
        mod.put("execExecutionIds", List.of());
        mod.put("surefire", new LinkedHashMap<>());
        mod.put("externalArtifacts", junitExternalArtifacts());
        mod.put("resources", List.of());
        mod.put("testResources", List.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));
        return repo;
    }

    @Test
    void fullHttpCompileTestCacheNoCacheAndRegressionLoop(@TempDir Path repo) throws Exception {
        createProject(repo);
        ServiceCore core = new ServiceCore(2, NopIbMain::run);
        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        HttpClient http = HttpClient.newHttpClient();
        try (AutoCloseable ignored = ServeHttp.start(core, port,
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(new ByteArrayOutputStream()))) {
            // 1. First test -pl :mod -> real javac compile + real JUnit execution -> GREEN (cached:false)
            HttpResponse<String> r1 = postRun(http, port, repo, "test", List.of("-pl", ":mod"));
            assertEquals(200, r1.statusCode(), r1.body());
            Map<String, Object> j1 = JsonIn.readAsMap(r1.body());
            assertEquals(0, ((Number) j1.get("exit")).intValue(), "first run must pass: " + r1.body());
            String p1 = payloadAsJson(j1.get("payload"));
            assertTrue(p1.contains("\"kind\":\"junit-fork\""), "must run real junit-fork: " + p1);
            assertFalse(p1.contains("NoClassDefFoundError"), "worker must run cleanly without nop-core: " + p1);

            // 2. Second test -pl :mod -> unchanged inputs -> serves cached-up-to-date (cached:true)
            HttpResponse<String> r2 = postRun(http, port, repo, "test", List.of("-pl", ":mod"));
            assertEquals(200, r2.statusCode(), r2.body());
            Map<String, Object> j2 = JsonIn.readAsMap(r2.body());
            assertEquals(0, ((Number) j2.get("exit")).intValue());
            String p2 = payloadAsJson(j2.get("payload"));
            assertTrue(p2.contains("\"cached-up-to-date\""), "second run must hit green cache: " + p2);

            // 3. Third test -pl :mod --no-cache -> bypasses cache and re-executes real junit-fork
            HttpResponse<String> r3 = postRun(http, port, repo, "test", List.of("-pl", ":mod", "--no-cache"));
            assertEquals(200, r3.statusCode(), r3.body());
            Map<String, Object> j3 = JsonIn.readAsMap(r3.body());
            assertEquals(0, ((Number) j3.get("exit")).intValue());
            String p3 = payloadAsJson(j3.get("payload"));
            assertFalse(p3.contains("\"cached-up-to-date\""), "--no-cache must bypass cache: " + p3);
            assertTrue(p3.contains("\"kind\":\"junit-fork\""), "--no-cache must run real junit-fork: " + p3);

            // 4. Break Calc.add -> check --paths mod/src/main/java/demo/Calc.java MUST FAIL (zero fake green)
            Files.writeString(repo.resolve("mod/src/main/java/demo/Calc.java"), """
                    package demo;
                    public class Calc {
                        public static int add(int a, int b) { return a - b; }
                    }
                    """);
            HttpResponse<String> r4 = postRun(http, port, repo, "check",
                    List.of("--paths", "mod/src/main/java/demo/Calc.java"));
            assertEquals(200, r4.statusCode(), r4.body());
            assertEquals(1, ((Number) JsonIn.readAsMap(r4.body()).get("exit")).intValue(),
                    "broken Calc.add must fail end-to-end check: " + r4.body());
        }
    }

    private static HttpResponse<String> postRun(HttpClient http, int port, Path repo,
                                                String cmd, List<String> args) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("projectDir", repo.toString());
        body.put("cmd", cmd);
        body.put("args", args);
        body.put("wait", true);
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/run"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonOut.write(body), StandardCharsets.UTF_8))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    /** payload is a structured array/object since the JsonIn multi-doc fix; render as JSON text. */
    private static String payloadAsJson(Object payload) {
        return payload instanceof String ? (String) payload : io.nop.ib.json.JsonOut.write(payload);
    }
}
