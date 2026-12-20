package io.nop.stream.flow.assembly;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2026-12-02 post-2597 Phase 3 Exit Criterion: the IR path runs a minimal job
 * whose declarations cover the Phase 3 closure faces — source rateLimit + tableId,
 * a keyed window with a declared trigger (count:2), and an INNER window join — from
 * the stream model through normalize → rewrite → compile to job execution. Guards
 * against "components green, combination broken".
 */
class TestFdpPhase3IrMinimalJobE2E {

    @org.junit.jupiter.api.BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initialize();
    }

    @org.junit.jupiter.api.AfterAll
    static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private static final String XDEF = "x:schema=\"/nop/schema/stream/stream.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\"";

    private static final String DSL = "<stream " + XDEF + " name=\"fdp-e2e\" version=\"1\">"
            + "<transforms>"
            + "  <source id=\"srcA\" bean=\"intSource\" rateLimitRowsPerSecond=\"1000000\" tableId=\"db.orders\"/>"
            + "  <keyBy id=\"k1\" keyExpr=\"0\"/>"
            + "  <window id=\"w1\" strategyRef=\"wsAgg\"/>"
            + "  <aggregate id=\"agg\" bean=\"sumAgg\"/>"
            + "  <sink id=\"outA\" bean=\"intSink\"/>"
            + "  <source id=\"srcL\" bean=\"leftSource\"/>"
            + "  <source id=\"srcR\" bean=\"rightSource\"/>"
            + "  <join id=\"jn\" joinRef=\"j1\"/>"
            + "  <sink id=\"outJ\" bean=\"joinSink\"/>"
            + "</transforms>"
            + "<joins>"
            + "  <joinSpec joinId=\"j1\" joinType=\"INNER\" leftKeyExprs=\"event\" rightKeyExprs=\"event\""
            + "            windowStrategyRef=\"wsJoin\"/>"
            + "</joins>"
            + "<windowingStrategies>"
            + "  <strategy strategyId=\"wsAgg\" windowFnId=\"TUMBLE\" duration=\"60000\" triggerId=\"count:2\"/>"
            + "  <strategy strategyId=\"wsJoin\" windowFnId=\"TUMBLE\" duration=\"60000\"/>"
            + "</windowingStrategies>"
            + "<edges>"
            + "  <edge id=\"e1\" from=\"srcA\" to=\"k1\"/>"
            + "  <edge id=\"e2\" from=\"k1\" to=\"w1\"/>"
            + "  <edge id=\"e3\" from=\"w1\" to=\"agg\"/>"
            + "  <edge id=\"e4\" from=\"agg\" to=\"outA\"/>"
            + "  <edge id=\"eL\" from=\"srcL\" to=\"jn\" side=\"left\"/>"
            + "  <edge id=\"eR\" from=\"srcR\" to=\"jn\" side=\"right\"/>"
            + "  <edge id=\"eJ\" from=\"jn\" to=\"outJ\"/>"
            + "</edges>"
            + "</stream>";

    private static SourceFunction<Object> boundedSource(List<Object> data) {
        return new SourceFunction<Object>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<Object> c) {
                for (Object v : data) {
                    // event-time windows/joins consume record timestamps
                    c.collectWithTimestamp(v, v instanceof Number n ? n.longValue() : 0L);
                }
                c.emitWatermark(Long.MAX_VALUE);
            }

            @Override
            public void cancel() {
            }
        };
    }

    @Test
    void minimalIrJobWithRateLimitWindowAndJoinRunsEndToEnd() throws Exception {
        List<Object> windowSink = Collections.synchronizedList(new ArrayList<>());
        List<Object> joinSink = Collections.synchronizedList(new ArrayList<>());
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("intSource", boundedSource(List.of(1, 2, 3, 4)));
        bindings.put("leftSource", boundedSource(List.of("a", "b")));
        bindings.put("rightSource", boundedSource(List.of("a", "c")));
        bindings.put("sumAgg", new io.nop.stream.flow.testing.SumAggregateFunction());
        bindings.put("intSink", (SinkFunction<Object>) windowSink::add);
        bindings.put("joinSink", (SinkFunction<Object>) v -> joinSink.add(String.valueOf(v)));

        XNode node = XNodeParser.instance().parseFromText(null, DSL);
        var compiledModel = (io.nop.stream.flow.model.StreamModel)
                new io.nop.xlang.xdsl.DslModelParser().parseFromNode(node);
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            Object b = bindings.get(ref);
            if (b == null) {
                throw new IllegalArgumentException("no bean binding for " + ref);
            }
            if (!expectedType.isInstance(b)) {
                throw new IllegalArgumentException("bean " + ref + " does not implement "
                        + expectedType.getName());
            }
            return b;
        });
        IrStreamLauncher.launch("fdp-e2e", node, compiledModel, ctx, env);

        // window branch: the declared count:2 trigger fires the 60s window twice
        // (sums 1+2 and 3+4) without any watermark progress
        assertEquals(List.of(3, 7), windowSink,
                "window chain (keyBy → virtual window with declared trigger → aggregate) "
                        + "must fire per declaration");
        // join branch: INNER window join over {a,b} × {a,c} matches on a only
        assertEquals(1, joinSink.size(), "join chain must produce exactly the a=a match");
        assertTrue(joinSink.get(0).toString().contains("a"),
                "the join match content is committed to the sink");
    }
}
