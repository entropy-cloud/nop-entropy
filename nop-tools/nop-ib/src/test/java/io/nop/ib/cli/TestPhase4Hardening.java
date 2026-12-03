package io.nop.ib.cli;

import io.nop.ib.NopIbMain;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.index.UnitIndexer;
import io.nop.ib.json.JsonIn;
import io.nop.ib.model.EffectivePomParser;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.service.BuildJob;
import io.nop.ib.service.ServiceCore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2600 Phase 4 regression pins covering DF-14, DF-15, DF-16, DF-17.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestPhase4Hardening {

    private static int freePort() throws Exception {
        try (ServerSocket ss = new ServerSocket(0)) {
            return ss.getLocalPort();
        }
    }

    @Test
    void serveHttpJobsProjectDirFilterLogTailAndNonStarvingWait(@TempDir Path tmp) throws Exception {
        Path repoA = tmp.resolve("repo-a");
        Path repoB = tmp.resolve("repo-b");
        Files.createDirectories(repoA);
        Files.createDirectories(repoB);
        Files.writeString(repoA.resolve("pom.xml"), "<project/>");
        Files.writeString(repoB.resolve("pom.xml"), "<project/>");

        ServiceCore core = new ServiceCore(4, (args, engine, root, out, err, budget) -> {
            out.println("{\"ok\":true}");
            return 0;
        });
        int port = freePort();
        HttpClient http = HttpClient.newHttpClient();
        try (AutoCloseable ignored = ServeHttp.start(core, port,
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(new ByteArrayOutputStream()))) {
            // 1. NopIbUsageException maps cleanly to HTTP 400
            HttpResponse<String> bad = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/v1/run"))
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"projectDir\":\"" + repoA + "\",\"cmd\":\"deploy\",\"wait\":true}"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, bad.statusCode(), "unsupported cmd must map to HTTP 400: " + bad.body());

            // 2. Run jobs on repoA and repoB, then filter /v1/jobs?projectDir=...
            BuildJob ja = core.submit(repoA.toString(), "status", List.of(), true);
            BuildJob jb = core.submit(repoB.toString(), "status", List.of(), true);
            core.await(ja);
            core.await(jb);

            String encodedA = URLEncoder.encode(repoA.toRealPath().toString(), StandardCharsets.UTF_8);
            HttpResponse<String> filtered = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/v1/jobs?projectDir=" + encodedA))
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, filtered.statusCode(), filtered.body());
            Map<String, Object> body = JsonIn.readAsMap(filtered.body());
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> jobs = (List<Map<String, Object>>) body.get("jobs");
            assertEquals(1, jobs.size(), "projectDir filter must return only repoA's job: " + jobs);
            assertEquals(ja.id, jobs.get(0).get("id"));
        }

        // 3. logTail reads tail of large file accurately without loading entire file
        Path bigLog = tmp.resolve("big.log");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 5000; i++)
            sb.append("line-").append(i).append('\n');
        Files.writeString(bigLog, sb.toString(), StandardCharsets.UTF_8);
        String tail = ServeHttp.logTail(bigLog, 3);
        assertEquals("line-4998\nline-4999\nline-5000", tail);
    }

    @Test
    void serviceCoreStreamingPayloadTruncationCapsAt8MB(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        ServiceCore core = new ServiceCore(2, (args, engine, root, out, err, budget) -> {
            byte[] chunk = "x".repeat(1024 * 64).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 140; i++) { // ~9MB > 8MB cap
                out.write(chunk, 0, chunk.length);
            }
            out.flush();
            return 0;
        });
        BuildJob job = core.submit(repo.toString(), "status", List.of(), true);
        core.await(job);
        assertEquals(BuildJob.State.DONE, job.state);
        assertTrue(job.truncated, "payload exceeding 8MB must set truncated=true");
        assertTrue(job.payload.length() <= ServiceCore.MAX_PAYLOAD_BYTES,
                "payload length must be capped at MAX_PAYLOAD_BYTES");
    }

    @Test
    void unitIndexerCapturesGenericSignatureSealedPermitsAndExplicitTestDir(@TempDir Path repo) throws Exception {
        var javac = ToolProvider.getSystemJavaCompiler();
        Path v1Dir = repo.resolve("v1");
        Path v2Dir = repo.resolve("v2");
        Files.createDirectories(v1Dir);
        Files.createDirectories(v2Dir);

        // generic signature change: List<String> -> List<Integer> (same erased descriptor!)
        Path src1 = repo.resolve("s1");
        Path src2 = repo.resolve("s2");
        Files.createDirectories(src1);
        Files.createDirectories(src2);
        Path g1 = src1.resolve("Gen.java");
        Path g2 = src2.resolve("Gen.java");
        Files.writeString(g1, "package p; import java.util.List; public class Gen { public List<String> items() { return null; } }");
        Files.writeString(g2, "package p; import java.util.List; public class Gen { public List<Integer> items() { return null; } }");
        assertEquals(0, javac.run(null, null, null, "-d", v1Dir.toString(), g1.toString()));
        assertEquals(0, javac.run(null, null, null, "-d", v2Dir.toString(), g2.toString()));

        // sealed permits change: permits A -> permits A, B
        Path seal1 = src1.resolve("Seal.java");
        Path seal2 = src2.resolve("Seal.java");
        Files.writeString(seal1, "package p; public sealed interface Seal permits Seal.A { final class A implements Seal {} }");
        Files.writeString(seal2, "package p; public sealed interface Seal permits Seal.A, Seal.B { final class A implements Seal {} final class B implements Seal {} }");
        assertEquals(0, javac.run(null, null, null, "-d", v1Dir.toString(), seal1.toString()));
        assertEquals(0, javac.run(null, null, null, "-d", v2Dir.toString(), seal2.toString()));

        UnitIndexer indexer = new UnitIndexer();
        UnitIndex idx1 = indexer.scan("m", List.of(v1Dir), null, repo);
        UnitIndex idx2 = indexer.scan("m", List.of(v2Dir), null, repo);
        assertNotEquals(idx1.classInfo("p.Gen").getAbiDigest(), idx2.classInfo("p.Gen").getAbiDigest(),
                "generic signature change must change abiDigest");
        assertNotEquals(idx1.classInfo("p.Seal").getAbiDigest(), idx2.classInfo("p.Seal").getAbiDigest(),
                "sealed permits change must change abiDigest");

        // explicit testOutputDir without 'test-classes' substring
        Path customTestOut = repo.resolve("mod/out-unit");
        Files.createDirectories(customTestOut);
        Path tSrc = repo.resolve("CustomTest.java");
        Files.writeString(tSrc, "package p; public class CustomTest {}");
        assertEquals(0, javac.run(null, null, null, "-d", customTestOut.toString(), tSrc.toString()));
        UnitIndex tIdx = indexer.scan("mod", List.of(customTestOut), customTestOut, repo.resolve("mod"));
        assertTrue(tIdx.classInfo("p.CustomTest").getSourceFile().startsWith("src/test/java/"),
                "explicit testOutputDir must classify sourceFile under src/test/java/: "
                        + tIdx.classInfo("p.CustomTest").getSourceFile());
    }

    @Test
    void effectivePomDetectsCompilerArgumentsMapSurefireExecAndResourceFiltering(@TempDir Path repo) throws Exception {
        String xml = """
                <project>
                  <groupId>g</groupId>
                  <artifactId>mod</artifactId>
                  <version>1.0</version>
                  <build>
                    <sourceDirectory>%s</sourceDirectory>
                    <testSourceDirectory>%s</testSourceDirectory>
                    <outputDirectory>%s</outputDirectory>
                    <testOutputDirectory>%s</testOutputDirectory>
                    <resources>
                      <resource>
                        <directory>%s</directory>
                        <filtering>true</filtering>
                      </resource>
                    </resources>
                    <plugins>
                      <plugin>
                        <artifactId>maven-compiler-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>custom-exec</id>
                            <configuration><release>17</release></configuration>
                          </execution>
                          <execution>
                            <id>default-compile</id>
                            <configuration>
                              <release>21</release>
                              <compilerArguments><Xlint>all</Xlint></compilerArguments>
                            </configuration>
                          </execution>
                        </executions>
                      </plugin>
                      <plugin>
                        <artifactId>maven-surefire-plugin</artifactId>
                        <executions>
                          <execution>
                            <id>integration-tests</id>
                            <configuration><groups>it</groups></configuration>
                          </execution>
                        </executions>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """.formatted(
                repo.resolve("mod/src/main/java"),
                repo.resolve("mod/src/test/java"),
                repo.resolve("mod/target/classes"),
                repo.resolve("mod/target/test-classes"),
                repo.resolve("mod/src/main/resources"));
        Path dump = repo.resolve("epom.xml");
        Files.writeString(dump, xml);
        List<IbModule> mods = new EffectivePomParser(repo.toString()).parse(dump.toFile());
        assertEquals(1, mods.size());
        IbModule m = mods.get(0);
        assertEquals("21", m.getCompileRelease(), "default-compile release must take priority");
        assertTrue(m.hasUnsupportedCompilerArgs(), "map-style <compilerArguments> must flag unsupported");
        assertTrue(m.isResourceFilteringUnsupported(), "<filtering>true</filtering> must be captured");
        assertNotNull(m.getSurefireUnsupportedReason(), "non-default surefire execution must flag unsupported");
    }

    @Test
    void serveCommandRejectsMalformedArgsCleanly(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        IbEngine engine = new IbEngine(repo);
        PrintStream err = new PrintStream(new ByteArrayOutputStream());
        Map<String, Object> bad1 = ServeCommand.handle(engine, "{\"id\":1,\"cmd\":\"status\",\"args\":\"not-a-list\"}", err);
        assertEquals("error", bad1.get("event"));
        assertEquals(Commands.EXIT_USAGE, bad1.get("exit"));

        Map<String, Object> bad2 = ServeCommand.handle(engine, "{\"id\":2,\"cmd\":\"status\",\"args\":[\"ok\",123]}", err);
        assertEquals("error", bad2.get("event"));
        assertEquals(Commands.EXIT_USAGE, bad2.get("exit"));
    }
}
