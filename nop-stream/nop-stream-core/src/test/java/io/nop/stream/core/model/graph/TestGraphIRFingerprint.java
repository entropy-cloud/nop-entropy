package io.nop.stream.core.model.graph;

import org.junit.jupiter.api.Test;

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
}
