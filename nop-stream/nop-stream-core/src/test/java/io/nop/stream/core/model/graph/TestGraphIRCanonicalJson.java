package io.nop.stream.core.model.graph;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GraphIR canonical JSON 金样回归钉（design §3.2 不变量 3：JSON 形态即持久化形态，
 * 金样文件入库）。修改 IR 结构（增删字段/改名）必然打破金样——这是预期行为：
 * 更新金样时必须同时升位指纹版本并按显式迁移流程处理（design §3.3）。
 */
public class TestGraphIRCanonicalJson {

    private static String golden(String name) throws IOException {
        try (InputStream in = TestGraphIRCanonicalJson.class.getResourceAsStream(
                "/io/nop/stream/core/model/graph/" + name)) {
            assertTrue(in != null, "golden file missing: " + name);
            byte[] bytes = in.readAllBytes();
            String text = new String(bytes, StandardCharsets.UTF_8);
            // Golden files end with a line terminator in git; canonical JSON does not.
            // Drop it so a formatting artifact never reads as an IR schema drift.
            return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
        }
    }

    private GraphIR buildSampleIR() {
        KeyingSpec keying = new KeyingSpec();
        keying.setKeyExpr("orderId");
        keying.setMaxParallelism(128);

        WindowSpec window = new WindowSpec();
        window.setType("TUMBLE");
        window.setEmit("CLOSE");
        window.setAllowedLatenessMs(0L);
        window.getConfig().put("size", "10s");

        GraphNode node = new GraphNode();
        node.setId("agg");
        node.setKind("window-aggregate");
        node.getParams().put("bean", "orderAggBean");
        node.getParams().put("script", "sum(amount)");
        node.setKeying(keying);
        node.setWindow(window);
        node.getStates().add("order-agg-state");
        node.setParallelism(2);
        node.getOutputs().add("agg-out");

        GraphStream stream = new GraphStream();
        stream.setId("e1");
        stream.setFromOperator("src");
        stream.setToOperator("agg");
        EdgePartitioning part = new EdgePartitioning();
        part.setType("HASH");
        part.setKeyExpr("orderId");
        stream.setPartitioning(part);
        stream.setSchema("OrderEvent");

        GraphSourceSpec source = new GraphSourceSpec();
        source.setId("src");
        source.setConnector("kafka");
        source.getParams().put("topic", "orders");
        source.setShardable(true);
        source.getOutputs().add("raw");

        GraphSinkSpec sink = new GraphSinkSpec();
        sink.setId("out");
        sink.setConnector("jdbc");
        sink.setInput("agg-out");
        sink.setParticipant(true);
        sink.setCommitProtocol("two-phase-commit");

        GraphStateDecl state = new GraphStateDecl();
        state.setName("order-agg-state");
        state.setKind("REDUCING");
        state.setScope("KEYED");
        state.setOwner("agg");
        state.setKeySchema("string");
        state.setValueSchema("double");

        GraphPatternSpec pattern = new GraphPatternSpec();
        pattern.setId("p1");
        pattern.setOperatorId("cep");
        pattern.getSpec().put("within", "10s");
        pattern.setOutput("alerts");

        GraphIR ir = new GraphIR();
        ir.getOperators().add(node);
        ir.getStreams().add(stream);
        ir.getSources().add(source);
        ir.getSinks().add(sink);
        ir.getStates().add(state);
        ir.getPatterns().add(pattern);
        ir.setRequirements(List.of(GraphRequirement.DURABLE_CHECKPOINT,
                GraphRequirement.TWO_PHASE_COMMIT_SINK));
        return ir;
    }

    @Test
    public void testCanonicalJsonMatchesGolden() throws IOException {
        String canonical = buildSampleIR().toCanonicalJson();
        assertEquals(golden("sample-ir.golden.json"), canonical,
                "canonical JSON drifted — update the golden ONLY together with a fingerprint version bump");
    }

    @Test
    public void testCanonicalRoundTripStable() throws IOException {
        GraphIR ir = buildSampleIR();
        String first = ir.toCanonicalJson();
        GraphIR parsed = GraphIR.parseCanonicalJson(first);
        assertEquals(first, parsed.toCanonicalJson(),
                "canonical serialization must be round-trip stable");
        // map params survive as sorted maps
        assertEquals("orderAggBean",
                parsed.getOperators().get(0).getParams().get("bean"));
    }

    @Test
    public void testParamsKeyOrderCanonical() {
        GraphNode node = new GraphNode();
        node.setId("n");
        node.getParams().put("zeta", "1");
        node.getParams().put("alpha", "2");
        node.getParams().put("mid", "3");
        String json = io.nop.core.lang.json.JsonTool.serialize(node, false);
        int alpha = json.indexOf("alpha");
        int mid = json.indexOf("mid");
        int zeta = json.indexOf("zeta");
        assertTrue(alpha < mid && mid < zeta,
                "params map must serialize in sorted key order for canonical stability: " + json);
    }
}
