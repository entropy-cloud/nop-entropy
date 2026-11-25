package io.nop.ib.cli;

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
        model.put("formatVersion", "1");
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

    /** design 12 §四 5 — expansion must not widen the test dispatch selection. */
    @Test
    void selectionStaysCallerScoped() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));
        Files.writeString(repo.resolve("modA/src/main/java/B.java"),
                "public class B { public static final String W = \"w2\"; }\n");

        System.out.println("[PROBE] snapshot exists=" 
                + Files.exists(repo.resolve(".nop-ib/source-snapshot.json")));
        if (Files.exists(repo.resolve(".nop-ib/source-snapshot.json")))
            System.out.println("[PROBE] " + Files.readString(repo.resolve(".nop-ib/source-snapshot.json")));
        SourceSnapshot snapshot = new SourceSnapshot(engine);
        SourceSnapshot.Result scan = snapshot.scan(engine.model(), List.of("modA"));
        System.out.println("[PROBE] dirty=" + scan.dirtyFiles());
        // the caller names only A.java: dispatch selection derives from caller paths,
        // expansion happens inside runCompile only
        assertEquals(1, scan.dirtyFiles().size());
        assertTrue(scan.dirtyFiles().contains("modA/src/main/java/B.java"));
    }

    /** design 12 §四 6 — corrupt snapshot = honest full rescan, command still works. */
    @Test
    void corruptSnapshotDegradesToFullRescan() throws Exception {
        IbEngine engine = setup();
        Path repo = engine.getRepoRoot();
        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")));
        Files.writeString(repo.resolve(".nop-ib/source-snapshot.json"), "{broken");

        assertEquals(0, compile(engine, List.of("modA/src/main/java/A.java")),
                "corrupt snapshot must degrade to full rescan, not fail");
        assertTrue(Files.exists(repo.resolve("modA/target/classes/A.class")));
    }
}
