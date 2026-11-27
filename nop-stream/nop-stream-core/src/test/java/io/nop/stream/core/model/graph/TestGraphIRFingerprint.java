package io.nop.stream.core.model.graph;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI4 IR 指纹正反例（plan 2591 Phase 4 门；design §3.3）：
 * <ul>
 *   <li>正例：同名改显示语义外的东西（bean/xpl 源码）→ 指纹不变（逻辑变更 ≠ 结构变更）；</li>
 *   <li>反例：改边不改名（加边/换分区）→ 指纹变，恢复门判不兼容且差异摘要点名结构变化；</li>
 *   <li>反例：改 states schema / commit 协议声明 → 指纹变；</li>
 *   <li>跨 hashFaceVersion → 显式不兼容。</li>
 * </ul>
 * 与现状 E5（dagTopologyHash 只哈希节点名集合）行为相反——这是本 WI 的核心语义。
 */
class TestGraphIRFingerprint {

    private GraphIR base() {
        return new GraphIRBuilder()
                .source("src", s -> {
                    s.getParams().put("source", "ctx.emit(1)");
                    s.getOutputs().add("e1");
                })
                .operator("map1", "map", n -> {
                    n.getParams().put("source", "event + 1");
                    n.setInput("e1");
                    n.getOutputs().add("e2");
                })
                .sink("out", s -> {
                    s.getParams().put("source", "collect(event)");
                    s.setCommitProtocol("at-least-once");
                    s.setInput("e2");
                })
                .stream("e1", "src", "map1", s -> { })
                .stream("e2", "map1", "out", s -> { })
                .build();
    }

    /** 逻辑变更（换 bean/xpl 实现）不改结构 → 指纹不变，状态可续。 */
    @Test
    void logicChangeKeepsFingerprint() {
        GraphIR a = base();
        GraphIR b = base();
        b.getSources().get(0).getParams().put("source", "ctx.emit(2)");
        b.getOperators().get(0).getParams().put("source", "event * 3");

        assertNotEquals(a.getSources().get(0).getParams().get("source"),
                b.getSources().get(0).getParams().get("source"),
                "precondition: the xpl source text differs");
        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "bean/xpl source is NOT part of the hash face — logic change keeps identity");
    }

    /** 反例核心：改边不改名（新增一条边）→ 指纹变。 */
    @Test
    void edgeChangeChangesFingerprint() {
        GraphIR a = base();
        GraphIR b = base();
        // same node ids, same operator set — only the edge set changes
        b.getOperators().get(0).getOutputs().add("e3");
        var extraSink = new GraphSinkSpec();
        extraSink.setId("out2");
        extraSink.setCommitProtocol("at-least-once");
        extraSink.setInput("e3");
        b.getSinks().add(extraSink);
        GraphStream e3 = new GraphStream();
        e3.setId("e3");
        e3.setFromOperator("map1");
        e3.setToOperator("out2");
        EdgePartitioning p = new EdgePartitioning();
        p.setType("FORWARD");
        e3.setPartitioning(p);
        b.getStreams().add(e3);

        GraphIRFingerprint fa = GraphIRFingerprint.of(a);
        GraphIRFingerprint fb = GraphIRFingerprint.of(b);
        assertNotEquals(fa, fb, "adding an edge must change the structural fingerprint");
        String diff = fa.diffSummary(fb);
        assertTrue(diff.contains("added sink(s) [out2]"), "diff names the added sink: " + diff);
        assertTrue(diff.contains("added stream(s) [e3]"), "diff names the added stream: " + diff);
    }

    /** 反例：同节点同边但分区策略变化（FORWARD→HASH）→ 指纹变。 */
    @Test
    void partitionChangeChangesFingerprint() {
        GraphIR a = base();
        GraphIR b = base();
        b.getStreams().get(0).getPartitioning().setType("HASH");
        b.getStreams().get(0).getPartitioning().setKeyExpr("event.key");

        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b));
        assertTrue(GraphIRFingerprint.of(a).diffSummary(GraphIRFingerprint.of(b))
                        .contains("changed stream e1"),
                "diff names the changed stream");
    }

    /** 反例：states schema 变化 → 指纹变（状态布局语义）。 */
    @Test
    void stateSchemaChangeChangesFingerprint() {
        GraphIR a = base();
        a.getStates().add(stateDecl("double"));
        GraphIR b = base();
        GraphStateDecl s = new GraphStateDecl();
        s.setName("agg-state");
        s.setKind("REDUCING");
        s.setKeySchema("string");
        s.setValueSchema("float");
        b.getStates().add(s);

        GraphIRFingerprint fa = GraphIRFingerprint.of(a);
        GraphIRFingerprint fb = GraphIRFingerprint.of(b);
        assertNotEquals(fa, fb, "state value schema change must change the fingerprint");
        assertTrue(fa.diffSummary(fb).contains("changed state agg-state"),
                "diff names the changed state");
    }

    /** 反例：sink 提交协议声明变化 → 指纹变（声明式 participant 面）。 */
    @Test
    void commitProtocolChangeChangesFingerprint() {
        GraphIR a = base();
        GraphIR b = base();
        b.getSinks().get(0).setCommitProtocol("two-phase-commit");
        b.getSinks().get(0).setParticipant(true);

        GraphIRFingerprint fa = GraphIRFingerprint.of(a);
        GraphIRFingerprint fb = GraphIRFingerprint.of(b);
        assertNotEquals(fa, fb);
        String diff = fa.diffSummary(fb);
        assertTrue(diff.contains("changed sink out"), "diff names the changed sink");
    }

    /** 跨 hashFaceVersion → 显式不兼容，差异摘要报告版本失配。 */
    @Test
    void versionMismatchIsExplicitlyIncompatible() {
        GraphIR ir = base();
        GraphIRFingerprint a = GraphIRFingerprint.of(ir);
        GraphIRFingerprint b = GraphIRFingerprint.fromStored("ir-fp-0",
                a.getDigest(), a.getHashFaceJson());
        assertFalse(a.isCompatibleWith(b));
        assertTrue(a.diffSummary(b).contains("hashFaceVersion mismatch"));
    }

    /** serde 形态：fromStored 重建后 equals/diff 语义保持。 */
    @Test
    void fromStoredRoundTripPreservesSemantics() {
        GraphIRFingerprint fp = GraphIRFingerprint.of(base());
        GraphIRFingerprint restored = GraphIRFingerprint.fromStored(
                fp.getHashFaceVersion(), fp.getDigest(), fp.getHashFaceJson());
        assertEquals(fp, restored);
        assertTrue(fp.isCompatibleWith(restored));
        assertNotNull(restored.getHashFaceJson());
    }

    private static GraphStateDecl stateDecl(String valueType) {
        GraphStateDecl s = new GraphStateDecl();
        s.setName("agg-state");
        s.setKind("REDUCING");
        s.setKeySchema("string");
        s.setValueSchema(valueType);
        return s;
    }

    // ==================== WI4 重开契约正反例（ir-fp-3/4 新哈希面） ====================

    /** join window/timeout（JoinSpec typed spec）变化 → 指纹变（状态布局/匹配边界变化）。 */
    @Test
    void joinWindowAndTimeoutChangesFingerprint() {
        GraphIR a = joinIR(5000L, 1000L);
        GraphIR windowChanged = joinIR(8000L, 1000L);
        GraphIR timeoutChanged = joinIR(5000L, 3000L);
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(windowChanged),
                "join window change must change the fingerprint");
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(timeoutChanged),
                "join timeout change must change the fingerprint");
    }

    /** join 结构之外的引用面变化（bean）→ 指纹不变。 */
    @Test
    void joinBeanChangeKeepsFingerprint() {
        GraphIR a = joinIR(5000L, 1000L);
        GraphIR b = joinIR(5000L, 1000L);
        b.getOperators().get(0).getParams().put("bean", "otherJoinFn");
        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "bean reference is not structural");
    }

    /** CEP pattern 规范化投影变化 → 指纹变。 */
    @Test
    void patternChangeChangesFingerprint() {
        GraphIR a = base();
        GraphIR b = base();
        GraphPatternSpec p = new GraphPatternSpec();
        p.setId("p1");
        p.setOperatorId("cep1");
        p.getSpec().put("within", "10s");
        a.getPatterns().add(p);
        GraphPatternSpec p2 = new GraphPatternSpec();
        p2.setId("p1");
        p2.setOperatorId("cep1");
        p2.getSpec().put("within", "30s");
        b.getPatterns().add(p2);
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "pattern NFA structural projection (within) must enter the hash face");
    }

    /** source 恢复位点参数（topic/分区/起始 offset）变化 → 指纹变；连接地址/凭据 → 不变。 */
    @Test
    void sourceRecoveryParamsChangeFingerprintButConnectionParamsDoNot() {
        GraphIR a = base();
        a.getSources().get(0).getParams().put("params", new java.util.TreeMap<>(Map.of(
                "topic", "orders", "bootstrapServers", "k1:9092", "password", "secret")));
        GraphIR sameConnection = base();
        sameConnection.getSources().get(0).getParams().put("params", new java.util.TreeMap<>(Map.of(
                "topic", "orders", "bootstrapServers", "k2:9092", "password", "rotated")));
        GraphIR topicChanged = base();
        topicChanged.getSources().get(0).getParams().put("params", new java.util.TreeMap<>(Map.of(
                "topic", "orders-v2", "bootstrapServers", "k1:9092", "password", "secret")));
        GraphIR offsetChanged = base();
        offsetChanged.getSources().get(0).getParams().put("params", new java.util.TreeMap<>(Map.of(
                "topic", "orders", "bootstrapServers", "k1:9092", "password", "secret",
                "startOffset", "earliest")));

        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(sameConnection),
                "connection address / credential rotation must NOT change the fingerprint");
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(topicChanged),
                "topic (recovery position) change must change the fingerprint");
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(offsetChanged),
                "start offset change must change the fingerprint");
    }

    /** 状态 TTL 变化 → 指纹不变（运行时调优）；state schema 变化 → 指纹变（既有钉）。 */
    @Test
    void ttlChangeKeepsFingerprint() {
        GraphIR a = base();
        GraphStateDecl s = new GraphStateDecl();
        s.setName("st");
        s.setKind("MAP");
        s.setScope("KEYED");
        s.setOwner("map1");
        s.setTtlMs(1000L);
        a.getStates().add(s);
        GraphIR b = base();
        GraphStateDecl s2 = new GraphStateDecl();
        s2.setName("st");
        s2.setKind("MAP");
        s2.setScope("KEYED");
        s2.setOwner("map1");
        s2.setTtlMs(9999L);
        b.getStates().add(s2);
        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "TTL is runtime tuning — not in the hash face");
    }

    /** requirements 变化 → 指纹变（声明语义面）。 */
    @Test
    void requirementsChangeChangesFingerprint() {
        GraphIR a = base();
        a.setRequirements(new java.util.ArrayList<>(List.of(GraphRequirement.DURABLE_CHECKPOINT)));
        GraphIR b = base();
        b.setRequirements(new java.util.ArrayList<>(List.of(
                GraphRequirement.DURABLE_CHECKPOINT, GraphRequirement.UNALIGNED_CHECKPOINT)));
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "requirements are a declared semantic face");
    }

    /** 有状态 kind 上的不可分类参数 fail-closed（禁止以"当前未投影"放行恢复）。 */
    @Test
    void unknownParamOnStatefulKindFailsClosed() {
        GraphIR ir = base();
        GraphNode agg = new GraphNode();
        agg.setId("win");
        agg.setKind("window-aggregate");
        agg.getParams().put("someNovelLayoutParam", "1");
        ir.getOperators().add(agg);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> GraphIRFingerprint.of(ir),
                "unclassifiable param on a stateful kind must fail closed");
    }

    /** 无状态 kind 上的未知参数不 fail（仅排除不入哈希）。 */
    @Test
    void unknownParamOnStatelessKindIsExcludedNotFatal() {
        GraphIR a = base();
        a.getOperators().get(0).getParams().put("novelTuning", "1");
        GraphIR b = base();
        b.getOperators().get(0).getParams().put("novelTuning", "2");
        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "unknown param on a stateless kind is excluded (not part of the face)");
    }

    private GraphIR joinIR(Long windowMs, Long timeoutMs) {
        GraphIR ir = base();
        GraphNode join = new GraphNode();
        join.setId("ej");
        join.setKind("equi-join");
        join.getParams().put("bean", "joinFn");
        JoinSpec joinSpec = new JoinSpec();
        joinSpec.setWindowMs(windowMs);
        joinSpec.setTimeoutMs(timeoutMs);
        join.setJoin(joinSpec);
        ir.getOperators().add(join);
        return ir;
    }

    // ==================== E3 R1 修复钉（ir-fp-4） ====================

    /** E3 R1 m5：watermarkInterval 是跨 kind 显式结构键——改变窗口触发/迟到语义，
     *  必须改变指纹（不得依赖无状态面「未知即排除」的隐式兜底）。 */
    @Test
    void watermarkIntervalIsExplicitStructural() {
        GraphIR a = base();
        GraphNode tsA = new GraphNode();
        tsA.setId("ts");
        tsA.setKind("timestamps-and-watermarks");
        tsA.getParams().put("watermarkInterval", 200L);
        a.getOperators().add(tsA);
        GraphIR b = base();
        GraphNode tsB = new GraphNode();
        tsB.setId("ts");
        tsB.setKind("timestamps-and-watermarks");
        tsB.getParams().put("watermarkInterval", 500L);
        b.getOperators().add(tsB);
        assertNotEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "watermarkInterval changes window firing semantics — must be structural");
    }

    /** E3 R1 m3：pattern spec 嵌套 map 规范化到嵌套层——不同插入序的同构 spec
     *  产生相同摘要。 */
    @Test
    void patternNestedSpecIsOrderCanonical() {
        java.util.Map<String, Object> nestedA = new java.util.LinkedHashMap<>();
        nestedA.put("order", "strict");
        nestedA.put("cardinality", 2);
        GraphIR a = base();
        GraphPatternSpec pa = new GraphPatternSpec();
        pa.setId("p1");
        pa.setOperatorId("cep1");
        pa.getSpec().put("times", nestedA);
        pa.getSpec().put("within", "10s");
        a.getPatterns().add(pa);

        java.util.Map<String, Object> nestedB = new java.util.LinkedHashMap<>();
        nestedB.put("cardinality", 2);
        nestedB.put("order", "strict");
        GraphIR b = base();
        GraphPatternSpec pb = new GraphPatternSpec();
        pb.setId("p1");
        pb.setOperatorId("cep1");
        pb.getSpec().put("within", "10s");
        pb.getSpec().put("times", nestedB);
        b.getPatterns().add(pb);

        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "nested pattern spec maps must canonicalize recursively — "
                        + "insertion order must not change the digest");
    }

    /** E3 R1 m4 / R2 Minor-3：任一侧为 digest-only 指纹（无投影原文）的 diffSummary
     *  不做结构 diff 兜底，明确报告 diff 不可用而不是伪造 added/removed 清单。 */
    @Test
    void diffSummaryOnDigestOnlyCarriedFingerprintReportsUnavailable() {
        GraphIRFingerprint live = GraphIRFingerprint.of(base());
        GraphIRFingerprint carried = GraphIRFingerprint.fromStored(
                live.getHashFaceVersion(), "0".repeat(64), null);
        assertTrue(carried.diffSummary(live).contains("digest-only"),
                () -> "digest-only carried fingerprint must not fabricate a structural "
                        + "diff, got: " + carried.diffSummary(live));
        assertTrue(live.diffSummary(carried).contains("digest-only"),
                () -> "inverted direction (live diffs against digest-only carried) must "
                        + "also refuse to fabricate, got: " + live.diffSummary(carried));
    }

    /** E3 R2 Major-1：WindowSpec 嵌套 config map 的嵌套值规范化——不同插入序的
     *  同构窗口配置产生相同摘要。 */
    @Test
    void windowNestedConfigIsOrderCanonical() {
        GraphIR a = base();
        io.nop.stream.core.model.graph.WindowSpec specA =
                new io.nop.stream.core.model.graph.WindowSpec();
        specA.setAllowedLatenessMs(5000L);
        java.util.Map<String, Object> triggerA = new java.util.LinkedHashMap<>();
        triggerA.put("type", "event-time");
        triggerA.put("early", 3);
        specA.getConfig().put("trigger", triggerA);
        a.getOperators().get(0).setWindow(specA);

        GraphIR b = base();
        io.nop.stream.core.model.graph.WindowSpec specB =
                new io.nop.stream.core.model.graph.WindowSpec();
        specB.setAllowedLatenessMs(5000L);
        java.util.Map<String, Object> triggerB = new java.util.LinkedHashMap<>();
        triggerB.put("early", 3);
        triggerB.put("type", "event-time");
        specB.getConfig().put("trigger", triggerB);
        b.getOperators().get(0).setWindow(specB);

        assertEquals(GraphIRFingerprint.of(a), GraphIRFingerprint.of(b),
                "nested window config maps must canonicalize recursively — "
                        + "insertion order must not change the digest");
    }
}
