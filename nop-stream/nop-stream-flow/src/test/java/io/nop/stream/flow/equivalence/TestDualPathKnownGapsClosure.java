/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.equivalence;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.SubtaskCtx;
import io.nop.stream.core.common.functions.KeyedProcessFunction;
import io.nop.stream.core.common.functions.PerSubtaskFactory;
import io.nop.stream.core.common.functions.ProcessFunction;
import io.nop.stream.core.common.functions.ReduceFunction;
import io.nop.stream.core.common.state.ValueState;
import io.nop.stream.core.common.state.ValueStateDescriptor;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.operators.Shareable;
import io.nop.stream.core.util.Collector;
import io.nop.stream.flow.assembly.IrStreamLauncher;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_BEAN_TYPE_MISMATCH;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2599 Phase 2 — focused regression pins for the 4 known dual-path runtime gaps:
 * <ol>
 *   <li>Gap #1: {@code <window> → <reduce>} degraded to windowless reduce on Path B
 *       ({@code StreamJobBuilder} ignored {@code node.getWindow()}).</li>
 *   <li>Gap #2: inline XPL {@code <source>}/{@code <script>} and {@code <sink>} bodies
 *       were not bound by {@code IrStreamLauncher.compile} nor read by
 *       {@code StreamJobBuilder.sourceProvider/sinkProvider}.</li>
 *   <li>Gap #3: {@code StreamJobBuilder} {@code case "process"} ignored
 *       {@code node.getKeying()} — failing to align {@code KeyedProcessFunction} type
 *       resolution and typed-reject parity with Path A.</li>
 *   <li>Gap #4: {@code IrStreamLauncher.launch} invoked {@code applyModelEnvironment}
 *       after {@code compile()}, so root-level {@code parallelism} never propagated to
 *       undeclared IR nodes / compiled vertices.</li>
 * </ol>
 */
class TestDualPathKnownGapsClosure {

    @BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    // ==================== Gap #1: window → reduce ====================

    @Test
    void gap1WindowReduceBeanProducesWindowedResultNotRunningSum() throws Exception {
        // Two 1s tumbling event-time windows: [0,1000) -> 10+20=30, [1000,2000) -> 30+40=70.
        // If IR path ignores node.getWindow(), it emits 4 running sums [10, 30, 60, 100].
        List<Map<String, Object>> events = List.of(
                Map.of("k", "g", "v", 10, "ts", 100L),
                Map.of("k", "g", "v", 20, "ts", 200L),
                Map.of("k", "g", "v", 30, "ts", 1100L),
                Map.of("k", "g", "v", 40, "ts", 1200L));

        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap1-win-reduce-bean\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"w1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"evSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event.k\"/>"
                        + "<window id=\"win\" strategyRef=\"w1s\"/>"
                        + "<reduce id=\"red\" bean=\"sumMapReduce\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e3\" from=\"win\" to=\"red\"/>"
                        + "<edge id=\"e4\" from=\"red\" to=\"out\"/>"
                        + "</edges>");

        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerEventTimeSource("evSrc", events, e -> ((Number) e.get("ts")).longValue(), true)
                .registerBean("sumMapReduce", () -> (ReduceFunction<Map<String, Object>>) (a, b) ->
                        Map.of("k", a.get("k"),
                                "v", ((Number) a.get("v")).intValue() + ((Number) b.get("v")).intValue()))
                .registerSink("outSink", v -> ((Map<?, ?>) v).get("v"));

        DualPathEquivalenceHarness.DualPathResult result = harness.run("gap1-win-reduce-bean", xml);
        result.assertOrderedEquals("outSink", List.of(30, 70));
    }

    @Test
    void gap1WindowReduceXplProducesWindowedResult() throws Exception {
        List<Integer> events = List.of(10, 20, 30, 40);
        // Timestamps: 10->100ms, 20->200ms (window [0,1000) -> 30);
        //             30->1100ms, 40->1200ms (window [1000,2000) -> 70).
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap1-win-reduce-xpl\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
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

        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerEventTimeSource("intSrc", events, v -> v <= 20 ? v * 10L : 1000L + v * 10L, true)
                .registerSink("outSink");

        DualPathEquivalenceHarness.DualPathResult result = harness.run("gap1-win-reduce-xpl", xml);
        result.assertOrderedEquals("outSink", List.of(30, 70));
    }

    // ==================== Gap #2: xpl source / sink ====================

    @Test
    void gap2XplSourceAndXplSinkRunIdenticallyOnBothPaths() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap2-xpl-src-sink\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\"><source>"
                        + "ctx.collect(\"alpha\"); ctx.collect(\"beta\");"
                        + "</source></source>"
                        + "<map id=\"up\"><source>event.toUpperCase()</source></map>"
                        + "<sink id=\"out\"><source>"
                        + "import io.nop.stream.flow.equivalence.DualPathEquivalenceHarness;\n"
                        + "DualPathEquivalenceHarness.recordXplSink(event);"
                        + "</source></sink>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"up\"/>"
                        + "<edge id=\"e2\" from=\"up\" to=\"out\"/>"
                        + "</edges>");

        DualPathEquivalenceHarness.DualPathResult result =
                DualPathEquivalenceHarness.create().run("gap2-xpl-src-sink", xml);
        result.assertXplSinkOrderedEquals(List.of("ALPHA", "BETA"));
    }

    @Test
    void gap2XplScriptSourceRunsIdenticallyOnBothPaths() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap2-xpl-script-src\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\"><script>"
                        + "ctx.collect(1); ctx.collect(2); ctx.collect(3);"
                        + "</script></source>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"out\"/>"
                        + "</edges>");

        DualPathEquivalenceHarness.DualPathResult result = DualPathEquivalenceHarness.create()
                .registerSink("outSink")
                .run("gap2-xpl-script-src", xml);
        result.assertOrderedEquals("outSink", List.of(1, 2, 3));
    }

    @Test
    void gap2DeclarationsOnlyCompileWithXplSourceFailsTyped() {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap2-decl-only\" version=\"1\"",
                "<transforms>"
                        + "<source id=\"src\"><source>ctx.collect(1);</source></source>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        XNode node = XNodeParser.instance().parseFromText(null, xml);
        AssemblyContext ctx = new AssemblyContext((ref, type) -> {
            throw new IllegalArgumentException("unexpected bean " + ref);
        });
        StreamException ex = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("gap2-decl-only", node, ctx));
        assertEquals(ERR_STREAM_INVALID_ARG.getErrorCode(), ex.getErrorCode());
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("xpl"),
                () -> "detail should name xpl source boundary: " + ex.getParams().get(ARG_DETAIL));
    }

    // ==================== Gap #3: keyed process ====================

    public static final class KeyedRunningCounter
            extends KeyedProcessFunction<String, String, String>
            implements PerSubtaskFactory<KeyedRunningCounter> {

        private static final long serialVersionUID = 1L;
        private static final ValueStateDescriptor<Integer> COUNT_DESC =
                new ValueStateDescriptor<>("count", Integer.class);
        private transient ValueState<Integer> countState;

        @Override
        public KeyedRunningCounter forSubtask(SubtaskCtx ctx) {
            return new KeyedRunningCounter();
        }

        @Override
        public void processElement(String value, ProcessFunction<String, String>.Context ctx,
                                   Collector<String> out) throws Exception {
            if (countState == null) {
                countState = getRuntimeContext().getKeyedStateStore().getState(COUNT_DESC);
            }
            Integer prev = countState.value();
            int next = (prev == null ? 0 : prev) + 1;
            countState.update(next);
            out.collect(value + ":" + next);
        }
    }

    @Shareable
    public static final class PlainProcessFn extends ProcessFunction<String, String> {
        private static final long serialVersionUID = 1L;

        @Override
        public void processElement(String value, Context ctx, Collector<String> out) {
            out.collect("plain:" + value);
        }
    }

    @Test
    void gap3KeyedProcessFunctionRunsIdenticallyOnBothPaths() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap3-keyed-process\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event.substring(0, 1)\"/>"
                        + "<process id=\"proc\" bean=\"keyedCounter\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"proc\"/>"
                        + "<edge id=\"e3\" from=\"proc\" to=\"out\"/>"
                        + "</edges>");

        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("a1", "b1", "a2", "a3", "b2"))
                .registerBean("keyedCounter", KeyedRunningCounter::new)
                .registerSink("outSink");

        DualPathEquivalenceHarness.DualPathResult result = harness.run("gap3-keyed-process", xml);
        result.assertOrderedEquals("outSink", List.of("a1:1", "b1:1", "a2:2", "a3:3", "b2:2"));
    }

    @Test
    void gap3PlainProcessFunctionAfterKeyByIsTypedRejectedOnBothPaths() {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap3-keyed-reject-plain\" version=\"1\" parallelism=\"1\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event\"/>"
                        + "<process id=\"proc\" bean=\"plainProc\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"proc\"/>"
                        + "<edge id=\"e3\" from=\"proc\" to=\"out\"/>"
                        + "</edges>");
        XNode node = XNodeParser.instance().parseFromText(null, xml);
        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("a"))
                .registerBean("plainProc", PlainProcessFn::new)
                .registerSink("outSink");

        StreamException exA = assertThrows(StreamException.class,
                () -> harness.runPathA("gap3-reject", node),
                "Path A must reject non-KeyedProcessFunction after keyBy");
        assertEquals(ERR_STREAM_BEAN_TYPE_MISMATCH.getErrorCode(), exA.getErrorCode());

        StreamException exB = assertThrows(StreamException.class,
                () -> harness.runPathB("gap3-reject", node),
                "Path B must reject non-KeyedProcessFunction after keyBy (parity with Path A)");
        assertEquals(ERR_STREAM_BEAN_TYPE_MISMATCH.getErrorCode(), exB.getErrorCode());
    }

    // ==================== Gap #4: applyModelEnvironment timing & root parallelism ====================

    @Test
    void gap4RootParallelismPropagatesToUndeclaredNodesOnIrLaunch() throws Exception {
        // Root parallelism=3, no per-node parallelism declared: every subtask of the source
        // executes once, producing 3 copies of "v-p" on BOTH Path A and Path B.
        // Before fix: Path B compiled vertices at parallelism=1 and produced only 1 copy.
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap4-root-parallelism\" version=\"1\" parallelism=\"3\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"oneSrc\"/>"
                        + "<map id=\"m1\"><source>event + \"-p\"</source></map>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"m1\"/>"
                        + "<edge id=\"e2\" from=\"m1\" to=\"out\"/>"
                        + "</edges>");

        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("oneSrc", List.of("v"))
                .registerSink("outSink");

        DualPathEquivalenceHarness.DualPathResult result = harness.run("gap4-root-parallelism", xml);
        assertEquals(3, result.envA().getParallelism());
        assertEquals(3, result.envB().getParallelism());
        assertEquals(0L, result.envB().getWatermarkInterval());
        result.assertMultisetEquals("outSink", List.of("v-p", "v-p", "v-p"));
    }

    @Test
    void gap4ExplicitNodeParallelismOverridesRootParallelism() throws Exception {
        // Root parallelism=3, explicit source parallelism=1 across HASH boundary into
        // undeclared map/sink (inheriting 3): source emits each item exactly ONCE (not 3x).
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"gap4-override-parallelism\" version=\"1\" parallelism=\"3\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"src\" bean=\"strSrc\" parallelism=\"1\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event\"/>"
                        + "<map id=\"m1\"><source>event + \"-ok\"</source></map>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"m1\"/>"
                        + "<edge id=\"e3\" from=\"m1\" to=\"out\"/>"
                        + "</edges>");

        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("strSrc", List.of("a", "b", "c"))
                .registerSink("outSink");

        DualPathEquivalenceHarness.DualPathResult result = harness.run("gap4-override-parallelism", xml);
        result.assertMultisetEquals("outSink", List.of("a-ok", "b-ok", "c-ok"));
    }

    // ==================== New Diff #3: window accumulationMode & maxDelay ====================

    @Test
    void newDiffWindowAccumulationModeHonoredOnBothPaths() throws Exception {
        // count:2 trigger fires twice inside one 60s window for inputs [1, 2, 3, 4]:
        //   DISCARDING  -> [3, 7]
        //   ACCUMULATING -> [3, 10] (second firing accumulates on top of first pane)
        // Before fix, StreamJobBuilder ignored winCfg.accumulationMode and hardcoded DISCARDING.
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"new-diff-acc-mode\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"wAcc\" windowFnId=\"tumbling-event-time\" duration=\"60s\""
                        + " triggerId=\"count:2\" accumulationMode=\"ACCUMULATING\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"0\"/>"
                        + "<window id=\"win\" strategyRef=\"wAcc\"/>"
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
                .registerEventTimeSource("intSrc", List.of(1, 2, 3, 4), v -> v * 10L, false)
                .registerBean("sumAgg", io.nop.stream.flow.testing.SumAggregateFunction::new)
                .registerSink("outSink")
                .run("new-diff-acc-mode", xml)
                .assertOrderedEquals("outSink", List.of(3, 10));
    }

    @Test
    void newDiffWindowAccumulatingAndRetractingRejectedOnBothPaths() {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"new-diff-retract-reject\" version=\"1\" parallelism=\"1\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"wRet\" windowFnId=\"tumbling-event-time\" duration=\"60s\""
                        + " accumulationMode=\"ACCUMULATING_AND_RETRACTING\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"intSrc\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"0\"/>"
                        + "<window id=\"win\" strategyRef=\"wRet\"/>"
                        + "<aggregate id=\"agg\" bean=\"sumAgg\"/>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"kb\"/>"
                        + "<edge id=\"e2\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e3\" from=\"win\" to=\"agg\"/>"
                        + "<edge id=\"e4\" from=\"agg\" to=\"out\"/>"
                        + "</edges>");
        XNode node = XNodeParser.instance().parseFromText(null, xml);
        DualPathEquivalenceHarness harness = DualPathEquivalenceHarness.create()
                .registerSource("intSrc", List.of(1))
                .registerBean("sumAgg", io.nop.stream.flow.testing.SumAggregateFunction::new)
                .registerSink("outSink");

        assertThrows(StreamException.class, () -> harness.runPathA("retract-reject", node),
                "Path A must reject ACCUMULATING_AND_RETRACTING");
        assertThrows(StreamException.class, () -> harness.runPathB("retract-reject", node),
                "Path B must reject ACCUMULATING_AND_RETRACTING (parity with Path A)");
    }
}
