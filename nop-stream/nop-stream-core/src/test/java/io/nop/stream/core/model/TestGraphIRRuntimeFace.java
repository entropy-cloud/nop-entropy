package io.nop.stream.core.model;

import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRRuntimeFace;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphRequirement;
import io.nop.stream.core.model.graph.GraphSinkSpec;
import io.nop.stream.core.model.graph.GraphSourceSpec;
import io.nop.stream.core.model.graph.GraphStateDecl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI3 重开契约：框架自有 durable state 与运行需求从 GraphIR 声明特征的确定性派生
 * （{@link GraphIRRuntimeFace}，DSL normalize / 程序化 builder / Java API 三个入口
 * 共用同一实现）。
 *
 * <ul>
 *   <li>source → enumerator/reader 两个状态声明（owner=source id）；</li>
 *   <li>window/aggregate/reduce/join 族算子 → keyed 状态声明 + 节点 states 引用；
 *       cep → pattern 状态（OPERATOR）；</li>
 *   <li>sink commitProtocol ≠ none → participant 提交状态 + DURABLE_CHECKPOINT 需求
 *       + 对应 commit 需求；</li>
 *   <li>派生结果通过 typed 合同校验（缺声明/悬空引用 fail-closed 的编译面形态）；</li>
 *   <li>确定性：同一 IR 两次派生 canonical JSON 逐字节相同。</li>
 * </ul>
 */
public class TestGraphIRRuntimeFace {

    private GraphIR samplePipeline() {
        GraphIR ir = new GraphIR();

        GraphSourceSpec src = new GraphSourceSpec();
        src.setId("events");
        src.getParams().put("topic", "orders");
        ir.getSources().add(src);

        GraphNode agg = new GraphNode();
        agg.setId("win");
        agg.setKind("window-aggregate");
        ir.getOperators().add(agg);

        GraphNode join = new GraphNode();
        join.setId("ej");
        join.setKind("equi-join");
        ir.getOperators().add(join);

        GraphNode cep = new GraphNode();
        cep.setId("pattern");
        cep.setKind("cep");
        ir.getOperators().add(cep);

        GraphSinkSpec sink = new GraphSinkSpec();
        sink.setId("out");
        sink.setCommitProtocol("two-phase-commit");
        ir.getSinks().add(sink);
        return ir;
    }

    @Test
    public void deriveProducesFrameworkStateDeclsAndRequirements() {
        GraphIR ir = GraphIRRuntimeFace.derive(samplePipeline());

        Map<String, GraphStateDecl> states = ir.getStates().stream()
                .collect(Collectors.toMap(GraphStateDecl::getName, Function.identity()));
        // source 族
        assertEquals("ENUMERATOR", states.get("events-enumerator-state").getScope());
        assertEquals("events", states.get("events-enumerator-state").getOwner());
        assertEquals("READER", states.get("events-reader-state").getScope());
        // keyed window 族
        assertEquals("KEYED", states.get("win-keyed-state").getScope());
        // join 族
        assertEquals("KEYED", states.get("ej-join-state").getScope());
        // cep 族（OPERATOR）
        assertEquals("OPERATOR", states.get("pattern-pattern-state").getScope());
        // participant 提交状态
        assertEquals("PARTICIPANT", states.get("out-commit-state").getScope());

        // 节点 states 引用回填（双向闭环的 owner 面）
        assertTrue(ir.getOperators().get(0).getStates().contains("win-keyed-state"),
                "window node must reference its derived state");
        assertTrue(ir.getOperators().get(1).getStates().contains("ej-join-state"),
                "join node must reference its derived state");
        assertTrue(ir.getOperators().get(2).getStates().contains("pattern-pattern-state"),
                "cep node must reference its derived state");

        // 需求派生（canonical 声明序）
        List<GraphRequirement> reqs = ir.getRequirements();
        assertTrue(reqs.indexOf(GraphRequirement.STATEFUL_PROCESSING)
                        < reqs.indexOf(GraphRequirement.KEYED_STATE_PROCESSING)
                        && reqs.indexOf(GraphRequirement.KEYED_STATE_PROCESSING)
                        < reqs.indexOf(GraphRequirement.DURABLE_CHECKPOINT)
                        && reqs.indexOf(GraphRequirement.DURABLE_CHECKPOINT)
                        < reqs.indexOf(GraphRequirement.TWO_PHASE_COMMIT_SINK),
                "requirements in declaration order: " + reqs);
        assertTrue(reqs.contains(GraphRequirement.STATEFUL_PROCESSING));
        assertTrue(reqs.contains(GraphRequirement.KEYED_STATE_PROCESSING));
        assertTrue(reqs.contains(GraphRequirement.DURABLE_CHECKPOINT));
        assertTrue(reqs.contains(GraphRequirement.TWO_PHASE_COMMIT_SINK));

        // 派生结果必须过 typed 合同校验（编译面「缺声明 typed fail」形态）
        GraphIRContracts.validateStateDecls(ir);
        GraphIRContracts.validateRequirements(ir.getRequirements());
    }

    @Test
    public void derivationIsDeterministicAndIdempotent() {
        GraphIR first = GraphIRRuntimeFace.derive(samplePipeline());
        String j1 = first.toCanonicalJson();
        GraphIR again = GraphIRRuntimeFace.derive(first);
        assertEquals(j1, again.toCanonicalJson(),
                "derive must be idempotent — no duplicate states or requirement drift");
        assertEquals(first.getStates().size(), again.getStates().size());
    }

    @Test
    public void statelessSinkWithoutCommitGetsNoCommitStateOrRequirement() {
        GraphIR ir = new GraphIR();
        GraphSinkSpec sink = new GraphSinkSpec();
        sink.setId("plain");
        sink.setCommitProtocol("none");
        ir.getSinks().add(sink);
        GraphIRRuntimeFace.derive(ir);
        assertTrue(ir.getStates().isEmpty(), "no commit state derived for commitProtocol=none");
        assertTrue(ir.getRequirements().isEmpty(), "no requirements derived");
    }

    @Test
    public void stagedAtomicCommitMapsToItsRequirement() {
        GraphIR ir = new GraphIR();
        GraphSinkSpec sink = new GraphSinkSpec();
        sink.setId("s");
        sink.setCommitProtocol("staged-atomic-commit");
        ir.getSinks().add(sink);
        GraphIRRuntimeFace.derive(ir);
        assertTrue(ir.getRequirements().contains(GraphRequirement.STAGED_ATOMIC_COMMIT_SINK),
                "commit trio maps by commitProtocol: " + ir.getRequirements());
        assertNotNull(ir.getStates().stream()
                .filter(d -> d.getName().equals("s-commit-state"))
                .findFirst().orElse(null));
    }
}
