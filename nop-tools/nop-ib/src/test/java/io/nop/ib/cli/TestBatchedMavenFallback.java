package io.nop.ib.cli;

import io.nop.ib.engine.IbEngine;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-11-25 defect pin (live, graph-ir session): modules whose test products are
 * missing each triggered their own serial {@code mvn -pl :X -am test} delegation
 * inside the sweep. Because every {@code -am} rebuilt AND re-tested the whole
 * upstream chain, N wiped modules cost O(N × upstream) Maven work — measured worse
 * than a single parallel reactor (nop-stream-runtime's 383-test suite re-ran under
 * every downstream module's delegation, jobs ran 20+ minutes).
 *
 * <p>Fix: all widened modules are batched into ONE delegation carrying the full
 * {@code -pl :a,:b,...} selector list plus {@code -T 1C}. This test stubs the
 * Maven binary via {@code nop.ib.maven} and asserts the emitted command shape.
 */
class TestBatchedMavenFallback {

    private IbEngine setupTwoWidenedModules(List<String> capturedCommands,
                                            Path captureFile) throws Exception {
        Path repo = Files.createTempDirectory("ib-batch-fallback");
        Files.createDirectories(repo.resolve(".nop-ib/units"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", "1");
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        java.util.List<Map<String, Object>> mods = new java.util.ArrayList<>();
        for (String name : new String[]{"modA", "modB"}) {
            Map<String, Object> mod = new java.util.LinkedHashMap<>();
            mod.put("groupId", "g");
            mod.put("artifactId", name);
            mod.put("version", "1");
            mod.put("packaging", "jar");
            mod.put("basedir", name);
            mod.put("dependencies", List.of());
            mod.put("compilerExecutions", List.of());
            mod.put("execExecutionIds", List.of());
            mod.put("surefire", new java.util.LinkedHashMap<>());
            mod.put("externalArtifacts", List.of());
            mod.put("resources", List.of());
            mod.put("testResources", List.of());
            mod.put("testSourceDirectory", name + "/src/test/java");
            mod.put("outputDirectory", name + "/target/classes");
            mod.put("testOutputDirectory", name + "/target/test-classes");
            mods.add(mod);
            // test source dir exists but test PRODUCTS missing — the widened shape
            Files.createDirectories(repo.resolve(name + "/src/test/java"));
            Files.createDirectories(repo.resolve(name + "/target/classes"));
            Files.writeString(repo.resolve(name + "/target/classes/A.class"), "x");
        }
        model.put("modules", mods);
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        return new IbEngine(repo);
    }

    private String writeFakeMaven(Path repo) throws Exception {
        // records its argv to a file then exits 0 — a delegation stub
        Path script = repo.resolve("fake-mvn");
        Path log = repo.resolve("mvn-argv.log");
        Files.writeString(script, "#!/bin/bash\necho \"$@\" >> " + log + "\nexit 0\n");
        script.toFile().setExecutable(true);
        return script.toString();
    }

    @Test
    void widenedModulesShareOneDelegationWithThreadFlag() throws Exception {
        List<String> captured = new java.util.ArrayList<>();
        Path probe = Files.createTempFile("ib-batch-probe", "");
        IbEngine engine = setupTwoWidenedModules(captured, probe);
        String fakeMvn = writeFakeMaven(engine.getRepoRoot());

        String old = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMvn);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
            TestCommand.test(engine,
                    List.of("modA/pom.xml", "modB/pom.xml"), null,
                    List.of(), false, true, false, "maven", false,
                    "junit", false, false, true, 0,
                    new java.io.PrintWriter(out, true), new java.io.PrintWriter(err, true));
        } finally {
            if (old == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", old);
        }

        Path log = engine.getRepoRoot().resolve("mvn-argv.log");
        assertTrue(Files.exists(log), "a Maven delegation must have been issued");
        String argv = Files.readString(log);
        long lines = argv.lines().filter(s -> s.contains("test")).count();
        assertEquals(1, lines,
                "both widened modules must share ONE delegation, not one per module; got:\n" + argv);
        assertTrue(argv.contains(":modA") && argv.contains(":modB"),
                "the single delegation must carry both selectors; got: " + argv);
        assertTrue(argv.contains("-T 1C"),
                "the batched delegation must enable Maven parallel builds; got: " + argv);
        assertFalse(argv.contains("-am -am"), "no duplicated -am flag");
    }
}
