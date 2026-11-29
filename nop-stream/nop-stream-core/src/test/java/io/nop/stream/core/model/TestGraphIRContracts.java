package io.nop.stream.core.model;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRRuntimeFace;
import io.nop.stream.core.model.graph.JoinSpec;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphRequirement;
import io.nop.stream.core.model.graph.GraphStateDecl;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI2 重开契约（graph-ir roadmap）：GraphIR requirements 纯枚举集合与 durable state
 * 声明校验的正反例矩阵。
 *
 * <ul>
 *   <li>{@link GraphRequirement} 与 {@link StreamRequirement} 全枚举一一对应
 *       （名称与声明顺序，反射钉死——IR 包纯度门禁禁止直接引用，镜像由本测试守护）；</li>
 *   <li>canonical 集合：去重 + 声明顺序；未知枚举名 typed fail；无法满足的组合
 *       typed fail；</li>
 *   <li>投影方向唯一：旧模型需求列表只能由 IR 投影；</li>
 *   <li>状态声明：scope 未知值 typed fail、owner 悬空引用 typed fail、重名 typed
 *       fail、缺 owner typed fail、合法声明通过。</li>
 * </ul>
 */
public class TestGraphIRContracts {

    @Test
    public void graphRequirementMirrorsStreamRequirementFully() {
        StreamRequirement[] legacy = StreamRequirement.values();
        GraphRequirement[] graph = GraphRequirement.values();
        assertEquals(legacy.length, graph.length,
                "GraphRequirement must cover StreamRequirement's FULL enum (WI2)");
        for (int i = 0; i < legacy.length; i++) {
            assertEquals(legacy[i].name(), graph[i].name(),
                    "enum value #" + i + " must mirror by name AND declaration order");
        }
    }

    @Test
    public void canonicalRequirementsDedupAndSortByDeclarationOrder() {
        List<GraphRequirement> canonical = GraphIRContracts.canonicalRequirements(Arrays.asList(
                GraphRequirement.AT_LEAST_ONCE,
                GraphRequirement.STATEFUL_PROCESSING,
                GraphRequirement.AT_LEAST_ONCE));
        assertEquals(Arrays.asList(GraphRequirement.STATEFUL_PROCESSING,
                        GraphRequirement.AT_LEAST_ONCE),
                canonical, "dedup + declaration order");
    }

    @Test
    public void unknownRequirementNameFailsTyped() {
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphIRContracts.parseRequirement("NOT_A_REQUIREMENT"));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("unknown StreamRequirement name"),
                "typed error names the unknown value: " + ex.getParams().get("detail"));
    }

    @Test
    public void incompatibleGuaranteeCombinationFailsTyped() {
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateRequirements(Arrays.asList(
                        GraphRequirement.STRICT_EXACTLY_ONCE, GraphRequirement.AT_LEAST_ONCE)));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("mutually exclusive"),
                "typed error names the exclusivity rule: " + ex.getParams().get("detail"));
    }

    @Test
    public void checkpointKindWithoutDurableBaseFailsTyped() {
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateRequirements(List.of(
                        GraphRequirement.INCREMENTAL_CHECKPOINT)));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("DURABLE_CHECKPOINT"),
                "typed error names the missing prerequisite: " + ex.getParams().get("detail"));
    }

    @Test
    public void legacyModelRequirementsAreOnlyAProjectionOfIR() {
        GraphIR ir = new GraphIR();
        ir.setRequirements(GraphIRContracts.canonicalRequirements(Arrays.asList(
                GraphRequirement.TWO_PHASE_COMMIT_SINK, GraphRequirement.DURABLE_CHECKPOINT)));
        List<StreamRequirement> projected = GraphIRContracts.projectRequirements(ir);
        assertEquals(Arrays.asList(StreamRequirement.DURABLE_CHECKPOINT,
                        StreamRequirement.TWO_PHASE_COMMIT_SINK),
                projected, "IR is the source; legacy model is the projection target");
    }

    @Test
    public void stateDeclContractPositiveAndNegative() {
        GraphIR ir = new GraphIR();
        GraphNode node = new GraphNode();
        node.setId("agg");
        node.setKind("window-aggregate");
        ir.getOperators().add(node);

        GraphStateDecl state = new GraphStateDecl();
        state.setName("order-agg-state");
        state.setKind("REDUCING");
        state.setScope("KEYED");
        state.setOwner("agg");
        ir.getStates().add(state);
        node.getStates().add("order-agg-state");
        GraphIRContracts.validateStateDecls(ir);

        // dangling owner reference → typed fail
        state.setOwner("no-such-node");
        StreamException dangling = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(dangling.getParams().get("detail")).contains("dangling state reference"),
                () -> "typed error: " + dangling.getParams().get("detail"));
        state.setOwner("agg");

        // unknown scope → typed fail
        state.setScope("SOMEWHERE");
        StreamException scope = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(scope.getParams().get("detail")).contains("unknown scope"),
                () -> "typed error: " + scope.getParams().get("detail"));
        // E3 R1/R2 Major: null scope must fail typed — the three WI3 entry points
        // produce the scope explicitly; no silent OPERATOR fallback.
        state.setScope(null);
        StreamException nullScope = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(nullScope.getParams().get("detail")).contains("declares no scope"),
                () -> "typed error: " + nullScope.getParams().get("detail"));
        state.setScope("KEYED");

        // missing owner → typed fail
        state.setOwner(null);
        StreamException missingOwner = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(missingOwner.getParams().get("detail")).contains("owner node reference"),
                () -> "typed error: " + missingOwner.getParams().get("detail"));

        // duplicate name → typed fail
        state.setOwner("agg");
        GraphStateDecl twin = new GraphStateDecl();
        twin.setName("order-agg-state");
        twin.setOwner("agg");
        ir.getStates().add(twin);
        StreamException duplicate = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(duplicate.getParams().get("detail")).contains("duplicate state decl name"),
                () -> "typed error: " + duplicate.getParams().get("detail"));
    }

    @Test
    public void emptyStatesOnStatefulNodeFailsTyped() {
        // WI3: an empty states[] on a framework-stateful node must not stand in for
        // a complete durable-state declaration — derive() fills these deterministically,
        // so an empty list is a skipped declaration, not statelessness.
        GraphIR ir = new GraphIR();
        GraphNode node = new GraphNode();
        node.setId("agg");
        node.setKind("window-aggregate");
        ir.getOperators().add(node);
        StreamException empty = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(empty.getParams().get("detail")).contains("empty "
                        + "states[] must not stand in"),
                () -> "typed error: " + empty.getParams().get("detail"));

        // derive() fills the declaration → the derived IR passes the same gate
        GraphIRRuntimeFace.derive(ir);
        GraphIRContracts.validateStateDecls(ir);
        assertEquals(1, node.getStates().size(), "derive added the keyed-state ref");

        // stateless kinds stay exempt
        GraphIR plain = new GraphIR();
        GraphNode pass = new GraphNode();
        pass.setId("m");
        pass.setKind("map");
        plain.getOperators().add(pass);
        GraphIRContracts.validateStateDecls(plain);
    }

    @Test
    public void nodeToStateDanglingReferenceFailsTyped() {
        GraphIR ir = new GraphIR();
        GraphNode node = new GraphNode();
        node.setId("agg");
        node.setKind("window-aggregate");
        node.getStates().add("declared");
        node.getStates().add("not-declared");
        ir.getOperators().add(node);
        GraphStateDecl state = new GraphStateDecl();
        state.setName("declared");
        state.setScope("OPERATOR");
        state.setOwner("agg");
        ir.getStates().add(state);
        // E3 R1 F2: bidirectional closure — dangling node→state reference typed fail
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("dangling "
                        + "node→state reference"),
                () -> "typed error: " + ex.getParams().get("detail"));
    }

    @Test
    public void duplicateOperatorIdFailsTyped() {
        GraphIR ir = new GraphIR();
        GraphNode a = new GraphNode();
        a.setId("dup");
        a.setKind("map");
        GraphNode b = new GraphNode();
        b.setId("dup");
        b.setKind("filter");
        ir.getOperators().add(a);
        ir.getOperators().add(b);
        StreamException ex = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(ir));
        assertTrue(String.valueOf(ex.getParams().get("detail")).contains("duplicate operator id"),
                () -> "typed error: " + ex.getParams().get("detail"));
    }

    @Test
    public void structuralWhitelistMatchesClassifyFamily() {
        // E3 R1 F1: whitelist and classify MUST use the same family matcher —
        // "equi-join" previously classified STRUCTURAL but whitelisted nothing.
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.structuralWhitelist("equi-join"),
                io.nop.stream.core.model.graph.StructuralParamClassification.structuralWhitelist("join"),
                "family matcher is uniform across kind spellings");
        assertTrue(io.nop.stream.core.model.graph.StructuralParamClassification.structuralWhitelist("equi-join")
                        .contains("windowMs"),
                "equi-join whitelist must carry the structural join params");
    }

    @Test
    public void joinSpecAndRequirementsRoundTripThroughCanonicalJson() {
        GraphIR ir = new GraphIR();
        GraphNode joinNode = new GraphNode();
        joinNode.setId("ej");
        joinNode.setKind("equi-join");
        JoinSpec join = new JoinSpec();
        join.setWindowMs(5000L);
        join.setTimeoutMs(1000L);
        joinNode.setJoin(join);
        ir.getOperators().add(joinNode);
        ir.setRequirements(GraphIRContracts.canonicalRequirements(Arrays.asList(
                GraphRequirement.TWO_PHASE_COMMIT_SINK, GraphRequirement.DURABLE_CHECKPOINT)));
        String json = ir.toCanonicalJson();
        GraphIR parsed = GraphIR.parseCanonicalJson(json);
        assertEquals(5000L, parsed.getOperators().get(0).getJoin().getWindowMs(),
                "JoinSpec survives canonical round trip");
        assertEquals(Arrays.asList(GraphRequirement.DURABLE_CHECKPOINT,
                        GraphRequirement.TWO_PHASE_COMMIT_SINK),
                parsed.getRequirements(),
                "requirements enum list survives canonical round trip in declaration order");
    }

    @Test
    public void unknownRequirementInJsonFailsTypedAtStringBoundary() {
        String bad = "{\"version\":2,\"requirements\":[\"NOT_A_REQUIREMENT\"],"
                + "\"operators\":[],\"streams\":[],\"sources\":[],\"sinks\":[],"
                + "\"states\":[],\"patterns\":[]}";
        assertThrows(Exception.class, () -> GraphIR.parseCanonicalJson(bad),
                "unknown enum name fails typed at the JSON parsing boundary");
    }

    @Test
    public void structuralParamClassificationVersionIsPinned() {
        assertEquals(2, io.nop.stream.core.model.graph.StructuralParamClassification.CLASSIFICATION_VERSION,
                "classification table version — any category change must bump this "
                        + "and the fingerprint hashFaceVersion (WI4)");
    }

    @Test
    public void connectorParamClassification() {
        // 恢复位点/提交边界类 → STRUCTURAL
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("kafka", "topic", true, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("kafka", "startOffset", true, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("jdbc", "ledgerNamespace", false, true));
        // 连接/凭据类 → EXCLUDED（不进入指纹）
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("kafka", "bootstrapServers", true, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("jdbc", "password", false, true));
        // 无法归类 → UNKNOWN（有状态 kind 上调用方必须 typed fail）
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.UNKNOWN,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("kafka", "someNovelParam", true, false));
    }

    @Test
    public void joinStructuralParamsClassified() {
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("join", "windowMs", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("equi-join", "timeoutMs", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("join", "leftKeyExprs", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("join", "rightKeyExprs", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("join", "leftTimeout", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.STRUCTURAL,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("equi-join", "rightTimeout", false, false));
        // 聚合/注册表逻辑引用面（normalize inlineAggregate 产物）→ EXCLUDED
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("aggregate", "fnId", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("aggregate", "expr", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("aggregate", "schemaId", false, false));
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("join", "bean", false, false));
        // joinSideTag 侧标记函数的键表达式为逻辑引用面（join 节点已携带结构键）
        assertEquals(io.nop.stream.core.model.graph.StructuralParamClassification.Category.EXCLUDED,
                io.nop.stream.core.model.graph.StructuralParamClassification.classify("joinSideTag", "keyExprs", false, false));
        assertNotNull(io.nop.stream.core.model.graph.StructuralParamClassification.structuralWhitelist("equi-join"));
    }
}
