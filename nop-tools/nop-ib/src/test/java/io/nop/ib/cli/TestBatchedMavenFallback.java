package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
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

    @org.junit.jupiter.api.AfterEach
    void cleanupTempDirs() throws Exception {
        for (Path dir : TEMP_DIRS) {
            if (Files.exists(dir)) {
                try (var s = Files.walk(dir)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
            }
        }
        TEMP_DIRS.clear();
    }

    private static final java.util.List<Path> TEMP_DIRS = new java.util.ArrayList<>();


    private IbEngine setupTwoWidenedModules() throws Exception {
        Path repo = Files.createTempDirectory("ib-batch-fallback");
        TEMP_DIRS.add(repo);
        return setupAt(repo);
    }

    private IbEngine setupAt(Path repo) throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib/units"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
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
        Files.writeString(script, "#!/bin/bash\nprintf '[%s]' \"$@\" >> " + log + "\necho >> " + log + "\nexit 0\n");
        script.toFile().setExecutable(true);
        return script.toString();
    }

    @Test
    void widenedModulesShareOneDelegationWithThreadFlag() throws Exception {
        IbEngine engine = setupTwoWidenedModules();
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
        assertTrue(argv.contains("[:modA,:modB]"),
                "the single delegation must carry both selectors; got: " + argv);
        assertTrue(argv.contains("[-T][1C]"),
                "the batched delegation must enable Maven parallel builds; got: " + argv);
        int amOccurrences = argv.split("\\[-am\\]", -1).length - 1;
        assertEquals(1, amOccurrences, "batched delegation must pass -am exactly once; got: " + argv);
    }
    /**
     * review F2 pin — the SAME batching contract must hold for the `-pl` dispatch
     * branch. Red evidence: the batch fill used to live after the -pl branch's
     * early return (dead code), so `-pl a,b` with missing test products issued one
     * serial `-pl :X -am test` per module (MAVEN_GATE permit=1 made the parallel
     * futures sequential).
     */
    @Test
    void plScopeAlsoBatchesWidenedModules() throws Exception {
        Path repo = Files.createTempDirectory("ib-batch-pl");
        IbEngine engine = setupAt(repo);
        String fakeMvn = writeFakeMaven(repo);

        String old = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMvn);
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.PrintWriter out = new java.io.PrintWriter(bytes, true);
            int code = TestCommand.test(engine, null, "modA,modB",
                    List.of(), false, true, false, "maven", false,
                    "junit", false, false, true, 0, out, out);
            assertEquals(0, code, "batched run must succeed");
        } finally {
            if (old == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", old);
        }

        Path log = repo.resolve("mvn-argv.log");
        assertTrue(Files.exists(log));
        String argv = Files.readString(log);
        assertEquals(1, argv.lines().filter(s -> s.contains("test")).count(),
                "-pl scope must share ONE delegation too; got:\n" + argv);
        assertTrue(argv.contains("[:modA,:modB]") && argv.contains("[-T][1C]"),
                "single batched delegation with both selectors + parallel flag; got: " + argv);
    }

    /** review F1 pin — the short-circuit guard refuses to swallow unrelated
     *  fallback obligations: compileModules outside the batch's -am closure must
     *  NOT be covered. */
    @Test
    void batchCoverageGuardRejectsUnrelatedCompileModules() throws Exception {
        io.nop.ib.scope.PlanResult plan = new io.nop.ib.scope.PlanResult();
        plan.setCompileModules(List.of("modMain")); // unrelated module
        boolean covered = TestCommand.batchCoversCompileModules(null, plan,
                java.util.Set.of("modW1", "modW2"));
        assertFalse(covered, "unrelated compileModules must not be short-circuited");

        // positive case needs module facts: with a real model the widened member
        // itself is trivially covered
        Path repo2 = Files.createTempDirectory("ib-batch-guard");
        IbEngine engine2 = setupAt(repo2);
        io.nop.ib.scope.PlanResult plan2 = new io.nop.ib.scope.PlanResult();
        plan2.setCompileModules(List.of("modA"));
        assertTrue(TestCommand.batchCoversCompileModules(engine2.model(), plan2,
                java.util.Set.of("modA", "modB")), "widened member itself is covered");
    }

    /** review-round pin — the coverage guard must include TRANSITIVE upstream:
     *  widened modC depends on modB depends on modA; compileModules={modA} must
     *  count as covered even though modA is not a widened member itself. */
    @Test
    void batchCoverageIncludesTransitiveUpstream() throws Exception {
        Path repo = Files.createTempDirectory("ib-batch-chain");
        TEMP_DIRS.add(repo);
        Files.createDirectories(repo.resolve(".nop-ib/units"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        java.util.List<java.util.Map<String, Object>> mods = new java.util.ArrayList<>();
        for (String name : new String[]{"modA", "modB", "modC"}) {
            java.util.Map<String, Object> mod = new java.util.LinkedHashMap<>();
            mod.put("groupId", "g");
            mod.put("artifactId", name);
            mod.put("version", "1");
            mod.put("packaging", "jar");
            mod.put("basedir", name);
            mod.put("compilerExecutions", List.of());
            mod.put("execExecutionIds", List.of());
            mod.put("surefire", new java.util.LinkedHashMap<>());
            mod.put("externalArtifacts", List.of());
            mod.put("resources", List.of());
            mod.put("testResources", List.of());
            mod.put("outputDirectory", name + "/target/classes");
            mod.put("testOutputDirectory", name + "/target/test-classes");
            if (name.equals("modB"))
                mod.put("dependencies", List.of(java.util.Map.of("ga", "g:modA",
                        "scope", "compile", "type", "jar", "classifier", "", "optional", false)));
            if (name.equals("modC"))
                mod.put("dependencies", List.of(java.util.Map.of("ga", "g:modB",
                        "scope", "compile", "type", "jar", "classifier", "", "optional", false)));
            mods.add(mod);
        }
        java.util.Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        model.put("modules", mods);
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        IbEngine engine = new IbEngine(repo);

        io.nop.ib.scope.PlanResult plan = new io.nop.ib.scope.PlanResult();
        plan.setCompileModules(List.of("modA"));
        assertTrue(TestCommand.batchCoversCompileModules(engine.model(), plan,
                java.util.Set.of("modC")), "transitive upstream of the widened set is covered");
    }
}
