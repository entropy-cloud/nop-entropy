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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestResourceReconcileFailure {
    @Test
    void affectedResourceCopyFailureCannotReturnGreen(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo, "selected");
        f.addBrokenResource("selected");
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(f.model, f.store);

        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan());

        assertFalse(outcome.isSuccess(), "a required resource copy failure must fail the build");
        assertTrue(executor.getDiagnostics().containsKey("selected"));
    }

    @Test
    void upstreamResourceCopyFailureCannotReturnGreen(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo, "selected");
        f.model.addModule(module("upstream"));
        f.model.module("selected").getDependencies().add(IbModule.DepEdge.fromMap(java.util.Map.of(
                "ga", "example:upstream", "scope", "compile")));
        f.addBrokenResource("upstream");
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(f.model, f.store);

        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan());

        assertFalse(outcome.isSuccess(), "an upstream resource copy failure must fail the build");
        assertTrue(executor.getDiagnostics().containsKey("upstream"));
    }

    @Test
    void unrelatedResourceCopyFailureDoesNotBlockScopedCompile(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo, "selected");
        IbModule unrelated = module("unrelated");
        f.model.addModule(unrelated);
        f.addBrokenResource("unrelated");

        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(f.model, f.store)
                .compile(f.plan());

        assertTrue(outcome.isSuccess(), "unrelated resource failures must not block a scoped compile");
        assertTrue(outcome.toMap().containsKey("resourcesReconciled"), "unrelated failure must remain visible");
    }

    private static final class Fixture {
        final IbModel model = new IbModel();
        final UnitIndexStore store;
        final Path repo;
        final String selected;

        Fixture(Path repo, String selected) throws Exception {
            this.repo = repo;
            this.selected = selected;
            Path source = repo.resolve(selected + "/src/main/java/example/Source.java");
            Path output = repo.resolve(selected + "/target/classes");
            Files.createDirectories(source.getParent());
            Files.createDirectories(output);
            Files.writeString(source, "package example; public class Source { }");
            assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                    "-d", output.toString(), source.toString()));
            model.setRepoRoot(repo.toString());
            model.setLocalRepo(repo.resolve("local-repo").toString());
            model.addModule(module(selected));
            store = new UnitIndexStore(repo);
            store.save(new UnitIndexer().scan(selected, List.of(output), repo.resolve(selected)));
        }

        void addBrokenResource(String id) throws Exception {
            IbModule module = model.module(id);
            module.getResourceDirs().add(id + "/src/main/resources");
            Path source = repo.resolve(id + "/src/main/resources/config/settings.txt");
            Path conflict = repo.resolve(id + "/target/classes/config");
            Files.createDirectories(source.getParent());
            Files.writeString(source, "value");
            Files.createDirectories(conflict.getParent());
            Files.writeString(conflict, "not a directory");
        }

        PlanResult plan() {
            PlanResult plan = new PlanResult();
            plan.setCompileModules(List.of(selected));
            plan.getCompileFiles().put(selected, List.of(selected + "/src/main/java/example/Source.java"));
            return plan;
        }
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
        module.setExternalArtifacts(List.of());
        return module;
    }
}
