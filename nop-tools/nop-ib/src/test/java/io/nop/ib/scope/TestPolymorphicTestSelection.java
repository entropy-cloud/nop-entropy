package io.nop.ib.scope;

import io.nop.ib.NopIbException;
import io.nop.ib.compile.IncrementalCompileExecutor;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.index.ClassInfo;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.index.UnitIndexStore;
import io.nop.ib.index.UnitIndexer;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.javac.jdk.JavaCompileOptions;
import io.nop.javac.jdk.JavaFileCompileResult;
import io.nop.javac.jdk.JdkJavaCompiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2601 Phase 1 pins (G1, G2b):
 * <ul>
 *   <li>Same-module IoC/interface polymorphic test selection without false-matching Serializable;</li>
 *   <li>Multi-hop cross-module reactor supertype/interface chain ({@code ImplC -> AbstractB -> IfaceA});</li>
 *   <li>UnitIndex format version v3 fail-safe rejection of v2 and missing-version files;</li>
 *   <li>Filtered resource directory fallback (including TEST_DATA) and reconcile skip guard;</li>
 *   <li>Constant-bearing class with unchanged constant does not spuriously trigger conservative rebuild.</li>
 * </ul>
 */
class TestPolymorphicTestSelection {

    private static List<String> junitClasspath() {
        List<String> cp = new java.util.ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(
                java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (entry.contains("junit-jupiter") || entry.contains("junit-platform")
                    || entry.contains("opentest4j") || entry.contains("apiguardian"))
                cp.add(entry);
        }
        return cp;
    }

    @Test
    void sameModuleInterfacePolymorphismSelectsIoCTestWithoutMatchingSerializable(@TempDir Path repo)
            throws Exception {
        Path modDir = repo.resolve("svc");
        Path mainSrc = modDir.resolve("src/main/java/demo");
        Path testSrc = modDir.resolve("src/test/java/demo");
        Path mainOut = modDir.resolve("target/classes");
        Path testOut = modDir.resolve("target/test-classes");
        Files.createDirectories(mainSrc);
        Files.createDirectories(testSrc);
        Files.createDirectories(mainOut);
        Files.createDirectories(testOut);

        Path iface = mainSrc.resolve("MyService.java");
        Path impl = mainSrc.resolve("MyServiceImpl.java");
        Path serialBean = mainSrc.resolve("SerialBean.java");
        Files.writeString(iface, "package demo; public interface MyService { String greet(); }");
        Files.writeString(impl, "package demo; public class MyServiceImpl implements MyService { "
                + "public String greet() { return \"hi\"; } }");
        Files.writeString(serialBean, "package demo; import java.io.Serializable; "
                + "public class SerialBean implements Serializable { public int v() { return 1; } }");

        JavaFileCompileResult mainRes = new JdkJavaCompiler().compileFiles(
                List.of(iface.toFile(), impl.toFile(), serialBean.toFile()),
                new JavaCompileOptions().setOutputDir(mainOut.toFile()).setClassPaths(List.of()));
        assertTrue(mainRes.isSuccess(), String.valueOf(mainRes.getDiagnostics()));

        Path svcTest = testSrc.resolve("MyServiceTest.java");
        Path serTest = testSrc.resolve("SerialHolderTest.java");
        Files.writeString(svcTest, """
                package demo;
                import org.junit.jupiter.api.Test;
                public class MyServiceTest {
                    MyService injected;
                    @Test void callsInterfaceOnly() { if (injected != null) injected.greet(); }
                }
                """);
        Files.writeString(serTest, """
                package demo;
                import java.io.Serializable;
                import org.junit.jupiter.api.Test;
                public class SerialHolderTest {
                    Serializable s;
                    @Test void touchesSerializableOnly() { if (s != null) s.toString(); }
                }
                """);
        List<String> testCp = new java.util.ArrayList<>(junitClasspath());
        testCp.add(mainOut.toString());
        JavaFileCompileResult testRes = new JdkJavaCompiler().compileFiles(
                List.of(svcTest.toFile(), serTest.toFile()),
                new JavaCompileOptions().setOutputDir(testOut.toFile()).setClassPaths(testCp));
        assertTrue(testRes.isSuccess(), String.valueOf(testRes.getDiagnostics()));

        UnitIndex index = new UnitIndexer().scan("svc", List.of(mainOut, testOut), testOut, modDir);
        assertTrue(index.classInfo("demo.MyServiceImpl").getInterfaces().contains("demo.MyService"),
                "UnitIndexer must capture implemented interfaces");
        UnitIndexStore store = new UnitIndexStore(repo);
        store.save(index);
        UnitIndex reloaded = store.load("svc");
        assertTrue(reloaded.classInfo("demo.MyServiceImpl").getInterfaces().contains("demo.MyService"),
                "interfaces must survive UnitIndex v3 round-trip");

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module("svc", null));
        ScopePlanner planner = new ScopePlanner(model, new ModuleGraph(model), id -> "svc".equals(id) ? reloaded : null);

        // Editing MyServiceImpl must select MyServiceTest (via MyService interface) and NOT SerialHolderTest
        PlanResult p1 = planner.plan(List.of("svc/src/main/java/demo/MyServiceImpl.java"), null, false);
        List<String> sel1 = p1.getSelectedTests().getOrDefault("svc", List.of());
        assertTrue(sel1.contains("demo.MyServiceTest"),
                "IoC test referencing interface must be selected when impl changes: " + sel1);
        assertFalse(sel1.contains("demo.SerialHolderTest"),
                "unrelated Serializable test must not be selected: " + sel1);

        // Editing SerialBean (only implements java.io.Serializable) must NOT trigger SerialHolderTest
        PlanResult p2 = planner.plan(List.of("svc/src/main/java/demo/SerialBean.java"), null, false);
        List<String> sel2 = p2.getSelectedTests().getOrDefault("svc", List.of());
        assertFalse(sel2.contains("demo.SerialHolderTest"),
                "JDK Serializable marker must not trigger polymorphic widening: " + sel2);
    }

    @Test
    void multiHopUpstreamInterfaceChainSelectsSameModuleTest(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module("modA", null));
        model.addModule(module("modB", "modA"));
        model.addModule(module("modC", "modB"));

        UnitIndex idxA = UnitIndex.empty("modA");
        idxA.put(type("demo.IfaceA", "src/main/java/demo/IfaceA.java", null, List.of(), List.of(), false));

        UnitIndex idxB = UnitIndex.empty("modB");
        idxB.put(type("demo.AbstractB", "src/main/java/demo/AbstractB.java", "java.lang.Object",
                List.of("demo.IfaceA"), List.of("demo.IfaceA"), false));

        UnitIndex idxC = UnitIndex.empty("modC");
        idxC.put(type("demo.ImplC", "src/main/java/demo/ImplC.java", "demo.AbstractB",
                List.of(), List.of("demo.AbstractB"), false));
        idxC.put(type("demo.TestC", "src/test/java/demo/TestC.java", "java.lang.Object",
                List.of(), List.of("demo.IfaceA"), true));

        Map<String, UnitIndex> indexes = Map.of("modA", idxA, "modB", idxB, "modC", idxC);
        ScopePlanner planner = new ScopePlanner(model, new ModuleGraph(model), indexes::get);

        PlanResult plan = planner.plan(List.of("modC/src/main/java/demo/ImplC.java"), null, false);
        List<String> selected = plan.getSelectedTests().getOrDefault("modC", List.of());
        assertTrue(selected.contains("demo.TestC"),
                "multi-hop ImplC -> AbstractB(modB) -> IfaceA(modA) must select TestC: " + selected);
    }

    @Test
    void legacyV2AndMissingVersionIndexesAreRejectedAndTriggerFullTests(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path unitsDir = repo.resolve(".nop-ib/units");
        Files.createDirectories(unitsDir);

        // v2 index on disk
        Files.writeString(unitsDir.resolve("mod.bin"),
                "{\"formatVersion\":\"2\",\"module\":\"mod\",\"indexedAt\":1,\"classes\":[]}");
        UnitIndexStore store = new UnitIndexStore(repo);
        assertThrows(NopIbException.class, () -> store.load("mod"),
                "strict load() must still fail on format mismatch");
        assertNull(store.loadOrNullOnFormatMismatch("mod"),
                "compatible loader must treat v2 index as missing");

        // missing formatVersion on disk must NOT default to FORMAT_VERSION
        Files.writeString(unitsDir.resolve("corrupt.bin"),
                "{\"module\":\"corrupt\",\"indexedAt\":1,\"classes\":[]}");
        assertThrows(NopIbException.class, () -> store.load("corrupt"));
        assertNull(store.loadOrNullOnFormatMismatch("corrupt"),
                "missing formatVersion must not be accepted as v3");

        // Wire through IbEngine + ScopePlanner: v2 index causes indexMissing -> fullTestModules
        Map<String, Object> modelMap = new LinkedHashMap<>();
        modelMap.put("formatVersion", IbModel.FORMAT_VERSION);
        modelMap.put("repoRoot", repo.toString());
        modelMap.put("pomHashes", Map.of());
        modelMap.put("modules", List.of(module("mod", null).toMap()));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(modelMap));

        IbEngine engine = new IbEngine(repo);
        assertNull(engine.index("mod"));
        PlanResult plan = engine.planner().plan(List.of("mod/src/main/java/demo/A.java"), null, false);
        assertTrue(plan.getFullTestModules().contains("mod"),
                "incompatible v2 index must widen to full module tests: " + plan.toMap());
    }

    @Test
    void filteredResourceTestDataTriggersFallbackAndReconcileSkipsFilteredModule(@TempDir Path repo)
            throws Exception {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = module("filt", null);
        mod.getResourceDirs().add("filt/src/main/resources");
        mod.getTestResourceDirs().add("filt/src/test/resources");
        mod.setResourceFilteringUnsupported(true);
        model.addModule(mod);

        // 1. TEST_DATA inside filtered testResourceDir must trigger Maven fallback
        ScopePlanner planner = new ScopePlanner(model, new ModuleGraph(model), id -> UnitIndex.empty(id));
        PlanResult plan = planner.plan(
                List.of("filt/src/test/resources/_cases/case1.json"), null, false);
        assertTrue(plan.requiresMavenFallback(),
                "changed file inside filtered resource dir must require Maven fallback");
        assertTrue(plan.getFallbackReason().contains("filtering"), plan.getFallbackReason());

        // 2. IncrementalCompileExecutor must NOT overwrite filtered target resource with raw template
        Path src = repo.resolve("filt/src/main/java/demo/A.java");
        Path rawRes = repo.resolve("filt/src/main/resources/app.properties");
        Path outDir = repo.resolve("filt/target/classes");
        Path filteredOut = outDir.resolve("app.properties");
        Files.createDirectories(src.getParent());
        Files.createDirectories(rawRes.getParent());
        Files.createDirectories(outDir);
        Files.writeString(src, "package demo; public class A {}");
        Files.writeString(filteredOut, "version=2.0.0-RESOLVED");
        Thread.sleep(20);
        Files.writeString(rawRes, "version=${project.version}"); // newer mtime than target!

        PlanResult compilePlan = new PlanResult();
        compilePlan.setCompileModules(List.of("filt"));
        compilePlan.getCompileFiles().put("filt", List.of("filt/src/main/java/demo/A.java"));
        IncrementalCompileExecutor exec = new IncrementalCompileExecutor(model, new UnitIndexStore(repo));
        IncrementalCompileExecutor.CompileOutcome outcome = exec.compile(compilePlan);
        assertTrue(outcome.isSuccess(), String.valueOf(exec.getDiagnostics()));
        assertEquals("version=2.0.0-RESOLVED", Files.readString(filteredOut),
                "reconcileModule must not overwrite Maven-filtered output on resourceFilteringUnsupported modules");
    }

    @Test
    void unchangedConstantOnAbiChangedClassDoesNotForceConservativeRebuild(@TempDir Path repo)
            throws Exception {
        Path apiMain = repo.resolve("api/src/main/java/demo");
        Path appMain = repo.resolve("app/src/main/java/demo");
        Path apiOut = repo.resolve("api/target/classes");
        Path appOut = repo.resolve("app/target/classes");
        Files.createDirectories(apiMain);
        Files.createDirectories(appMain);
        Files.createDirectories(apiOut);
        Files.createDirectories(appOut);

        Path apiSrc = apiMain.resolve("Api.java");
        Path appConsumer = appMain.resolve("Consumer.java");
        Path appUnrelated = appMain.resolve("Unrelated.java");
        Files.writeString(apiSrc, """
                package demo;
                public class Api {
                    public static final String CONST = "keep";
                    public int m() { return 1; }
                }
                """);
        Files.writeString(appConsumer, "package demo; public class Consumer { int f(Api a) { return a.m(); } }");
        Files.writeString(appUnrelated, "package demo; public class Unrelated { int g() { return 2; } }");

        assertTrue(new JdkJavaCompiler().compileFiles(List.of(apiSrc.toFile()),
                new JavaCompileOptions().setOutputDir(apiOut.toFile()).setClassPaths(List.of())).isSuccess());
        assertTrue(new JdkJavaCompiler().compileFiles(List.of(appConsumer.toFile(), appUnrelated.toFile()),
                new JavaCompileOptions().setOutputDir(appOut.toFile())
                        .setClassPaths(List.of(apiOut.toString()))).isSuccess());

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module("api", null));
        model.addModule(module("app", "api"));

        UnitIndexStore store = new UnitIndexStore(repo);
        UnitIndexer indexer = new UnitIndexer();
        store.save(indexer.scan("api", List.of(apiOut), repo.resolve("api")));
        store.save(indexer.scan("app", List.of(appOut), repo.resolve("app")));

        // Change non-constant method signature (add overload) while keeping CONST unchanged
        Files.writeString(apiSrc, """
                package demo;
                public class Api {
                    public static final String CONST = "keep";
                    public int m() { return 1; }
                    public int extra() { return 2; }
                }
                """);
        PlanResult plan = new PlanResult();
        plan.setCompileModules(List.of("api", "app"));
        plan.getCompileFiles().put("api", List.of("api/src/main/java/demo/Api.java"));

        IncrementalCompileExecutor exec = new IncrementalCompileExecutor(model, store);
        IncrementalCompileExecutor.CompileOutcome outcome = exec.compile(plan);
        assertTrue(outcome.isSuccess(), String.valueOf(exec.getDiagnostics()));
        assertTrue(outcome.getConservativeReasons().isEmpty(),
                "unchanged constant must not trigger conservative rebuild: " + outcome.getConservativeReasons());
        // Only Consumer (1 file) should be recompiled in app, NOT Unrelated (2 files)
        assertNotNull(outcome.getStats().get("app"));
        assertEquals(1, outcome.getStats().get("app")[0],
                "only Consumer referencing Api should recompile in app, not Unrelated");
    }

    private static IbModule module(String name, String dependency) {
        IbModule mod = new IbModule();
        mod.setGroupId("demo");
        mod.setArtifactId(name);
        mod.setVersion("1.0");
        mod.setPackaging("jar");
        mod.setBasedir(name);
        mod.setSourceDir(name + "/src/main/java");
        mod.setTestSourceDir(name + "/src/test/java");
        mod.setOutputDir(name + "/target/classes");
        mod.setTestOutputDir(name + "/target/test-classes");
        if (dependency != null) {
            IbModule.DepEdge edge = new IbModule.DepEdge();
            edge.setGa("demo:" + dependency);
            mod.getDependencies().add(edge);
        }
        return mod;
    }

    private static ClassInfo type(String name, String source, String superName,
                                  List<String> interfaces, List<String> refs, boolean test) {
        ClassInfo info = new ClassInfo();
        info.setClassName(name);
        info.setSourceFile(source);
        info.setSuperName(superName);
        info.setInterfaces(interfaces);
        info.setRefs(refs);
        info.setTestMethods(test);
        info.setContentHash("h-" + name);
        info.setAbiDigest("a-" + name);
        return info;
    }
}
