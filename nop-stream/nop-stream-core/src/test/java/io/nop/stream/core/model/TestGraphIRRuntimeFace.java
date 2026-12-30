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

    /**
     * Audit 2026-12-30 (model/IR finding 1): derive must never silently dedupe
     * duplicate user state names — the pre-fix put-seeding collapsed two same-named
     * declarations (last-wins, e.g. different valueSchema), making the documented
     * validateStateDecls duplicate-name typed-fail unreachable through the pipeline.
     * Duplicates must survive derive so the authoritative validator typed-fails.
     */
    @Test
    public void duplicateUserStateNamesSurviveDeriveAndFailValidation() {
        GraphIR ir = new GraphIR();
        GraphStateDecl first = new GraphStateDecl();
        first.setName("x-state");
        first.setScope("KEYED");
        first.setOwner("win");
        ir.getStates().add(first);
        GraphStateDecl second = new GraphStateDecl();
        second.setName("x-state");
        second.setScope("OPERATOR");
        second.setOwner("win");
        ir.getStates().add(second);

        GraphIRRuntimeFace.derive(ir);

        long occurrences = ir.getStates().stream()
                .filter(d -> d.getName().equals("x-state")).count();
        assertEquals(2, occurrences,
                "derive must preserve BOTH duplicate declarations as validator evidence");

        org.junit.jupiter.api.Assertions.assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir),
                "duplicate state decl name must type-fail through the derive path");
    }

    /**
     * Audit 2026-12-30 (model/IR finding 1): derive must never mutate a
     * user-declared state whose name collides with a framework-derived name —
     * the pre-fix computeIfAbsent-then-overwrite hijacked scope/owner/kind.
     */
    @Test
    public void userDeclaredFrameworkNamedStateIsNotHijacked() {
        GraphIR ir = new GraphIR();
        GraphNode agg = new GraphNode();
        agg.setId("win");
        agg.setKind("window-aggregate");
        ir.getOperators().add(agg);

        GraphStateDecl userDecl = new GraphStateDecl();
        userDecl.setName("win-keyed-state");
        userDecl.setScope("KEYED");
        userDecl.setOwner("win");
        ir.getStates().add(userDecl);

        GraphIRRuntimeFace.derive(ir);

        GraphStateDecl surviving = ir.getStates().stream()
                .filter(d -> d.getName().equals("win-keyed-state"))
                .reduce((a, b) -> {
                    throw new AssertionError("framework decl must not duplicate a user-declared name");
                })
                .orElseThrow();
        org.junit.jupiter.api.Assertions.assertSame(userDecl, surviving,
                "the USER declaration object must survive (derive must not replace it)");
        assertEquals("KEYED", surviving.getScope());
        assertEquals("win", surviving.getOwner());
        // node reference backfill still closes the bidirectional loop
        assertTrue(agg.getStates().contains("win-keyed-state"),
                "framework reference backfill applies to user-declared names too");
        // complete user declaration must still pass the contract
        GraphIRContracts.validateStateDecls(ir);
    }

    /**
     * Incomplete user declaration colliding with a framework name must FAIL LOUD
     * (no scope) instead of being silently repaired by derive — fail-closed is the
     * documented contract for explicit declarations.
     */
    @Test
    public void incompleteUserDeclaredFrameworkNamedStateFailsTyped() {
        GraphIR ir = new GraphIR();
        GraphNode agg = new GraphNode();
        agg.setId("win");
        agg.setKind("window-aggregate");
        ir.getOperators().add(agg);

        GraphStateDecl userDecl = new GraphStateDecl();
        userDecl.setName("win-keyed-state");
        userDecl.setOwner("win");
        // scope deliberately missing
        ir.getStates().add(userDecl);

        GraphIRRuntimeFace.derive(ir);
        org.junit.jupiter.api.Assertions.assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir),
                "derive must not silently repair an incomplete explicit declaration");
    }
}
