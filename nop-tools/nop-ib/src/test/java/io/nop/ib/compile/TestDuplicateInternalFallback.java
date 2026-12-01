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

class TestDuplicateInternalFallback {
    @Test
    void mainAndTestSourcesShareOneMavenFallback(@TempDir Path repo) throws Exception {
        Path main = repo.resolve("module/src/main/java/example/Source.java");
        Path test = repo.resolve("module/src/test/java/example/Helper.java");
        Path classes = repo.resolve("module/target/classes");
        Path testClasses = repo.resolve("module/target/test-classes");
        for (Path dir : List.of(main.getParent(), test.getParent(), classes, testClasses))
            Files.createDirectories(dir);
        Files.writeString(repo.resolve("module/pom.xml"), "<project><!-- generated-sources --></project>");
        Files.writeString(main, "package example; public class Source { }");
        Files.writeString(test, "package example; public class Helper { }");
        var javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d", classes.toString(), main.toString()));
        assertEquals(0, javac.run(null, null, null, "-d", testClasses.toString(), test.toString()));

        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId("module");
        module.setVersion("1");
        module.setPackaging("jar");
        module.setBasedir("module");
        module.setSourceDir("module/src/main/java");
        module.setTestSourceDir("module/src/test/java");
        module.setOutputDir("module/target/classes");
        module.setTestOutputDir("module/target/test-classes");
        module.setExternalArtifacts(List.of());
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(module);
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(new UnitIndexer().scan("module", List.of(classes, testClasses), repo.resolve("module")));

        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path marker = repo.resolve("maven-calls.txt");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Files.writeString(fakeMaven, windows ? "@echo called>>\"" + marker + "\"\r\nexit /b 0\r\n"
                : "#!/bin/sh\necho called >> '" + marker + "'\nexit 0\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            PlanResult plan = new PlanResult();
            plan.setCompileModules(List.of("module"));
            plan.getCompileFiles().put("module", List.of("module/src/main/java/example/Source.java",
                    "module/src/test/java/example/Helper.java"));
            IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(model, store).compile(plan);

            assertTrue(outcome.isSuccess());
            assertEquals(1, Files.readAllLines(marker).size(), "one Maven invocation must cover main and test sources");
            assertEquals(List.of("module"), outcome.getMavenRebuilt());
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }
}
