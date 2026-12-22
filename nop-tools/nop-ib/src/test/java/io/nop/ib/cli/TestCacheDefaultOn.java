package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.NopIbMain;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.ClassInfo;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral pins for DF-03 / TEST-01: green-result cache is ON by default for
 * {@code test}/{@code check}; {@code --no-cache} disables cache lookup and
 * {@code --force} bypasses a hit for a single invocation.
 */
class TestCacheDefaultOn {

    private Path seededRepo() throws Exception {
        Path repo = Files.createTempDirectory("ib-cache-def");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.createDirectories(repo.resolve("fixture/src/test/java/g"));
        Files.writeString(repo.resolve("fixture/src/test/java/g/FixTest.java"),
                "package g;\nclass FixTest {}\n");
        Files.createDirectories(repo.resolve("fixture/target/classes"));
        Files.createDirectories(repo.resolve("fixture/target/test-classes"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new LinkedHashMap<>());
        Map<String, Object> mod = new LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "fixture");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "fixture");
        mod.put("sourceDirectory", "fixture/src/main/java");
        mod.put("testSourceDirectory", "fixture/src/test/java");
        mod.put("outputDirectory", "fixture/target/classes");
        mod.put("testOutputDirectory", "fixture/target/test-classes");
        mod.put("dependencies", List.of());
        mod.put("compilerExecutions", List.of());
        mod.put("execExecutionIds", List.of());
        mod.put("surefire", new LinkedHashMap<>());
        mod.put("externalArtifacts", List.of());
        mod.put("resources", List.of());
        mod.put("testResources", List.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));

        IbEngine engine = new IbEngine(repo);
        UnitIndex index = UnitIndex.empty("fixture");
        ClassInfo info = new ClassInfo();
        info.setClassName("g.FixTest");
        info.setContentHash("h1");
        info.setAbiDigest("abi1");
        info.setSourceFile("src/test/java/g/FixTest.java");
        index.put(info);
        engine.getUnitStore().save(index);

        IbModule module = engine.model().module("fixture");
        TestCacheStore cache = new TestCacheStore(engine);
        String fp = cache.fingerprint(engine, module);
        cache.record("fixture", fp, 0, 7, 0, 0, 0);
        cache.save();
        return repo;
    }

    private record RunOut(int code, String stdout, String stderr) {
    }

    private RunOut runPl(Path repo, String... extraFlags) {
        List<String> args = new ArrayList<>(List.of("test", "-pl", ":fixture", "--no-compile", "--json"));
        args.addAll(List.of(extraFlags));
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = NopIbMain.run(args.toArray(new String[0]), repo,
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        return new RunOut(code, outBuf.toString(StandardCharsets.UTF_8),
                errBuf.toString(StandardCharsets.UTF_8));
    }

    @Test
    void defaultServesCachedGreenHit() throws Exception {
        RunOut r = runPl(seededRepo());
        assertEquals(0, r.code, "default cached green exits 0: " + r.stderr);
        assertTrue(r.stdout.contains("\"cached-up-to-date\""),
                "default run must serve cached-up-to-date: " + r.stdout);
        assertTrue(r.stdout.contains("\"cached\":true"),
                "default cached hit must set cached:true: " + r.stdout);
    }

    @Test
    void noCacheSkipsCachedGreenHit() throws Exception {
        RunOut r = runPl(seededRepo(), "--no-cache");
        assertEquals(0, r.code, "--no-cache run exits 0: " + r.stderr);
        assertFalse(r.stdout.contains("\"cached-up-to-date\""),
                "--no-cache must bypass the seeded green cache: " + r.stdout);
        assertFalse(r.stdout.contains("\"cached\":true"),
                "--no-cache must never report cached:true: " + r.stdout);
    }

    @Test
    void forceBypassesCachedGreenHit() throws Exception {
        RunOut r = runPl(seededRepo(), "--force");
        assertEquals(0, r.code, "--force run exits 0: " + r.stderr);
        assertFalse(r.stdout.contains("\"cached-up-to-date\""),
                "--force must bypass the seeded green cache: " + r.stdout);
    }

    @Test
    void cacheFlagStillAcceptedAndServesHit() throws Exception {
        RunOut r = runPl(seededRepo(), "--cache");
        assertEquals(0, r.code, "--cache must remain accepted: " + r.stderr);
        assertTrue(r.stdout.contains("\"cached-up-to-date\""),
                "--cache explicit no-op keeps default cache-on behavior: " + r.stdout);
    }
}
