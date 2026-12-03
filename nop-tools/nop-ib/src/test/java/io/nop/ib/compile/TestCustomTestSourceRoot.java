package io.nop.ib.compile;

import io.nop.ib.index.UnitIndexer;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.ModuleGraph;
import io.nop.ib.scope.PlanResult;
import io.nop.ib.scope.ScopePlanner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCustomTestSourceRoot {
    @Test
    void configuredTestSourceRootUsesTestOutput(@TempDir Path repo) throws Exception {
        Path main = repo.resolve("module/src/main/java/example/Source.java");
        Path test = repo.resolve("module/tests/java/example/Helper.java");
        Path classes = repo.resolve("module/target/classes");
        Path testClasses = repo.resolve("module/target/test-classes");
        for (Path dir : List.of(main.getParent(), test.getParent(), classes, testClasses))
            Files.createDirectories(dir);
        Files.writeString(main, "package example; public class Source { }");
        Files.writeString(test, "package example; public class Helper { }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), main.toString()));
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setVersion("1");
        module.setPackaging("jar");
        module.setBasedir("module");
        module.setSourceDir("module/src/main/java");
        module.setTestSourceDir("module/tests/java");
        module.setOutputDir("module/target/classes");
        module.setTestOutputDir("module/target/test-classes");
        module.setExternalArtifacts(List.of());
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(module);
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(new UnitIndexer().scan("module", List.of(classes, testClasses), repo.resolve("module")));
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("module"));
        plan.getCompileFiles().put("module", List.of("module/tests/java/example/Helper.java"));

        ScopePlanner planner = new ScopePlanner(model, new ModuleGraph(model),
                id -> store.exists(id) ? store.load(id) : null);
        PlanResult predicted = planner.plan(List.of("module/tests/java/example/Helper.java"), null, false);
        assertTrue(predicted.requiresMavenFallback(), "unsupported source layout must be delegated explicitly");

        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);

        assertFalse(outcome.isSuccess(), "the fast-path executor must reject unsupported source layouts");
        assertTrue(executor.getDiagnostics().get("module").toString().contains("source"));
        assertFalse(Files.exists(classes.resolve("example/Helper.class")), "test product must not shadow main output");
    }
}
