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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCrossModuleAbiImpact {
    @Test
    void mavenAmDuringPropagationCannotHideNewUpstreamAbiChange(@TempDir Path repo) throws Exception {
        List<String> names = List.of("trigger", "side", "middle", "consumer");
        List<String> types = List.of("Trigger", "Side", "Middle", "Consumer");
        List<String> bodies = List.of(
                "public class Trigger { }",
                "public class Side { public int value() { return 1; } }",
                "public class Middle { public Trigger trigger; public Side side; }",
                "public class Consumer { public int get(Side side) { return side.value(); } }");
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
        Files.writeString(repo.resolve("middle/pom.xml"), "<project><build><generated-sources/></build></project>");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        for (String name : names)
            model.addModule(Fixture.module(name));
        for (String dependency : List.of("trigger", "side"))
            model.module("middle").getDependencies().add(IbModule.DepEdge.fromMap(
                    Map.of("ga", "example:" + dependency, "scope", "compile")));
        model.module("consumer").getDependencies().add(IbModule.DepEdge.fromMap(
                Map.of("ga", "example:side", "scope", "compile")));
        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        for (int i = 0; i < names.size(); i++)
            store.save(indexer.scan(names.get(i), List.of(outputs.get(i)), repo.resolve(names.get(i))));
        Files.writeString(sources.get(0), "package example; public class Trigger { public void added() { } }");
        Files.writeString(sources.get(1), "package example; public class Side { }");

        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Path javac = Path.of(System.getProperty("java.home"), "bin", windows ? "javac.exe" : "javac");
        String compileSide = "\"" + javac + "\" -d \"" + outputs.get(1) + "\" \"" + sources.get(1) + "\"";
        String cp = outputs.get(0) + java.io.File.pathSeparator + outputs.get(1);
        String compileMiddle = "\"" + javac + "\" -cp \"" + cp + "\" -d \"" + outputs.get(2)
                + "\" \"" + sources.get(2) + "\"";
        Files.writeString(fakeMaven, windows ? "@echo off\r\n" + compileSide + "\r\n" + compileMiddle
                + "\r\nexit /b %errorlevel%\r\n" : "#!/bin/sh\n" + compileSide + "\n" + compileMiddle + "\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            PlanResult plan = new PlanResult();
            plan.setCompileModules(List.of("trigger", "middle"));
            plan.getCompileFiles().put("trigger", List.of("trigger/src/main/java/example/Trigger.java"));
            IncrementalCompileExecutor.CompileOutcome outcome = new IncrementalCompileExecutor(model, store).compile(plan);

            assertFalse(outcome.isSuccess(),
                    "Maven -am during propagation must not silently miss newly changed upstream ABI");
            IncrementalCompileExecutor retry = new IncrementalCompileExecutor(model, store);
            assertFalse(retry.compile(plan).isSuccess(),
                    "a fresh retry must not forget the newly changed upstream ABI after the failed run");
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }

    @Test
    void mavenAmUpstreamRebuildPropagatesToOtherConsumers(@TempDir Path repo) throws Exception {
        List<String> names = List.of("api", "selected", "consumer");
        List<String> types = List.of("Api", "Selected", "Consumer");
        List<String> bodies = List.of(
                "public class Api { public int value() { return 1; } }",
                "public class Selected { public Api api; }",
                "public class Consumer { public int get(Api api) { return api.value(); } }");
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
                args.addAll(List.of("-cp", outputs.get(0).toString()));
            args.addAll(List.of("-d", output.toString(), source.toString()));
            assertEquals(0, compiler.run(null, null, null, args.toArray(String[]::new)));
            sources.add(source);
            outputs.add(output);
        }
        Files.writeString(repo.resolve("selected/pom.xml"), "<project><build><generated-sources/></build></project>");
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        for (String name : names)
            model.addModule(Fixture.module(name));
        for (String name : List.of("selected", "consumer"))
            model.module(name).getDependencies().add(IbModule.DepEdge.fromMap(
                    Map.of("ga", "example:api", "scope", "compile")));
        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        for (int i = 0; i < names.size(); i++)
            store.save(indexer.scan(names.get(i), List.of(outputs.get(i)), repo.resolve(names.get(i))));
        Files.writeString(sources.get(0), "package example; public class Api { }");
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Path javac = Path.of(System.getProperty("java.home"), "bin", windows ? "javac.exe" : "javac");
        String compileApi = "\"" + javac + "\" -d \"" + outputs.get(0) + "\" \"" + sources.get(0) + "\"";
        String compileSelected = "\"" + javac + "\" -cp \"" + outputs.get(0) + "\" -d \""
                + outputs.get(1) + "\" \"" + sources.get(1) + "\"";
        Files.writeString(fakeMaven, windows ? "@echo off\r\n" + compileApi + "\r\n" + compileSelected
                + "\r\nexit /b %errorlevel%\r\n" : "#!/bin/sh\n" + compileApi + "\n" + compileSelected + "\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            PlanResult plan = new PlanResult();
            plan.setCompileModules(List.of("selected"));
            plan.getCompileFiles().put("selected", List.of("selected/src/main/java/example/Selected.java"));
            IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);
            IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(plan);

            assertFalse(outcome.isSuccess(), "Maven -am upstream changes must reach other downstream modules");
            assertTrue(executor.getDiagnostics().containsKey("consumer"), "consumer must be recompiled");
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }

    @Test
    void downstreamCompileReusesUpstreamMavenRebuild(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Files.writeString(repo.resolve("upstream/pom.xml"), "<project><build><generated-sources/></build></project>");
        Files.writeString(f.api, "package example; public class Api { public int value() { return 1; } public void added() { } }");
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path marker = repo.resolve("maven-calls.txt");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Path javac = Path.of(System.getProperty("java.home"), "bin", windows ? "javac.exe" : "javac");
        Path mainOutput = repo.resolve("upstream/target/classes");
        Path testOutput = repo.resolve("upstream/target/test-classes");
        String compileMain = "\"" + javac + "\" -d \"" + mainOutput + "\" \"" + f.api + "\"";
        String compileTest = "\"" + javac + "\" -d \"" + testOutput + "\" \"" + f.test + "\"";
        Files.writeString(fakeMaven, windows ? "@echo called>>\"" + marker + "\"\r\n" + compileMain
                + "\r\n" + compileTest + "\r\nexit /b %errorlevel%\r\n"
                : "#!/bin/sh\necho called >> '" + marker + "'\n" + compileMain + "\n" + compileTest + "\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            IncrementalCompileExecutor executor = f.executor();
            IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan(List.of(
                    "upstream/src/main/java/example/Api.java", "upstream/src/test/java/example/Helper.java")));
            assertTrue(outcome.isSuccess(), () -> executor.getDiagnostics().toString());
            assertEquals(1, Files.readAllLines(marker).size(),
                    "the dependent module must reuse the already rebuilt upstream products");
            assertTrue(outcome.getCompiledModules().contains("downstream"));
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }

    @Test
    void changedConstantRebuildsDownstreamInlinedConsumer(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Path consumer = repo.resolve("downstream/src/main/java/example/Consumer.java");
        Path apiOut = repo.resolve("upstream/target/classes");
        Path testOut = repo.resolve("upstream/target/test-classes");
        Path consumerOut = repo.resolve("downstream/target/classes");
        Files.writeString(f.api, "package example; public class Api { public static final int VALUE = 1; }");
        Files.writeString(consumer, "package example; public class Consumer { public static int get() { return Api.VALUE; } }");
        var javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d", apiOut.toString(), f.api.toString()));
        assertEquals(0, javac.run(null, null, null, "-cp", apiOut.toString(), "-d", consumerOut.toString(),
                consumer.toString()));
        UnitIndexer indexer = new UnitIndexer();
        f.store.save(indexer.scan("upstream", List.of(apiOut, testOut), repo.resolve("upstream")));
        f.store.save(indexer.scan("downstream", List.of(consumerOut), repo.resolve("downstream")));
        Files.writeString(f.api, "package example; public class Api { public static final int VALUE = 2; }");

        IncrementalCompileExecutor executor = f.executor();
        assertTrue(executor.compile(f.plan(List.of("upstream/src/main/java/example/Api.java"))).isSuccess());
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[]{consumerOut.toUri().toURL()}, null)) {
            assertEquals(2, loader.loadClass("example.Consumer").getMethod("get").invoke(null),
                    "the downstream consumer must observe the updated inlined constant");
        }
    }

    @Test
    void mainAbiChangeSurvivesTestSourceCompilation(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Files.writeString(f.api, "package example; public class Api { }");
        Files.writeString(f.test, "package example; public class Helper { public int value() { return 2; } }");

        IncrementalCompileExecutor executor = f.executor();
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan(List.of(
                "upstream/src/main/java/example/Api.java", "upstream/src/test/java/example/Helper.java")));

        assertFalse(outcome.isSuccess(), "the downstream consumer must be recompiled after the API removal");
        assertTrue(executor.getDiagnostics().containsKey("downstream"),
                "the failure must come from the downstream consumer, not an unrelated compile");
    }

    @Test
    void deletingClassRecompilesDownstreamConsumer(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Files.delete(f.api);

        IncrementalCompileExecutor executor = f.executor();
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan(List.of(
                "upstream/src/main/java/example/Api.java", "upstream/src/main/java/example/Keep.java")));

        assertFalse(outcome.isSuccess(), "the downstream consumer must fail when its API class is deleted");
        assertTrue(executor.getDiagnostics().containsKey("downstream"),
                "the deleted class must propagate to its downstream consumer");
    }

    @Test
    void deletingOnlySourceStillChecksDownstream(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Files.delete(f.api);

        IncrementalCompileExecutor executor = f.executor();
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan(List.of(
                "upstream/src/main/java/example/Api.java")));

        assertFalse(outcome.isSuccess(), "a deleted API must invalidate its consumer even with no other changed files");
        assertTrue(executor.getDiagnostics().containsKey("downstream"),
                "a deletion-only change must reach the dependent source");
    }

    @Test
    void rebuildingModuleWithoutOldIndexStillChecksDownstream(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Files.writeString(f.api, "package example; public class Api { }");
        Files.delete(repo.resolve(".nop-ib/units/upstream.bin"));

        IncrementalCompileExecutor executor = f.executor();
        IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan(List.of(
                "upstream/src/main/java/example/Api.java")));

        assertFalse(outcome.isSuccess(), "missing prior ABI facts must not leave the downstream consumer unchecked");
        assertTrue(executor.getDiagnostics().containsKey("downstream"),
                "whole-module rebuild without an old index must propagate or fail safely");
    }

    @Test
    void mainProductRebuildDoesNotSkipChangedTestSource(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Path classes = repo.resolve("upstream/target/classes");
        Files.delete(classes.resolve("example/Api.class"));
        Files.delete(classes.resolve("example/Keep.class"));
        Files.delete(classes.resolve("example"));
        Files.delete(classes);
        Files.writeString(f.test, "package example; public class Helper { public int value() { return 2; } }");

        IncrementalCompileExecutor executor = f.executor();
        assertTrue(executor.compile(f.plan(List.of("upstream/src/test/java/example/Helper.java"))).isSuccess());
        Path testClasses = repo.resolve("upstream/target/test-classes");
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[]{testClasses.toUri().toURL()}, null)) {
            Class<?> helper = loader.loadClass("example.Helper");
            assertEquals(2, helper.getMethod("value").invoke(helper.getDeclaredConstructor().newInstance()),
                    "main output bootstrap must not leave the changed test source stale");
        }
    }

    @Test
    void failedBootstrapCannotReportChangedModuleAsSuccessful(@TempDir Path repo) throws Exception {
        Fixture f = new Fixture(repo);
        Path classes = repo.resolve("upstream/target/classes");
        Files.delete(classes.resolve("example/Api.class"));
        Files.delete(classes.resolve("example/Keep.class"));
        Files.delete(classes.resolve("example"));
        Files.delete(classes);
        Files.writeString(f.api, "package example; public class Api { MissingType value; }");
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path fakeMaven = repo.resolve(windows ? "fake-maven.cmd" : "fake-maven.sh");
        Files.writeString(fakeMaven, windows ? "@exit /b 1\r\n" : "#!/bin/sh\nexit 1\n");
        if (!windows)
            assertTrue(fakeMaven.toFile().setExecutable(true));
        String oldMaven = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMaven.toString());
            IncrementalCompileExecutor executor = f.executor();
            IncrementalCompileExecutor.CompileOutcome outcome = executor.compile(f.plan(List.of(
                    "upstream/src/main/java/example/Api.java")));
            assertFalse(outcome.isSuccess(), "a failed bootstrap of a changed module must not report green");
            assertTrue(outcome.getRebuildFailed().contains("upstream"));
        } finally {
            if (oldMaven == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMaven);
        }
    }

    @Test
    void interfaceChangeReachesIndirectSubclass(@TempDir Path repo) throws Exception {
        Path api = repo.resolve("upstream/src/main/java/example/Api.java");
        Path middle = repo.resolve("middle/src/main/java/example/Middle.java");
        Path consumer = repo.resolve("downstream/src/main/java/example/Consumer.java");
        Path aOut = repo.resolve("upstream/target/classes");
        Path bOut = repo.resolve("middle/target/classes");
        Path cOut = repo.resolve("downstream/target/classes");
        for (Path dir : List.of(api.getParent(), middle.getParent(), consumer.getParent(), aOut, bOut, cOut))
            Files.createDirectories(dir);
        Files.writeString(api, "package example; public interface Api { }");
        Files.writeString(middle, "package example; public abstract class Middle implements Api { }");
        Files.writeString(consumer, "package example; public class Consumer extends Middle { }");
        var javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d", aOut.toString(), api.toString()));
        assertEquals(0, javac.run(null, null, null, "-cp", aOut.toString(),
                "-d", bOut.toString(), middle.toString()));
        assertEquals(0, javac.run(null, null, null, "-cp",
                aOut + java.io.File.pathSeparator + bOut, "-d", cOut.toString(), consumer.toString()));

        IbModule a = Fixture.module("upstream");
        IbModule b = Fixture.module("middle");
        IbModule c = Fixture.module("downstream");
        b.getDependencies().add(IbModule.DepEdge.fromMap(Map.of("ga", "example:upstream", "scope", "compile")));
        c.getDependencies().add(IbModule.DepEdge.fromMap(Map.of("ga", "example:middle", "scope", "compile")));
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        model.addModule(a);
        model.addModule(b);
        model.addModule(c);
        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        store.save(indexer.scan("upstream", List.of(aOut), repo.resolve("upstream")));
        store.save(indexer.scan("middle", List.of(bOut), repo.resolve("middle")));
        store.save(indexer.scan("downstream", List.of(cOut), repo.resolve("downstream")));
        Files.writeString(api, "package example; public interface Api { void value(); }");

        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("upstream", "middle", "downstream"));
        plan.getCompileFiles().put("upstream", List.of("upstream/src/main/java/example/Api.java"));
        plan.setDownstreamCandidates(List.of("middle"));
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);
        assertFalse(executor.compile(plan).isSuccess(),
                "a changed interface must reach an indirect concrete subclass");
        assertTrue(executor.getDiagnostics().containsKey("downstream"),
                "the invalid indirect subclass must be checked");
    }

    @Test
    void interfaceChangeReachesDiamondConsumer(@TempDir Path repo) throws Exception {
        List<String> names = List.of("root", "left", "right", "consumer");
        List<String> types = List.of("Root", "Left", "Right", "Consumer");
        List<String> declarations = List.of(
                "public interface Root { }",
                "public interface Left extends Root { }",
                "public interface Right extends Root { }",
                "public class Consumer implements Left, Right { }");
        List<Path> outputs = new java.util.ArrayList<>();
        List<Path> sources = new java.util.ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            Path source = repo.resolve(names.get(i) + "/src/main/java/example/" + types.get(i) + ".java");
            Path output = repo.resolve(names.get(i) + "/target/classes");
            Files.createDirectories(source.getParent());
            Files.createDirectories(output);
            Files.writeString(source, "package example; " + declarations.get(i));
            sources.add(source);
            outputs.add(output);
        }
        var javac = ToolProvider.getSystemJavaCompiler();
        for (int i = 0; i < names.size(); i++) {
            String cp = String.join(java.io.File.pathSeparator,
                    outputs.subList(0, i).stream().map(Path::toString).toList());
            List<String> args = new java.util.ArrayList<>();
            if (!cp.isEmpty())
                args.addAll(List.of("-cp", cp));
            args.addAll(List.of("-d", outputs.get(i).toString(), sources.get(i).toString()));
            assertEquals(0, javac.run(null, null, null, args.toArray(String[]::new)));
        }
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.setLocalRepo(repo.resolve("local-repo").toString());
        for (String name : names)
            model.addModule(Fixture.module(name));
        for (String branch : List.of("left", "right"))
            model.module(branch).getDependencies().add(IbModule.DepEdge.fromMap(
                    Map.of("ga", "example:root", "scope", "compile")));
        for (String branch : List.of("left", "right"))
            model.module("consumer").getDependencies().add(IbModule.DepEdge.fromMap(
                    Map.of("ga", "example:" + branch, "scope", "compile")));
        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        for (int i = 0; i < names.size(); i++)
            store.save(indexer.scan(names.get(i), List.of(outputs.get(i)), repo.resolve(names.get(i))));
        Files.writeString(sources.get(0), "package example; public interface Root { void value(); }");
        PlanResult plan = new PlanResult();
        plan.setCompileModules(names);
        plan.getCompileFiles().put("root", List.of("root/src/main/java/example/Root.java"));
        plan.setDownstreamCandidates(List.of("left", "right"));
        IncrementalCompileExecutor executor = new IncrementalCompileExecutor(model, store);

        assertFalse(executor.compile(plan).isSuccess(), "the indirect diamond consumer must be recompiled");
        assertTrue(executor.getDiagnostics().containsKey("consumer"), "the consumer must report its missing method");
    }

    private static final class Fixture {
        final Path repo;
        final Path api;
        final Path test;
        final IbModel model;
        final UnitIndexStore store;

        Fixture(Path repo) throws Exception {
            this.repo = repo;
            Path main = repo.resolve("upstream/src/main/java/example");
            Path testDir = repo.resolve("upstream/src/test/java/example");
            Path downstream = repo.resolve("downstream/src/main/java/example");
            Path upstreamClasses = repo.resolve("upstream/target/classes");
            Path upstreamTests = repo.resolve("upstream/target/test-classes");
            Path downstreamClasses = repo.resolve("downstream/target/classes");
            for (Path dir : List.of(main, testDir, downstream, upstreamClasses, upstreamTests, downstreamClasses))
                Files.createDirectories(dir);
            api = main.resolve("Api.java");
            Path keep = main.resolve("Keep.java");
            test = testDir.resolve("Helper.java");
            Path consumer = downstream.resolve("Consumer.java");
            Files.writeString(api, "package example; public class Api { public int value() { return 1; } }");
            Files.writeString(keep, "package example; public class Keep { }");
            Files.writeString(test, "package example; public class Helper { public int value() { return 1; } }");
            Files.writeString(consumer, "package example; public class Consumer { int get(Api api) { return api.value(); } }");
            var javac = ToolProvider.getSystemJavaCompiler();
            assertEquals(0, javac.run(null, null, null, "-d", upstreamClasses.toString(),
                    api.toString(), keep.toString()));
            assertEquals(0, javac.run(null, null, null, "-d", upstreamTests.toString(), test.toString()));
            assertEquals(0, javac.run(null, null, null, "-cp", upstreamClasses.toString(),
                    "-d", downstreamClasses.toString(), consumer.toString()));

            IbModule upstream = module("upstream");
            upstream.setTestSourceDir("upstream/src/test/java");
            upstream.setTestOutputDir("upstream/target/test-classes");
            IbModule dependent = module("downstream");
            dependent.getDependencies().add(IbModule.DepEdge.fromMap(Map.of("ga", "example:upstream", "scope", "compile")));
            model = new IbModel();
            model.setRepoRoot(repo.toString());
            model.setLocalRepo(repo.resolve("local-repo").toString());
            model.addModule(upstream);
            model.addModule(dependent);
            store = new UnitIndexStore(repo);
            UnitIndexer indexer = new UnitIndexer();
            store.save(indexer.scan("upstream", List.of(upstreamClasses, upstreamTests), repo.resolve("upstream")));
            store.save(indexer.scan("downstream", List.of(downstreamClasses), repo.resolve("downstream")));
        }

        IncrementalCompileExecutor executor() {
            return new IncrementalCompileExecutor(model, store);
        }

        PlanResult plan(List<String> changed) {
            PlanResult plan = new PlanResult();
            plan.setCompileModules(List.of("upstream", "downstream"));
            plan.getCompileFiles().put("upstream", changed);
            plan.setDownstreamCandidates(List.of("downstream"));
            return plan;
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
}
