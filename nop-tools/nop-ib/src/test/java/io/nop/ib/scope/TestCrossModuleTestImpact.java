package io.nop.ib.scope;

import io.nop.ib.index.ClassInfo;
import io.nop.ib.index.UnitIndex;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCrossModuleTestImpact {
    @Test
    void testDependingOnChangedClassThroughAnotherModuleIsSelected(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module("upstream", null));
        model.addModule(module("middle", "upstream"));
        model.addModule(module("consumer", "middle"));

        UnitIndex upstream = UnitIndex.empty("upstream");
        upstream.put(type("example.Api", "src/main/java/example/Api.java", List.of(), false));
        UnitIndex middle = UnitIndex.empty("middle");
        middle.put(type("example.Service", "src/main/java/example/Service.java",
                List.of("example.Api"), false));
        UnitIndex consumer = UnitIndex.empty("consumer");
        consumer.put(type("example.ConsumerTest", "src/test/java/example/ConsumerTest.java",
                List.of("example.Service"), true));
        Map<String, UnitIndex> indexes = Map.of("upstream", upstream, "middle", middle,
                "consumer", consumer);

        PlanResult plan = new ScopePlanner(model, new ModuleGraph(model), indexes::get)
                .plan(List.of("upstream/src/main/java/example/Api.java"), null, false);

        assertTrue(plan.getFullTestModules().contains("consumer")
                        || plan.getSelectedTests().getOrDefault("consumer", List.of())
                        .contains("example.ConsumerTest"),
                "a test transitively depending on a changed upstream class must run");
    }

    @Test
    void unknownDynamicDependencyCannotExcludeDownstreamTests(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module("upstream", null));
        model.addModule(module("consumer", "upstream"));
        UnitIndex upstream = UnitIndex.empty("upstream");
        upstream.put(type("example.Api", "src/main/java/example/Api.java", List.of(), false));
        UnitIndex consumer = UnitIndex.empty("consumer");
        consumer.put(type("example.ConsumerTest", "src/test/java/example/ConsumerTest.java", List.of(), true));
        Map<String, UnitIndex> indexes = Map.of("upstream", upstream, "consumer", consumer);

        PlanResult plan = new ScopePlanner(model, new ModuleGraph(model), indexes::get)
                .plan(List.of("upstream/src/main/java/example/Api.java"), null, false);

        assertTrue(plan.getFullTestModules().contains("consumer"),
                "an unobservable dynamic dependency requires full tests in the downstream module");
    }

    private static IbModule module(String name, String dependency) {
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId(name);
        module.setVersion("1");
        module.setBasedir(name);
        module.setSourceDir(name + "/src/main/java");
        module.setTestSourceDir(name + "/src/test/java");
        if (dependency != null) {
            IbModule.DepEdge edge = new IbModule.DepEdge();
            edge.setGa("example:" + dependency);
            module.getDependencies().add(edge);
        }
        return module;
    }

    private static ClassInfo type(String name, String source, List<String> refs, boolean test) {
        ClassInfo info = new ClassInfo();
        info.setClassName(name);
        info.setSourceFile(source);
        info.setRefs(refs);
        info.setTestMethods(test);
        return info;
    }
}
