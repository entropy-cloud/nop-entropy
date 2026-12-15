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
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestUnrelatedBootstrapFallback {
    @Test
    void scopedCompileStillBootstrapsMissingUpstream(@TempDir Path repo) throws Exception {
        Path upstream = repo.resolve("upstream/src/main/java/example/Dependency.java");
        Path upstreamClasses = repo.resolve("upstream/target/classes");
        Path source = repo.resolve("selected/src/main/java/example/Source.java");
        Path classes = repo.resolve("selected/target/classes");
        for (Path dir : List.of(upstream.getParent(), upstreamClasses, source.getParent(), classes))
            Files.createDirectories(dir);
        Files.writeString(upstream, "package example; public class Dependency { }");
        Files.writeString(source, "package example; public class Source extends Dependency { }");
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, compiler.run(null, null, null, "-d", upstreamClasses.toString(), upstream.toString()));
        assertEquals(0, compiler.run(null, null, null, "-cp", upstreamClasses.toString(),
                "-d", classes.toString(), source.toString()));
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(module("upstream"));
        IbModule selected = module("selected");
        selected.getDependencies().add(IbModule.DepEdge.fromMap(java.util.Map.of(
                "ga", "example:upstream", "scope", "compile")));
        model.addModule(selected);
        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        store.save(indexer.scan("upstream", List.of(upstreamClasses), repo.resolve("upstream")));
        store.save(indexer.scan("selected", List.of(classes), repo.resolve("selected")));
        Files.delete(upstreamClasses.resolve("example/Dependency.class"));
        Files.delete(upstreamClasses.resolve("example"));
        Files.delete(upstreamClasses);
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("selected"));
        plan.getCompileFiles().put("selected", List.of("selected/src/main/java/example/Source.java"));

        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(model, store, false)
                .compile(plan);

        assertTrue(outcome.isSuccess(), "a missing required upstream product must be rebuilt");
        assertTrue(Files.isRegularFile(upstreamClasses.resolve("example/Dependency.class")));
    }

    @Test
    void unrelatedMissingProductsDoNotRejectScopedCompile(@TempDir Path repo) throws Exception {
        Path source = repo.resolve("selected/src/main/java/example/Source.java");
        Path classes = repo.resolve("selected/target/classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source, "package example; public class Source { }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString()));
        Path unrelated = repo.resolve("unrelated/src/main/java/example/Unrelated.java");
        Files.createDirectories(unrelated.getParent());
        Files.writeString(unrelated, "package example; public class Unrelated { }");
        Files.writeString(repo.resolve("unrelated/pom.xml"), "<project><build><generated-sources/></build></project>");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(module("selected"));
        model.addModule(module("unrelated"));
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(new UnitIndexer().scan("selected", List.of(classes), repo.resolve("selected")));
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("selected"));
        plan.getCompileFiles().put("selected", List.of("selected/src/main/java/example/Source.java"));

        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store, false);
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);

        assertTrue(outcome.isSuccess(), "an unrelated missing product must not reject scoped work");
        assertTrue(outcome.getCompiledModules().contains("selected"));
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
