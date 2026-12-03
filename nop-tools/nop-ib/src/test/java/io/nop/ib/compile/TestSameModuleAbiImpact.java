package io.nop.ib.compile;

import io.nop.ib.index.UnitIndexer;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.scope.PlanResult;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestSameModuleAbiImpact {
    @Test
    void corruptRecoveryMarkerWidensAndIsClearedOnlyAfterSuccess(@TempDir Path repo) throws Exception {
        Path moduleDir = repo.resolve("module");
        Path source = moduleDir.resolve("src/main/java/example/Source.java");
        Path classes = moduleDir.resolve("target/classes");
        Files.createDirectories(source.getParent());
        Files.createDirectories(classes);
        Files.writeString(source, "package example; public class Source { public static int value() { return 1; } }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), source.toString()));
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
        store.save(new UnitIndexer().scan("module", List.of(classes), moduleDir));
        Path pending = repo.resolve(".nop-ib/pending-compile-impact.json");
        Files.writeString(pending, "{corrupt");
        Files.writeString(source, "package example; public class Source { public static int value() { return 2; } }");

        IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(model, store)
                .compile(new PlanResult());

        assertTrue(outcome.isSuccess());
        assertFalse(Files.exists(pending), "a successful full recovery must remove corrupt state");
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, null)) {
            assertEquals(2, loader.loadClass("example.Source").getMethod("value").invoke(null),
                    "corrupt recovery state must not cause the source to be skipped");
        }
    }

    @Test
    void changingInlinedConstantRebuildsConsumer(@TempDir Path repo) throws Exception {
        Path moduleDir = repo.resolve("module");
        Path sources = moduleDir.resolve("src/main/java/example");
        Path classes = moduleDir.resolve("target/classes");
        Files.createDirectories(sources);
        Files.createDirectories(classes);
        Path api = sources.resolve("Api.java");
        Path consumer = sources.resolve("Consumer.java");
        Files.writeString(api, "package example; public class Api { public static final int VALUE = 1; }");
        Files.writeString(consumer, "package example; public class Consumer { public static int get() { return Api.VALUE; } }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), api.toString(), consumer.toString()));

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
        store.save(new UnitIndexer().scan("module", List.of(classes), moduleDir));

        Files.writeString(api, "package example; public class Api { public static final int VALUE = 2; }");
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("module"));
        plan.getCompileFiles().put("module", List.of("module/src/main/java/example/Api.java"));
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);
        assertTrue(executor.compile(plan).isSuccess(), () -> executor.getDiagnostics().toString());
        try (URLClassLoader loader = new URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, null)) {
            assertEquals(2, loader.loadClass("example.Consumer").getMethod("get").invoke(null),
                    "consumer must observe the new inlined constant");
        }
    }

    @Test
    void removingMethodMustRecompileSameModuleConsumer(@TempDir Path repo) throws Exception {
        Path moduleDir = repo.resolve("module");
        Path sources = moduleDir.resolve("src/main/java/example");
        Path classes = moduleDir.resolve("target/classes");
        Files.createDirectories(sources);
        Files.createDirectories(classes);
        Path api = sources.resolve("Api.java");
        Path consumer = sources.resolve("Consumer.java");
        Files.writeString(api, "package example; public class Api { public int value() { return 1; } }");
        Files.writeString(consumer, "package example; public class Consumer { int get(Api api) { return api.value(); } }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", classes.toString(), api.toString(), consumer.toString()));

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
        store.save(new UnitIndexer().scan("module", List.of(classes), moduleDir));

        Files.writeString(api, "package example; public class Api { }");
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("module"));
        plan.getCompileFiles().put("module", List.of("module/src/main/java/example/Api.java"));
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);

        assertFalse(executor.compile(plan).isSuccess(),
                "an unchanged consumer of a removed method must be recompiled and fail");
        Path pending = repo.resolve(".nop-ib/pending-compile-impact.json");
        assertTrue(Files.isRegularFile(pending), "failure must persist the pending impact");
        assertFalse(new IncrementalCompileExecutor(model, store).compile(plan).isSuccess(),
                "a fresh retry must not forget a failed ABI propagation");
        assertTrue(Files.isRegularFile(pending), "another failed retry must retain the pending impact");
        Files.writeString(consumer, "package example; public class Consumer { int get(Api api) { return 9; } }");
        assertTrue(new IncrementalCompileExecutor(model, store).compile(plan).isSuccess(),
                "the corrected consumer must compile during recovery");
        assertFalse(Files.exists(pending), "successful recovery must clear the pending impact");
    }
}
