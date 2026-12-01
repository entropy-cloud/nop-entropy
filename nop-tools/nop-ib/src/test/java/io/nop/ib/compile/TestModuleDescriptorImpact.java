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

class TestModuleDescriptorImpact {
    @Test
    void descriptorChangeRecompilesModuleSources(@TempDir Path repo) throws Exception {
        Path root = repo.resolve("module/src/main/java");
        Path descriptor = root.resolve("module-info.java");
        Path source = root.resolve("example/Source.java");
        Path output = repo.resolve("module/target/classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(output);
        Files.writeString(descriptor, "module fixture { exports example; }");
        Files.writeString(source, "package example; public class Source { }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", output.toString(),
                descriptor.toString(), source.toString()));
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setVersion("1");
        module.setPackaging("jar");
        module.setBasedir("module");
        module.setSourceDir("module/src/main/java");
        module.setOutputDir("module/target/classes");
        module.setExternalArtifacts(List.of());
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(module);
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(new UnitIndexer().scan("module", List.of(output), repo.resolve("module")));
        Files.writeString(descriptor, "module fixture { exports example; requires java.logging; }");
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("module"));
        plan.getCompileFiles().put("module", List.of("module/src/main/java/module-info.java"));

        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(model, store).compile(plan);

        assertTrue(outcome.isSuccess());
        assertEquals(2, outcome.getStats().get("module")[0],
                "a changed module descriptor must conservatively recompile the module's source set");
    }
}
