package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.engine.SourceSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * design 12 pins (compile scope vs working-tree change set consistency).
 *
 * <p><b>Red-green evidence</b>: before the SourceSnapshot expansion, the fake-green
 * pin (test 1) failed with {@code scopeExpanded} missing and B.class stale —
 * {@code compile --paths A.java} compiled exactly one file while the working tree
 * held a modified B.java, and a dependent test would have run on old bytecode.
 * All fixtures here are NON-git directories: the design's owner directive is that
 * change detection must not depend on git at all.
 */
class TestCompileScopeExpansion {

    /** fixture: one module, two main sources, NO git repo. */
    private IbEngine setup() throws Exception {
        Path repo = Files.createTempDirectory("ib-scope");
        Files.createDirectories(repo.resolve(".nop-ib/units"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Files.createDirectories(repo.resolve("modA/src/main/java"));
        Files.writeString(repo.resolve("modA/src/main/java/A.java"),
                "public class A { public static final String V = \"v1\"; }\n");
        Files.writeString(repo.resolve("modA/src/main/java/B.java"),
                "public class B { public static final String W = \"w1\"; }\n");
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        Map<String, Object> mod = new java.util.LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "modA");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "modA");
        mod.put("dependencies", List.of());
        mod.put("compilerExecutions", List.of());
        mod.put("execExecutionIds", List.of());
        mod.put("surefire", new java.util.LinkedHashMap<>());
        mod.put("externalArtifacts", List.of());
        mod.put("resources", List.of());
        mod.put("testResources", List.of());
        mod.put("sourceDirectory", "modA/src/main/java");
        mod.put("outputDirectory", "modA/target/classes");
        mod.put("testOutputDirectory", "modA/target/test-classes");
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));
        return new IbEngine(repo);
    }

    private int compile(IbEngine engine, List<String> paths) {
        java.io.PrintWriter out = new java.io.PrintWriter(
                new java.io.ByteArrayOutputStream(), true);
        return CompileCommand.runCompile(engine, paths, null, "maven", true, true,
                out, out, io.nop.ib.cli.RunLog.start(engine.getRepoRoot(), "compile"));
    }

    private static String classText(Path repo, String name) throws Exception {
        Path cls = repo.resolve("modA/target/classes/" + name + ".class");
        assertTrue(Files.exists(cls), name + ".class must exist");
        byte[] bytes = Files.readAllBytes(cls);
        // constant-pool strings are stored as plain UTF-8 bytes
        return new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
    }

    /** design 12 §四 1 — the fake-green pin: a modified sibling source must compile. */
    @Test
    void modifiedSiblingCompilesWithPathsScope() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();

        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")),
                "first compile establishes baseline products + snapshot");
        String w1 = classText(repo, "B");
        assertTrue(w1.contains("w1"), "baseline B.class carries w1");

        // modify B WITHOUT naming it in --paths; non-git directory on purpose
        Files.writeString(repo.resolve("modA/src/main/java/B.java"),
                "public class B { public static final String W = \"w2\"; }\n");

        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.PrintWriter out = new java.io.PrintWriter(bytes, true);
        int code = CompileCommand.runCompile(engine, List.of("modA/src/main/java/A.java"),
                null, "maven", true, true, out, out,
                io.nop.ib.cli.RunLog.start(repo, "compile"));
        assertEquals(0, code);
        String json = bytes.toString();
        assertTrue(json.contains("scopeExpanded"),
                "feedback must disclose the expansion: " + json);
        assertTrue(classText(repo, "B").contains("w2"),
                "B.class must carry w2 — running on stale bytecode here was the "
                        + "silent fake green this design kills");
    }

    /**
     * 2026-12-04 cobol-simulator regression: two same-named default-package
     * {@code MyStub.java} fixtures under {@code src/test/resources} were picked
     * up as sources by the working-tree expansion and compiled together, failing
     * with "类重复: MyStub". Resource fixtures are copy/dispatch inputs, never
     * compilation units — even when the caller names one explicitly.
     */
    @Test
    void javaFixturesUnderTestResourcesAreNeverCompiled() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        engine.model().module("modA").getTestResourceDirs().add("modA/src/test/resources");
        Path stubA = repo.resolve("modA/src/test/resources/fixtures/a/MyStub.java");
        Path stubB = repo.resolve("modA/src/test/resources/fixtures/b/MyStub.java");
        Files.createDirectories(stubA.getParent());
        Files.createDirectories(stubB.getParent());
        Files.writeString(stubA, "public class MyStub { }\n");
        Files.writeString(stubB, "public class MyStub { }\n");

        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.PrintWriter out = new java.io.PrintWriter(bytes, true);
        int code = CompileCommand.runCompile(engine, List.of("modA/src/main/java/A.java"),
                null, "maven", true, true, out, out,
                io.nop.ib.cli.RunLog.start(repo, "compile"));
        assertEquals(0, code,
                "resource .java fixtures must not join the compile scope: " + bytes);
        assertFalse(Files.exists(repo.resolve("modA/target/test-classes/MyStub.class")),
                "a resource fixture must never produce a class product");

        // an explicit --paths entry still classifies by source root, not extension
        assertEquals(0, compile(engine, List.of("modA/src/test/resources/fixtures/a/MyStub.java")));
        assertFalse(Files.exists(repo.resolve("modA/target/test-classes/MyStub.class")),
                "naming a resource fixture in --paths must not compile it");
    }

    /**
     * design 12 §四 2 — stat drift must trigger hash confirmation. Content change
     * with SAME length and mtime (both restored) is the documented watch-only
     * residual (design 12 §2.1): the stat prefilter cannot see it, by contract
     * with Gradle/Bazel semantics. What IS guaranteed: any stat drift — here,
     * content change of equal length but new mtime — is confirmed by hash, so
     * equal-length edits are not missed.
     */
    @Test
    void equalLengthContentChangeWithStatDriftIsDetected() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));

        // equal length ("w1" -> "w9"), natural mtime drift: stat prefilter misses,
        // hash confirmation must catch it
        Files.writeString(repo.resolve("modA/src/main/java/B.java"),
                "public class B { public static final String W = \"w9\"; }\n");

        SourceSnapshot snapshot = new SourceSnapshot(engine);
        SourceSnapshot.Result result = snapshot.scan(engine.model(), List.of("modA"));
        assertTrue(result.dirtyFiles().contains("modA/src/main/java/B.java"),
                "hash confirmation must confirm stat-drifted files, catching "
                        + "equal-length edits the prefilter alone would miss");
    }

    /** design 12 §四 3 — touch (mtime drift, same content) is NOT dirty. */
    @Test
    void touchWithoutContentChangeIsClean() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));

        Path a = repo.resolve("modA/src/main/java/A.java");
        // force a stat drift: rewrite same content with a different mtime
        Files.copy(a, repo.resolve("modA/src/main/java/A.tmp"), StandardCopyOption.REPLACE_EXISTING);
        Files.move(repo.resolve("modA/src/main/java/A.tmp"), a, StandardCopyOption.REPLACE_EXISTING);

        SourceSnapshot snapshot = new SourceSnapshot(engine);
        SourceSnapshot.Result result = snapshot.scan(engine.model(), List.of("modA"));
        assertFalse(result.dirtyFiles().contains("modA/src/main/java/A.java"),
                "same content + drifted mtime = mtime drift, not dirty");
    }

    /**
     * design 12 §四 5 / review m5 — the dispatch selection face must NOT expand:
     * a modified B.java compiles (coverage face), but tests selected for a
     * --paths run naming only A.java must not grow because of B. End-to-end:
     * run TestCommand.test with a stub maven and assert the run stayed scoped.
     */
    @Test
    void selectionStaysCallerScoped() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        engine.model().module("modA").setTestSourceDir("modA/src/test/java");
        // Put real ATest (refs A via non-constant call) and BTest (refs B) under modA/src/test/java
        Path testSrcDir = repo.resolve("modA/src/test/java");
        Path testOutDir = repo.resolve("modA/target/test-classes");
        Files.createDirectories(testSrcDir);
        Files.createDirectories(testOutDir);
        Files.writeString(testSrcDir.resolve("ATest.java"),
                "public class ATest { Object a = new A(); public void $spock_feature_0_0() {} }\n");
        Files.writeString(testSrcDir.resolve("BTest.java"),
                "public class BTest { Object b = new B(); public void $spock_feature_0_0() {} }\n");
        assertEquals(0, compile(engine, List.of(
                "modA/src/main/java/A.java",
                "modA/src/test/java/ATest.java",
                "modA/src/test/java/BTest.java")));

        // dirty B: expands the COVERAGE face only
        Files.writeString(repo.resolve("modA/src/main/java/B.java"),
                "public class B { public static final String W = \"w2\"; }\n");

        List<String> dispatchedClasses = new java.util.ArrayList<>();
        TestCommand.ModuleRunFn orig = TestCommand.moduleRunFn;
        TestCommand.moduleRunFn = (eng, cache, force, mod, classes, runner, json, out, err, workers) -> {
            if (classes != null)
                dispatchedClasses.addAll(classes);
            TestCommand.TestRun run = new TestCommand.TestRun(mod.getArtifactId(), classes);
            run.kind = "junit-fork";
            return run;
        };
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.PrintWriter out = new java.io.PrintWriter(bytes, true);
            int code = TestCommand.test(engine,
                    List.of("modA/src/main/java/A.java"), null,
                    List.of(), false, true, false, "maven", false,
                    "junit", false, false, false, 0, out, out);
            assertEquals(0, code);
            assertTrue(dispatchedClasses.contains("ATest"),
                    "caller-scoped A.java must select ATest: " + dispatchedClasses);
            assertFalse(dispatchedClasses.contains("BTest"),
                    "selection face must NOT expand to BTest for dirty sibling B.java: " + dispatchedClasses);
            assertTrue(classText(repo, "B").contains("w2"),
                    "coverage face still compiles the dirty sibling");
        } finally {
            TestCommand.moduleRunFn = orig;
        }
    }

    /**
     * review F3 pin — deleted sibling source must have its orphaned class swept
     * even when --paths names only the surviving file. Red evidence: before the
     * fix the --paths branch ignored snapshot.deletedFiles() and B.class survived
     * (serving stale types to compiled dependents).
     */
    @Test
    void deletedSiblingClassIsSweptWithPathsScope() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));
        assertTrue(Files.exists(repo.resolve("modA/target/classes/B.class")));

        Files.delete(repo.resolve("modA/src/main/java/B.java"));
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));
        assertFalse(Files.exists(repo.resolve("modA/target/classes/B.class")),
                "orphaned B.class must be swept — a surviving old class is the "
                        + "silent fake green F3 kills");
    }

    /** review F4 pin — deletion converges: after one successful compile the
     *  deleted entry leaves the snapshot, so the bare change set stops reporting
     *  it (no git self-healing exists; the snapshot must converge on its own). */
    @Test
    void deletionConvergesInSnapshot() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));

        Files.delete(repo.resolve("modA/src/main/java/B.java"));
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));

        String snapshotJson = Files.readString(repo.resolve(".nop-ib/source-snapshot.json"));
        assertFalse(snapshotJson.contains("B.java"),
                "deleted entry must be removed from the snapshot at the success "
                        + "save point — otherwise every bare run re-reports it");

        // convergence: a fresh scan reports nothing
        SourceSnapshot snapshot = new SourceSnapshot(engine);
        SourceSnapshot.Result scan = snapshot.scan(engine.model(), List.of("modA"));
        assertTrue(scan.dirtyFiles().isEmpty() && scan.deletedFiles().isEmpty(),
                "change set must be empty after convergence");
    }

    /** review F6 pin — a snapshot persistence failure must degrade quietly:
     *  the compile still succeeds (the snapshot is a cache, never a correctness
     *  authority). Red evidence: pre-F6 save() let the IOException escape through
     *  runCompile's success tail, turning EXIT_OK into a thrown failure. */
    @Test
    void snapshotWriteFailureDegradesQuietly() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        // make persistence impossible: the snapshot path is a DIRECTORY
        Files.createDirectories(repo.resolve(".nop-ib/source-snapshot.json"));

        int code = compile(engine, List.of("modA/src/main/java/A.java"));
        assertEquals(0, code,
                "compile must succeed even when the snapshot cannot be written");
        assertTrue(Files.exists(repo.resolve("modA/target/classes/A.class")));
    }
}
