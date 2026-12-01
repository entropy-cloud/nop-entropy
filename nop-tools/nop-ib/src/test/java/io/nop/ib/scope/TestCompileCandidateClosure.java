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

class TestCompileCandidateClosure {
    @Test
    void plannerIncludesIndirectDownstreamCandidate(@TempDir Path repo) {
        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        model.addModule(module("upstream", null));
        model.addModule(module("middle", "upstream"));
        model.addModule(module("consumer", "middle"));
        UnitIndex a = index("upstream", "example.Api", "src/main/java/example/Api.java", List.of());
        UnitIndex b = index("middle", "example.Middle", "src/main/java/example/Middle.java", List.of("example.Api"));
        UnitIndex c = index("consumer", "example.Consumer", "src/main/java/example/Consumer.java", List.of("example.Middle"));
        Map<String, UnitIndex> indexes = Map.of("upstream", a, "middle", b, "consumer", c);

        PlanResult plan = new ScopePlanner(model, new ModuleGraph(model), indexes::get)
                .plan(List.of("upstream/src/main/java/example/Api.java"), null, false);

        assertTrue(plan.getDownstreamCandidates().contains("consumer"),
                "the compile prediction must not omit an indirect dependent module");
    }

    private static IbModule module(String name, String dependency) {
        IbModule module = new IbModule();
        module.setGroupId("example");
        module.setArtifactId(name);
        module.setVersion("1");
        module.setBasedir(name);
        module.setSourceDir(name + "/src/main/java");
        if (dependency != null) {
            IbModule.DepEdge edge = new IbModule.DepEdge();
            edge.setGa("example:" + dependency);
            module.getDependencies().add(edge);
        }
        return module;
    }

    private static UnitIndex index(String module, String name, String source, List<String> refs) {
        UnitIndex index = UnitIndex.empty(module);
        ClassInfo info = new ClassInfo();
        info.setClassName(name);
        info.setSourceFile(source);
        info.setRefs(refs);
        index.put(info);
        return index;
    }
}
