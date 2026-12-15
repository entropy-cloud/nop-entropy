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
    void downstreamMavenRebuildRepeatsAfterUpstreamPropagation(@TempDir Path repo) throws Exception {
        List<String> names = List.of("api", "middle", "consumer");
        List<String> types = List.of("Api", "Middle", "Consumer");
        List<String> bodies = List.of(
                "public class Api { public int value() { return 1; } }",
                "public class Middle { public Api api() { return new Api(); } }",
                "public class Consumer { public Middle middle; }");
        List<Path> outputs = new java.util.ArrayList<>();
        List<Path> sources = new java.util.ArrayList<>();
        var compiler = ToolProvider.getSystemJavaCompiler();
        for (int i = 0; i < names.size(); i++) {
            Path source = repo.resolve(names.get(i) + "/src/main/java/example/" + types.get(i) + ".java");
            Path output = repo.resolve(names.get(i) + "/target/classes");
            Files.createDirectories(source.getParent());
            Files.createDirectories(output);
            Files.writeString(source, "package example; " + bodies.get(i));
            List<String> args = new java.util.ArrayList<>();
            if (!outputs.isEmpty())
                args.addAll(List.of("-cp", String.join(java.io.File.pathSeparator,
                        outputs.stream().map(Path::toString).toList())));
            args.addAll(List.of("-d", output.toString(), source.toString()));
            assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)));
            sources.add(source);
            outputs.add(output);
        }
        Path test = repo.resolve("consumer/src/test/java/example/Helper.java");
        Path testOut = repo.resolve("consumer/target/test-classes");
        Files.createDirectories(test.getParent());
        Files.createDirectories(testOut);
        Files.writeString(test, "package example; public class Helper { public Consumer consumer; }");
        String cp = String.join(java.io.File.pathSeparator, outputs.stream().map(Path::toString).toList());
        assertEquals(0, compiler.run(null, null, null, "-cp", cp, "-d", testOut.toString(), test.toString()));
        Files.writeString(repo.resolve("consumer/pom.xml"), "<project><build><generated-sources/></build></project>");

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        for (String name : names) {
            IbModule module = new IbModule();
            module.setGroupId("example");
            module.setArtifactId(name);
            module.setVersion("1");
            module.setPackaging("jar");
            module.setBasedir(name);
            module.setSourceDir(name + "/src/main/java");
            module.setOutputDir(name + "/target/classes");
            module.setExternalArtifacts(List.of());
            if ("consumer".equals(name)) {
                module.setTestSourceDir("consumer/src/test/java");
                module.setTestOutputDir("consumer/target/test-classes");
            }
            model.addModule(module);
        }
        model.module("middle").getDependencies().add(IbModule.DepEdge.fromMap(
                java.util.Map.of("ga", "example:api", "scope", "compile")));
        model.module("consumer").getDependencies().add(IbModule.DepEdge.fromMap(
                java.util.Map.of("ga", "example:middle", "scope", "compile")));
        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        for (int i = 0; i < names.size(); i++) {
            List<Path> dirs = i == 2 ? List.of(outputs.get(i), testOut) : List.of(outputs.get(i));
            store.save(indexer.scan(names.get(i), dirs, repo.resolve(names.get(i))));
        }
        Files.writeString(sources.get(0), "package example; public class Api { public int value() { return 1; } public void added() { } }");

        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path marker = repo.resolve("maven-calls.txt");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Path javac = Path.of(System.getProperty("java.home"), "bin", windows ? "javac.exe" : "javac");
        String mainCompile = "\"" + javac + "\" -cp \"" + cp + "\" -d \"" + outputs.get(2) + "\" \"" + sources.get(2) + "\"";
        String testCompile = "\"" + javac + "\" -cp \"" + cp + "\" -d \"" + testOut + "\" \"" + test + "\"";
        Files.writeString(fakeMaven, windows ? "@echo called>>\"" + marker + "\"\r\n" + mainCompile
                + "\r\n" + testCompile + "\r\nexit /b %errorlevel%\r\n"
                : "#!/bin/sh\necho called >> '" + marker + "'\n" + mainCompile + "\n" + testCompile + "\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            PlanResult plan = new PlanResult();
            plan.setCompileModules(names);
            plan.getCompileFiles().put("api", List.of("api/src/main/java/example/Api.java"));
            plan.getCompileFiles().put("consumer", List.of("consumer/src/main/java/example/Consumer.java",
                    "consumer/src/test/java/example/Helper.java"));
            IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(model, store).compile(plan);

            assertTrue(outcome.isSuccess());
            assertEquals(2, Files.readAllLines(marker).size(),
                    "an upstream recompilation after the first Maven build must invalidate the consumer");
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }

    @Test
    void abiPropagationDoesNotRepeatFreshFullMavenRebuild(@TempDir Path repo) throws Exception {
        Path main = repo.resolve("module/src/main/java/example/Source.java");
        Path test = repo.resolve("module/src/test/java/example/Helper.java");
        Path classes = repo.resolve("module/target/classes");
        Path testClasses = repo.resolve("module/target/test-classes");
        for (Path dir : List.of(main.getParent(), test.getParent(), classes, testClasses))
            Files.createDirectories(dir);
        Files.writeString(repo.resolve("module/pom.xml"), "<project><build><generated-sources/></build></project>");
        Files.writeString(main, "package example; public class Source { public int value() { return 1; } }");
        Files.writeString(test, "package example; public class Helper { public int get(Source s) { return s.value(); } }");
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(), main.toString()));
        assertEquals(0, compiler.run(null, null, null, "-cp", classes.toString(),
                "-d", testClasses.toString(), test.toString()));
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
        Files.writeString(main, "package example; public class Source { public int value() { return 1; } public void added() { } }");

        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path marker = repo.resolve("maven-calls.txt");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Path javac = Path.of(System.getProperty("java.home"), "bin", windows ? "javac.exe" : "javac");
        String compileMain = "\"" + javac + "\" -d \"" + classes + "\" \"" + main + "\"";
        String compileTest = "\"" + javac + "\" -cp \"" + classes + "\" -d \"" + testClasses + "\" \"" + test + "\"";
        Files.writeString(fakeMaven, windows ? "@echo called>>\"" + marker + "\"\r\n" + compileMain
                + "\r\n" + compileTest + "\r\nexit /b %errorlevel%\r\n"
                : "#!/bin/sh\necho called >> '" + marker + "'\n" + compileMain + "\n" + compileTest + "\n");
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
            assertEquals(1, Files.readAllLines(marker).size(),
                    "ABI propagation must reuse a fresh full Maven rebuild");
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }

    @Test
    void mainAndTestSourcesShareOneMavenFallback(@TempDir Path repo) throws Exception {
        Path main = repo.resolve("module/src/main/java/example/Source.java");
        Path test = repo.resolve("module/src/test/java/example/Helper.java");
        Path classes = repo.resolve("module/target/classes");
        Path testClasses = repo.resolve("module/target/test-classes");
        for (Path dir : List.of(main.getParent(), test.getParent(), classes, testClasses))
            Files.createDirectories(dir);
        Files.writeString(repo.resolve("module/pom.xml"), "<project><build><generated-sources/></build></project>");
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
