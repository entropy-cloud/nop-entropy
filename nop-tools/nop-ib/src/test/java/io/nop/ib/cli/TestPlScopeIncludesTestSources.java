package io.nop.ib.cli;
  
import io.nop.ib.model.IbModel;
import io.nop.ib.engine.IbEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 11 closure-audit MUST FIX regression pin: the {@code -pl} compile scope
 * must include TEST sources — previously only {@code sourceDir} was enumerated,
 * so {@code test -pl :mod} served stale target/test-classes for a changed test
 * source (fake green: run count frozen while the file had changed).
 */
class TestPlScopeIncludesTestSources {
    @TempDir
    Path repo;

    @Test
    void windowsEnumeratedPathsUseCanonicalSeparators() {
        assertEquals("fixture/src/test/java/g/FixTest.java",
                CompileCommand.canonicalSourcePath("fixture\\src\\test\\java\\g\\FixTest.java"));
        assertEquals("fixture/src/main/java/g/_gen/Generated.java",
                CompileCommand.canonicalSourcePath("fixture\\src\\main\\java\\g\\_gen\\Generated.java"));
    }

    @Test
    void testSourceChangeCompilesUnderPlScope() throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> mod = new java.util.LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "fixture");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "fixture");
        mod.put("dependencies", List.of());
        mod.put("compilerExecutions", List.of(Map.of("id", "default",
                "release", Integer.toString(Runtime.version().feature()))));
        mod.put("execExecutionIds", List.of());
        mod.put("surefire", new java.util.LinkedHashMap<>());
        mod.put("externalArtifacts", List.of());
        mod.put("resources", List.of());
        mod.put("testResources", List.of());
        // Model output facts are repository-relative; the executor resolves them
        // against the fixture root before passing them to javac.
        mod.put("outputDirectory", "fixture/target/classes");
        mod.put("testOutputDirectory", "fixture/target/test-classes");
        mod.put("sourceDirectory", "fixture/src/main/java");
        mod.put("testSourceDirectory", "fixture/src/test/java");
        Files.createDirectories(repo.resolve("fixture/target/classes"));
        Files.createDirectories(repo.resolve("fixture/target/test-classes"));
        Map<String, Object> model = new java.util.LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new java.util.LinkedHashMap<>());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"),
                io.nop.ib.json.JsonOut.write(model));

        Files.createDirectories(repo.resolve("fixture/src/test/java/g"));
        Path testSrc = repo.resolve("fixture/src/test/java/g/FixTest.java");
        Files.writeString(testSrc, "package g;\npublic class FixTest { public int v() { return 1; } }\n");

        IbEngine engine = new IbEngine(repo);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        int code = CompileCommand.runCompile(engine, null, ":fixture", "fail", false, true,
                new java.io.PrintWriter(out, true), new java.io.PrintWriter(err, true),
                RunLog.start(repo, "compile"));
        assertEquals(Commands.EXIT_OK, code, () -> "err=" + err + " out=" + out);
        // the test source is IN the compile scope: exactly 1 file compiled (the
        // test source — previously the -pl enumeration was main-only and this
        // compile was silently empty)
        assertTrue(out.toString().contains("\"files\":1"), "test source must be compiled: " + out);
        assertTrue(Files.isRegularFile(repo.resolve("fixture/target/test-classes/g/FixTest.class")),
                "test class must be written to test output");
    }
}
