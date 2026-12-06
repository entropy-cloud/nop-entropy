package io.nop.ib.compile;

import io.nop.ib.index.UnitIndexer;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression pin for IB-FIX-7 (cobol-simulator toolkit-contract, 2026-12-06):
 * a main-fresh sibling whose test-jar fallback target/test-classes was never
 * created left a MISSING dir on the fast-path classpath; nop-javac's honest
 * pre-validation then hard-failed the compile with invalid-option-value
 * (displayed as 非法的编译选项取值:-classpath=&lt;dir&gt;) instead of treating the
 * absent reactor dir as the empty classpath segment Maven semantics imply.
 */
class TestMissingReactorTestClasspathDir {

    @Test
    void absentSiblingTestClassesDirIsMaterializedNotRejected(@TempDir Path repo) throws Exception {
        // dep: main products compiled + indexed (main-fresh), test sources
        // present but NEVER test-compiled -> target/test-classes does not exist
        Path depMain = repo.resolve("dep/src/main/java/example");
        Path depTest = repo.resolve("dep/src/test/java/example");
        Path depClasses = repo.resolve("dep/target/classes");
        Path mainTest = repo.resolve("main/src/test/java/example");
        Path mainClasses = repo.resolve("main/target/classes");
        for (Path dir : List.of(depMain, depTest, mainTest, mainClasses))
            Files.createDirectories(dir);

        Path depSource = depMain.resolve("Dep.java");
        Files.writeString(depSource, "package example; public class Dep { }");
        Files.writeString(depTest.resolve("DepHelper.java"),
                "package example; class DepHelper { int v() { return 1; } }");
        // the module under compile: trivial test source, does not even use dep —
        // the ONLY failure mode under test is the classpath pre-validation
        Files.writeString(mainTest.resolve("MainHelper.java"),
                "package example; class MainHelper { int v() { return 2; } }");

        var javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null,
                "-d", depClasses.toString(), depSource.toString()));

        IbModule dep = module("dep");
        dep.setTestSourceDir("dep/src/test/java");
        dep.setTestOutputDir("dep/target/test-classes");

        IbModule main = module("main");
        main.setTestSourceDir("main/src/test/java");
        main.setTestOutputDir("main/target/test-classes");
        // test-jar typed intra edge with NO tests jar in the local repo ->
        // ClasspathMaterializer falls back to the sibling's target/test-classes
        main.setExternalArtifacts(List.of("example:dep:jar:1:compile",
                "example:dep:test-jar:tests:1:test"));

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(dep);
        model.addModule(main);

        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(new UnitIndexer().scan("dep", List.of(depClasses), repo.resolve("dep")));

        assertTrue(!Files.exists(repo.resolve("dep/target/test-classes")),
                "precondition: sibling test-classes dir absent (cold worktree shape)");

        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("dep", "main"));
        plan.getCompileFiles().put("main", List.of("main/src/test/java/example/MainHelper.java"));
        IncrementalCompileExecutor.CompileOutcome outcome =
                new IncrementalCompileExecutor(model, store).compile(plan);

        assertTrue(outcome.isSuccess(),
                "absent sibling test-classes must not fail the compile, diagnostics="
                        + outcome);
        assertTrue(Files.isDirectory(repo.resolve("dep/target/test-classes")),
                "fix materializes the reactor dir as an empty classpath segment");
    }

    private static IbModule module(String name) {
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId(name);
        module.setVersion("1");
        module.setPackaging("jar");
        module.setBasedir(name);
        module.setSourceDir(name + "/src/main/java");
        module.setOutputDir(name + "/target/classes");
        return module;
    }
}
