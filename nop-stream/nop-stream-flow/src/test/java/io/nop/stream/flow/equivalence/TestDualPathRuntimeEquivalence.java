/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.equivalence;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.impl.ClassPathResource;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.BeanContainerBuilder;
import io.nop.stream.cep.functions.PatternProcessFunction;
import io.nop.stream.core.assembly.SubtaskCtx;
import io.nop.stream.core.common.eventtime.WatermarkStrategy;
import io.nop.stream.core.common.functions.FilterFunction;
import io.nop.stream.core.common.functions.FlatMapFunction;
import io.nop.stream.core.common.functions.KeyedProcessFunction;
import io.nop.stream.core.common.functions.MapFunction;
import io.nop.stream.core.common.functions.PerSubtaskFactory;
import io.nop.stream.core.common.functions.ProcessFunction;
import io.nop.stream.core.common.functions.ReduceFunction;
import io.nop.stream.core.common.state.ValueState;
import io.nop.stream.core.common.state.ValueStateDescriptor;
import io.nop.stream.core.model.JoinMatch;
import io.nop.stream.core.operators.Shareable;
import io.nop.stream.core.operators.StreamMap;
import io.nop.stream.core.util.Collector;
import io.nop.stream.flow.testing.SumAggregateFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/**
 * Plan 2599 Phase 2 — per-operator dual-path runtime equivalence suite covering all 18
 * shared DSL operators (contract: {@code ai-dev/design/nop-stream/dual-path-equivalence-design.md}).
 *
 * <p>Every test feeds the <b>exact same XNode</b> into Path A ({@code StreamModelDslBuilder}
 * → DataStream API → {@code env.execute}) and Path B ({@code SqlIrExpander} →
 * {@code StreamModelNormalizer} → GraphIR → 5-arg {@code IrStreamLauncher.launch}) on
 * isolated single-use environments and asserts runtime output equivalence:
 * <ul>
 *   <li>Single-input serial operators ({@code parallelism=1}): ordered list equality.</li>
 *   <li>Multi-input / parallel operators ({@code union}, {@code join}, {@code parallelism>1}):
 *       multiset equality.</li>
 * </ul>
 */
class TestDualPathRuntimeEquivalence {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
        BeanContainer.registerInstance(null);
    }

    // ==================== 1. source ====================

    @Test
    void testSourceDualPathEquivalence() throws Exception {
        // Bean source with rateLimitRowsPerSecond + tableId declaration
        String beanXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-source-bean\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\" rateLimitRowsPerSecond=\"1000000\" tableId=\"db.events\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("s1", "s2", "s3"))
                .registerSink("outSink")
                .run("op-source-bean", beanXml)
                .assertOrderedEquals("outSink", List.of("s1", "s2", "s3"));

        // Inline XPL <source> body
        String xplXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-source-xpl\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\"><source>ctx.collect(\"x1\"); ctx.collect(\"x2\");</source></source>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        DualPathEquivalenceHarness.create()
                .registerSink("outSink")
                .run("op-source-xpl", xplXml)
                .assertOrderedEquals("outSink", List.of("x1", "x2"));

        // DSL v2 inline <script> source body
        String scriptXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-source-script\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\"><script>ctx.collect(\"v2a\"); ctx.collect(\"v2b\");</script></source>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        DualPathEquivalenceHarness.create()
                .registerSink("outSink")
                .run("op-source-script", scriptXml)
                .assertOrderedEquals("outSink", List.of("v2a", "v2b"));
    }

    // ==================== 2. sink ====================

    @Test
    void testSinkDualPathEquivalence() throws Exception {
        // Bean sink
        String beanXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-sink-bean\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("k1", "k2"))
                .registerSink("outSink")
                .run("op-sink-bean", beanXml)
                .assertOrderedEquals("outSink", List.of("k1", "k2"));

        // Inline XPL <sink><source> body
        String xplXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-sink-xpl\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<sink id=\"out\"><source>"
                        + "import io.nop.stream.flow.equivalence.DualPathEquivalenceHarness;\n"
                        + "DualPathEquivalenceHarness.recordXplSink(\"sink:\" + event);"
                        + "</source></sink>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("p", "q"))
                .run("op-sink-xpl", xplXml)
                .assertXplSinkOrderedEquals(List.of("sink:p", "sink:q"));
    }

    // ==================== 3. map ====================

    @Test
    void testMapDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-map\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<map id=\"m1\"><source>event.toUpperCase()</source></map>"
                        + "<map id=\"m2\" bean=\"suffixMap\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"m1\"/>"
                        + "<edge id=\"e2\" from=\"m1\" to=\"m2\"/>"
                        + "<edge id=\"e3\" from=\"m2\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("a", "b", "c"))
                .registerBean("suffixMap", () -> (MapFunction<String, String>) v -> v + "!")
                .registerSink("outSink")
                .run("op-map", xml)
                .assertOrderedEquals("outSink", List.of("A!", "B!", "C!"));
    }

    // ==================== 4. filter ====================

    @Test
    void testFilterDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-filter\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<filter id=\"f1\"><source>event % 2 == 0</source></filter>"
                        + "<filter id=\"f2\" bean=\"gtFour\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"f1\"/>"
                        + "<edge id=\"e2\" from=\"f1\" to=\"f2\"/>"
                        + "<edge id=\"e3\" from=\"f2\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("intSrc", List.of(1, 2, 3, 4, 5, 6, 7, 8))
                .registerBean("gtFour", () -> (FilterFunction<Integer>) v -> v > 4)
                .registerSink("outSink")
                .run("op-filter", xml)
                .assertOrderedEquals("outSink", List.of(6, 8));
    }

    // ==================== 5. flatMap ====================

    @Test
    void testFlatMapDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-flatmap\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<flatMap id=\"fm1\"><source>"
                        + "for (let p of event.split(\",\")) { out.collect(p); }"
                        + "</source></flatMap>"
                        + "<flatMap id=\"fm2\" bean=\"dupFlatMap\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"fm1\"/>"
                        + "<edge id=\"e2\" from=\"fm1\" to=\"fm2\"/>"
                        + "<edge id=\"e3\" from=\"fm2\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("a,b", "c"))
                .registerBean("dupFlatMap", () -> (FlatMapFunction<String, String>) (v, out) -> {
                    out.collect(v + "1");
                    out.collect(v + "2");
                })
                .registerSink("outSink")
                .run("op-flatmap", xml)
                .assertOrderedEquals("outSink", List.of("a1", "a2", "b1", "b2", "c1", "c2"));
    }

    // ==================== 6. keyBy ====================

    @Test
    void testKeyByDualPathEquivalence() throws Exception {
        // Explicit <keyBy> vertex form at parallelism=1 (ordered)
        String vertexXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-keyby-vertex\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"evSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event.k\"/>"
                        + "<reduce id=\"r1\" bean=\"sumVal\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"r1\"/>"
                        + "<edge id=\"e3\" from=\"r1\" to=\"out\"/>"
                        + "</edges>");
        List<Map<String, Object>> events = List.of(
                Map.of("k", "A", "v", 1),
                Map.of("k", "B", "v", 10),
                Map.of("k", "A", "v", 2),
                Map.of("k", "B", "v", 20));
        DualPathEquivalenceHarness.create()
                .registerSource("evSrc", events)
                .registerBean("sumVal", () -> (ReduceFunction<Map<String, Object>>) (a, b) ->
                        Map.of("k", a.get("k"),
                                "v", ((Number) a.get("v")).intValue() + ((Number) b.get("v")).intValue()))
                .registerSink("outSink", v -> ((Map<?, ?>) v).get("k") + "=" + ((Map<?, ?>) v).get("v"))
                .run("op-keyby-vertex", vertexXml)
                .assertOrderedEquals("outSink", List.of("A=1", "B=10", "A=3", "B=30"));

        // Edge partition="HASH" keyExpr="..." form at parallelism=2 (multiset across parallel subtasks)
        String hashEdgeXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-keyby-hash-edge\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"evSrc\" parallelism=\"1\"/>"
                        + "<reduce id=\"r1\" bean=\"sumVal\" parallelism=\"2\"/>"
                        + "<sink id=\"out\" bean=\"outSink\" parallelism=\"2\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"r1\" partition=\"HASH\" keyExpr=\"event.k\"/>"
                        + "<edge id=\"e2\" from=\"r1\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("evSrc", events)
                .registerBean("sumVal", () -> (ReduceFunction<Map<String, Object>>) (a, b) ->
                        Map.of("k", a.get("k"),
                                "v", ((Number) a.get("v")).intValue() + ((Number) b.get("v")).intValue()))
                .registerSink("outSink", v -> ((Map<?, ?>) v).get("k") + "=" + ((Map<?, ?>) v).get("v"))
                .run("op-keyby-hash-edge", hashEdgeXml)
                .assertMultisetEquals("outSink", List.of("A=1", "B=10", "A=3", "B=30"));
    }

    // ==================== 7. window + aggregate ====================

    @Test
    void testWindowAggregateDualPathEquivalence() throws Exception {
        // Tumbling event-time window (1s) + SumAggregateFunction bean
        List<Integer> values = List.of(1, 2, 3, 10, 20);
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-window-aggregate\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"w1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"0\"/>"
                        + "<window id=\"win\" strategyRef=\"w1s\"/>"
                        + "<aggregate id=\"agg\" bean=\"sumAgg\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e3\" from=\"win\" to=\"agg\"/>"
                        + "<edge id=\"e4\" from=\"agg\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                // 1,2,3 in [0,1000) -> 6; 10,20 in [1000,2000) -> 30
                .registerEventTimeSource("intSrc", values, v -> v < 10 ? v * 100L : 1000L + v * 10L, true)
                .registerBean("sumAgg", SumAggregateFunction::new)
                .registerSink("outSink")
                .run("op-window-aggregate", xml)
                .assertOrderedEquals("outSink", List.of(6, 30));
    }

    // ==================== 8. window + reduce ====================

    @Test
    void testWindowReduceDualPathEquivalence() throws Exception {
        List<Integer> values = List.of(5, 7, 11, 13);
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-window-reduce\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"w1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"0\"/>"
                        + "<window id=\"win\" strategyRef=\"w1s\"/>"
                        + "<reduce id=\"red\"><source>a + b</source></reduce>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e3\" from=\"win\" to=\"red\"/>"
                        + "<edge id=\"e4\" from=\"red\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                // 5,7 in [0,1000) -> 12; 11,13 in [1000,2000) -> 24
                .registerEventTimeSource("intSrc", values, v -> v < 10 ? v * 10L : 1000L + v * 10L, true)
                .registerSink("outSink")
                .run("op-window-reduce", xml)
                .assertOrderedEquals("outSink", List.of(12, 24));
    }

    // ==================== 9. reduce (windowless) ====================

    @Test
    void testReduceDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-reduce\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event % 2\"/>"
                        + "<reduce id=\"red\"><source>a + b</source></reduce>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"red\"/>"
                        + "<edge id=\"e3\" from=\"red\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                // odd key: 1 -> 1, 3 -> 4, 5 -> 9; even key: 2 -> 2, 4 -> 6
                .registerSource("intSrc", List.of(1, 2, 3, 4, 5))
                .registerSink("outSink")
                .run("op-reduce", xml)
                .assertOrderedEquals("outSink", List.of(1, 2, 4, 6, 9));
    }

    // ==================== 10. process (non-keyed + keyed) ====================

    @Shareable
    public static final class TaggingProcessFn extends ProcessFunction<String, String> {
        private static final long serialVersionUID = 1L;

        @Override
        public void processElement(String value, Context ctx, Collector<String> out) {
            out.collect("proc:" + value);
        }
    }

    public static final class KeyedSeqProcessFn
            extends KeyedProcessFunction<String, String, String>
            implements PerSubtaskFactory<KeyedSeqProcessFn> {
        private static final long serialVersionUID = 1L;
        private static final ValueStateDescriptor<Integer> SEQ_DESC =
                new ValueStateDescriptor<>("seq", Integer.class);
        private transient ValueState<Integer> seqState;

        @Override
        public KeyedSeqProcessFn forSubtask(SubtaskCtx ctx) {
            return new KeyedSeqProcessFn();
        }

        @Override
        public void processElement(String value, ProcessFunction<String, String>.Context ctx,
                                   Collector<String> out) throws Exception {
            if (seqState == null) {
                seqState = getRuntimeContext().getKeyedStateStore().getState(SEQ_DESC);
            }
            Integer prev = seqState.value();
            int next = (prev == null ? 0 : prev) + 1;
            seqState.update(next);
            out.collect(value + "#" + next);
        }
    }

    @Test
    void testProcessDualPathEquivalence() throws Exception {
        // Non-keyed ProcessFunction
        String plainXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-process-plain\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<process id=\"p1\" bean=\"tagProc\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"p1\"/>"
                        + "<edge id=\"e2\" from=\"p1\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("x", "y"))
                .registerBean("tagProc", TaggingProcessFn::new)
                .registerSink("outSink")
                .run("op-process-plain", plainXml)
                .assertOrderedEquals("outSink", List.of("proc:x", "proc:y"));

        // Keyed KeyedProcessFunction with keyed ValueState
        String keyedXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-process-keyed\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event.substring(0, 1)\"/>"
                        + "<process id=\"p1\" bean=\"keyedProc\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"p1\"/>"
                        + "<edge id=\"e3\" from=\"p1\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("a1", "b1", "a2", "b2"))
                .registerBean("keyedProc", KeyedSeqProcessFn::new)
                .registerSink("outSink")
                .run("op-process-keyed", keyedXml)
                .assertOrderedEquals("outSink", List.of("a1#1", "b1#1", "a2#2", "b2#2"));
    }

    // ==================== 11. union ====================

    @Test
    void testUnionDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-union\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src1\"/>"
                        + "<source id=\"s2\" bean=\"src2\"/>"
                        + "<union id=\"u1\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"s1\" to=\"u1\"/>"
                        + "<edge id=\"e2\" from=\"s2\" to=\"u1\"/>"
                        + "<edge id=\"e3\" from=\"u1\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("src1", List.of("L1", "L2"))
                .registerSource("src2", List.of("R1", "R2", "R3"))
                .registerSink("outSink")
                .run("op-union", xml)
                .assertMultisetEquals("outSink", List.of("L1", "L2", "R1", "R2", "R3"));
    }

    // ==================== 12. custom ====================

    @Test
    void testCustomDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-custom\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<custom id=\"cu\" customType=\"customUpperOp\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"cu\"/>"
                        + "<edge id=\"e2\" from=\"cu\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("hello", "world"))
                .registerBean("customUpperOp", () -> new StreamMap<>((MapFunction<String, String>) s -> "[" + s.toUpperCase() + "]"))
                .registerSink("outSink")
                .run("op-custom", xml)
                .assertOrderedEquals("outSink", List.of("[HELLO]", "[WORLD]"));
    }

    // ==================== 13. join (incl. B-only joinSideTag) ====================

    @Test
    void testJoinDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-join\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<joins>"
                        + "<joinSpec joinId=\"eqJoin\" joinType=\"INNER\" leftKeyExprs=\"event.id\" rightKeyExprs=\"event.id\"/>"
                        + "</joins>"
                        + "<transforms>"
                        + "<source id=\"sL\" bean=\"leftSrc\"/>"
                        + "<source id=\"sR\" bean=\"rightSrc\"/>"
                        + "<join id=\"jn\" joinRef=\"eqJoin\"/>"
                        + "<sink id=\"out\" bean=\"joinSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"eL\" from=\"sL\" to=\"jn\" side=\"left\"/>"
                        + "<edge id=\"eR\" from=\"sR\" to=\"jn\" side=\"right\"/>"
                        + "<edge id=\"eOut\" from=\"jn\" to=\"out\"/>"
                        + "</edges>");
        List<Map<String, Object>> left = List.of(
                Map.of("id", "k1", "lv", "L1"),
                Map.of("id", "k2", "lv", "L2"),
                Map.of("id", "k3", "lv", "L3"));
        List<Map<String, Object>> right = List.of(
                Map.of("id", "k1", "rv", "R1"),
                Map.of("id", "k3", "rv", "R3"),
                Map.of("id", "k4", "rv", "R4"));
        DualPathEquivalenceHarness.create()
                .registerSource("leftSrc", left)
                .registerSource("rightSrc", right)
                .registerSink("joinSink", v -> {
                    JoinMatch<?, ?> m = (JoinMatch<?, ?>) v;
                    Map<?, ?> l = (Map<?, ?>) m.getLeft();
                    Map<?, ?> r = (Map<?, ?>) m.getRight();
                    return l.get("id") + ":" + l.get("lv") + "+" + r.get("rv");
                })
                .run("op-join", xml)
                .assertMultisetEquals("joinSink", List.of("k1:L1+R1", "k3:L3+R3"));
    }

    // ==================== 14. cep ====================

    public static final class AlertPatternProcessFn extends PatternProcessFunction<Map<String, Object>, String> {
        private static final long serialVersionUID = 1L;

        @Override
        public void processMatch(Map<String, List<Map<String, Object>>> match, Context ctx,
                                 Collector<String> out) {
            List<Map<String, Object>> hits = match.get("high");
            if (hits != null) {
                for (Map<String, Object> e : hits) {
                    out.collect("alert:" + e.get("user") + ":" + e.get("amt"));
                }
            }
        }
    }

    @Test
    void testCepDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-cep\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<patterns>"
                        + "<pattern name=\"highAmt\" start=\"high\">"
                        + "  <single name=\"high\"><where>return event.amt &gt; 100;</where></single>"
                        + "</pattern>"
                        + "</patterns>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"evSrc\"/>"
                        + "<timestampsAndWatermarks id=\"ts\" watermarkStrategyBean=\"wmStrategy\" watermarkInterval=\"0\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event.user\"/>"
                        + "<cep id=\"cep1\" patternRef=\"highAmt\" bean=\"alertFn\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"ts\"/>"
                        + "<edge id=\"e2\" from=\"ts\" to=\"kb\"/>"
                        + "<edge id=\"e3\" from=\"kb\" to=\"cep1\"/>"
                        + "<edge id=\"e4\" from=\"cep1\" to=\"out\"/>"
                        + "</edges>");
        List<Map<String, Object>> events = List.of(
                Map.of("user", "u1", "amt", 50, "ts", 100L),
                Map.of("user", "u1", "amt", 150, "ts", 200L),
                Map.of("user", "u2", "amt", 200, "ts", 300L),
                Map.of("user", "u1", "amt", 80, "ts", 400L));
        DualPathEquivalenceHarness.create()
                .registerSource("evSrc", events)
                .registerBean("wmStrategy", () -> WatermarkStrategy.<Map<String, Object>>forMonotonousTimestamps()
                        .withTimestampAssigner((e, ts) -> ((Number) e.get("ts")).longValue()))
                .registerBean("alertFn", AlertPatternProcessFn::new)
                .registerSink("outSink")
                .run("op-cep", xml)
                .assertOrderedEquals("outSink", List.of("alert:u1:150", "alert:u2:200"));
    }

    // ==================== 15. sideOutput ====================

    @Test
    void testSideOutputDualPathEquivalence() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-sideoutput\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<sideOutput id=\"tap\" tag=\"big\" condition=\"event &gt; 10\"/>"
                        + "<map id=\"sideMap\"><source>\"BIG:\" + event</source></map>"
                        + "<sink id=\"mainOut\" bean=\"mainSink\"/>"
                        + "<sink id=\"sideOut\" bean=\"sideSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e0\" from=\"src\" to=\"tap\"/>"
                        + "<edge id=\"e1\" from=\"tap\" to=\"mainOut\"/>"
                        + "<edge id=\"e2\" from=\"tap\" to=\"sideMap\" outputTag=\"big\"/>"
                        + "<edge id=\"e3\" from=\"sideMap\" to=\"sideOut\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.DualPathResult result = DualPathEquivalenceHarness.create()
                .registerSource("intSrc", List.of(5, 15, 8, 25))
                .registerSink("mainSink")
                .registerSink("sideSink")
                .run("op-sideoutput", xml);
        result.assertOrderedEquals("mainSink", List.of(5, 15, 8, 25));
        result.assertOrderedEquals("sideSink", List.of("BIG:15", "BIG:25"));
    }

    // ==================== 16. timestampsAndWatermarks ====================

    @Test
    void testTimestampsAndWatermarksDualPathEquivalence() throws Exception {
        List<Map<String, Object>> events = List.of(
                Map.of("v", 1, "ts", 100L),
                Map.of("v", 2, "ts", 200L),
                Map.of("v", 3, "ts", 1200L),
                Map.of("v", 4, "ts", 2500L));

        // Bean WatermarkStrategy + watermarkInterval="0" driving downstream 1s tumbling window
        String beanXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-tswm-bean\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"w1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"evSrc\"/>"
                        + "<timestampsAndWatermarks id=\"ts\" watermarkStrategyBean=\"wmBean\" watermarkInterval=\"0\"/>"
                        + "<map id=\"val\"><source>event.v</source></map>"
                        + "<keyBy id=\"kb\" keyExpr=\"0\"/>"
                        + "<window id=\"win\" strategyRef=\"w1s\"/>"
                        + "<aggregate id=\"agg\" bean=\"sumAgg\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"ts\"/>"
                        + "<edge id=\"e2\" from=\"ts\" to=\"val\"/>"
                        + "<edge id=\"e3\" from=\"val\" to=\"kb\"/>"
                        + "<edge id=\"e4\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e5\" from=\"win\" to=\"agg\"/>"
                        + "<edge id=\"e6\" from=\"agg\" to=\"out\"/>"
                        + "</edges>");
        // Watermarks emitted per event + EOS flush: [0,1000)=1+2=3, [1000,2000)=3, [2000,3000)=4.
        DualPathEquivalenceHarness.create()
                .registerSource("evSrc", events)
                .registerBean("wmBean", () -> WatermarkStrategy.<Map<String, Object>>forMonotonousTimestamps()
                        .withTimestampAssigner((e, ts) -> ((Number) e.get("ts")).longValue()))
                .registerBean("sumAgg", SumAggregateFunction::new)
                .registerSink("outSink")
                .run("op-tswm-bean", beanXml)
                .assertOrderedEquals("outSink", List.of(3, 3, 4));

        // Inline XPL timestampAssigner + watermarkGenerator
        String xplXml = DualPathEquivalenceHarness.streamXml(
                "name=\"op-tswm-xpl\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"w1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"evSrc\"/>"
                        + "<timestampsAndWatermarks id=\"ts\" watermarkInterval=\"0\">"
                        + "  <timestampAssigner>return event.ts;</timestampAssigner>"
                        + "  <watermarkGenerator>"
                        + "    import io.nop.stream.core.streamrecord.watermark.Watermark;\n"
                        + "    output.emitWatermark(new Watermark(eventTimestamp));"
                        + "  </watermarkGenerator>"
                        + "</timestampsAndWatermarks>"
                        + "<map id=\"val\"><source>event.v</source></map>"
                        + "<keyBy id=\"kb\" keyExpr=\"0\"/>"
                        + "<window id=\"win\" strategyRef=\"w1s\"/>"
                        + "<aggregate id=\"agg\" bean=\"sumAgg\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"ts\"/>"
                        + "<edge id=\"e2\" from=\"ts\" to=\"val\"/>"
                        + "<edge id=\"e3\" from=\"val\" to=\"kb\"/>"
                        + "<edge id=\"e4\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e5\" from=\"win\" to=\"agg\"/>"
                        + "<edge id=\"e6\" from=\"agg\" to=\"out\"/>"
                        + "</edges>");
        DualPathEquivalenceHarness.create()
                .registerSource("evSrc", events)
                .registerBean("sumAgg", SumAggregateFunction::new)
                .registerSink("outSink")
                .run("op-tswm-xpl", xplXml)
                .assertOrderedEquals("outSink", List.of(3, 3, 4));
    }

    // ==================== 17. sql (top-level model generator) ====================

    private static void withFakeSqlCompiler(ThrowingRunnable action) throws Exception {
        BeanContainerBuilder builder = new BeanContainerBuilder(null);
        builder.addResource(new ClassPathResource(
                "classpath:_vfs/nop/stream/test/test-sql-expansion.beans.xml"));
        IBeanContainerImplementor container = builder.build("dual-path-sql-test");
        container.start();
        BeanContainer.registerInstance(container);
        try {
            action.run();
        } finally {
            container.stop();
            BeanContainer.registerInstance(null);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @Test
    void testSqlDualPathEquivalence() throws Exception {
        withFakeSqlCompiler(() -> {
            String xml = DualPathEquivalenceHarness.streamXml(
                    "name=\"op-sql\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                    "<sql sinkBean=\"outSink\">"
                            + "<source>SELECT * FROM fakeSrc</source>"
                            + "</sql>");
            DualPathEquivalenceHarness.create()
                    .registerSource("fakeSrcFn", List.of("row1", "row2", "row3"))
                    .registerSink("outSink")
                    .run("op-sql", xml)
                    .assertOrderedEquals("outSink", List.of("row1", "row2", "row3"));
        });
    }

    // ==================== 18. sqlTransform ====================

    @Test
    void testSqlTransformDualPathEquivalence() throws Exception {
        withFakeSqlCompiler(() -> {
            String xml = DualPathEquivalenceHarness.streamXml(
                    "name=\"op-sqltransform\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                    "<transforms>"
                            + "<source id=\"src\" bean=\"strSrc\"/>"
                            + "<sqlTransform id=\"st\"><source>SELECT x FROM t WHERE x &gt; 0</source></sqlTransform>"
                            + "<map id=\"post\"><source>\"sql:\" + event</source></map>"
                            + "<sink id=\"out\" bean=\"outSink\"/>"
                            + "</transforms>"
                            + "<edges>"
                            + "<edge id=\"e1\" from=\"src\" to=\"st\"/>"
                            + "<edge id=\"e2\" from=\"st\" to=\"post\"/>"
                            + "<edge id=\"e3\" from=\"post\" to=\"out\"/>"
                            + "</edges>");
            DualPathEquivalenceHarness.create()
                    .registerSource("strSrc", List.of("t1", "t2", "t3"))
                    .registerSink("outSink")
                    .run("op-sqltransform", xml)
                    .assertOrderedEquals("outSink", List.of("sql:t1", "sql:t2", "sql:t3"));
        });
    }
}
