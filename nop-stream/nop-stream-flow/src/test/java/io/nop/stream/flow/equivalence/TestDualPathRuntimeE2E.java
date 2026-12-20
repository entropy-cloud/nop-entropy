/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.equivalence;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.stream.core.assembly.SubtaskCtx;
import io.nop.stream.core.common.eventtime.WatermarkStrategy;
import io.nop.stream.core.common.functions.AggregateFunction;
import io.nop.stream.core.common.functions.KeyedProcessFunction;
import io.nop.stream.core.common.functions.PerSubtaskFactory;
import io.nop.stream.core.common.functions.ProcessFunction;
import io.nop.stream.core.common.state.ValueState;
import io.nop.stream.core.common.state.ValueStateDescriptor;
import io.nop.stream.core.model.JoinMatch;
import io.nop.stream.core.util.Collector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Plan 2599 Phase 2 — End-to-End composite topology dual-path runtime equivalence pins.
 *
 * <p>Verifies legal multi-operator DAGs (single-chain event-time windowing, dual-source
 * windowed equi-join, and multi-branch sideOutput + union + keyed process) execute from
 * the identical XNode through Path A ({@code StreamModelDslBuilder}) and Path B
 * ({@code IrStreamLauncher}) with identical sink outputs per the contract in
 * {@code ai-dev/design/nop-stream/dual-path-equivalence-design.md}.
 */
class TestDualPathRuntimeE2E {

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    /** Sums event.amount per keyed window and emits {@code key + "=" + sum}. */
    public static final class SumAmountByDeptAgg
            implements AggregateFunction<Map<String, Object>, Map<String, Object>, String> {
        private static final long serialVersionUID = 1L;

        @Override
        public Map<String, Object> createAccumulator() {
            Map<String, Object> acc = new LinkedHashMap<>();
            acc.put("dept", "");
            acc.put("sum", 0);
            return acc;
        }

        @Override
        public Map<String, Object> add(Map<String, Object> value, Map<String, Object> acc) {
            Map<String, Object> next = new LinkedHashMap<>(acc);
            next.put("dept", value.get("dept"));
            next.put("sum", ((Number) acc.get("sum")).intValue() + ((Number) value.get("amount")).intValue());
            return next;
        }

        @Override
        public String getResult(Map<String, Object> acc) {
            return acc.get("dept") + "=" + acc.get("sum");
        }

        @Override
        public Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
            Map<String, Object> merged = new LinkedHashMap<>();
            String dept = String.valueOf(a.get("dept")).isEmpty()
                    ? String.valueOf(b.get("dept")) : String.valueOf(a.get("dept"));
            merged.put("dept", dept);
            merged.put("sum", ((Number) a.get("sum")).intValue() + ((Number) b.get("sum")).intValue());
            return merged;
        }
    }

    public static final class VipCountProcessFn
            extends KeyedProcessFunction<String, Map<String, Object>, String>
            implements PerSubtaskFactory<VipCountProcessFn> {
        private static final long serialVersionUID = 1L;
        private static final ValueStateDescriptor<Integer> COUNT_DESC =
                new ValueStateDescriptor<>("vipCount", Integer.class);
        private transient ValueState<Integer> countState;

        @Override
        public VipCountProcessFn forSubtask(SubtaskCtx ctx) {
            return new VipCountProcessFn();
        }

        @Override
        public void processElement(Map<String, Object> value,
                                   ProcessFunction<Map<String, Object>, String>.Context ctx,
                                   Collector<String> out) throws Exception {
            if (countState == null) {
                countState = getRuntimeContext().getKeyedStateStore().getState(COUNT_DESC);
            }
            Integer prev = countState.value();
            int next = (prev == null ? 0 : prev) + 1;
            countState.update(next);
            out.collect("vip:" + value.get("user") + "#" + next);
        }
    }

    /**
     * E2E #1: {@code source → filter → timestampsAndWatermarks(0) → keyBy → window → aggregate → map → sink}.
     * Single-input serial pipeline: ordered list equality across both paths.
     */
    @Test
    void testE2eSingleChainTimestampsKeyByWindowAggregate() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"e2e-single-chain\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"w1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<transforms>"
                        + "<source id=\"src\" bean=\"orderSrc\"/>"
                        + "<filter id=\"valid\"><source>event.amount &gt; 0</source></filter>"
                        + "<timestampsAndWatermarks id=\"ts\" watermarkStrategyBean=\"wmStrategy\" watermarkInterval=\"0\"/>"
                        + "<keyBy id=\"kb\" keyExpr=\"event.dept\"/>"
                        + "<window id=\"win\" strategyRef=\"w1s\"/>"
                        + "<aggregate id=\"agg\" bean=\"deptSumAgg\"/>"
                        + "<map id=\"fmt\"><source>\"WIN:\" + event</source></map>"
                        + "<sink id=\"out\" bean=\"outSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e1\" from=\"src\" to=\"valid\"/>"
                        + "<edge id=\"e2\" from=\"valid\" to=\"ts\"/>"
                        + "<edge id=\"e3\" from=\"ts\" to=\"kb\"/>"
                        + "<edge id=\"e4\" from=\"kb\" to=\"win\"/>"
                        + "<edge id=\"e5\" from=\"win\" to=\"agg\"/>"
                        + "<edge id=\"e6\" from=\"agg\" to=\"fmt\"/>"
                        + "<edge id=\"e7\" from=\"fmt\" to=\"out\"/>"
                        + "</edges>");

        List<Map<String, Object>> orders = List.of(
                Map.of("dept", "eng", "amount", 10, "ts", 100L),
                Map.of("dept", "eng", "amount", -5, "ts", 150L),  // filtered out
                Map.of("dept", "eng", "amount", 25, "ts", 400L),
                Map.of("dept", "eng", "amount", 50, "ts", 1200L),
                Map.of("dept", "eng", "amount", 15, "ts", 1800L));

        DualPathEquivalenceHarness.create()
                .registerSource("orderSrc", orders)
                .registerBean("wmStrategy", () -> WatermarkStrategy.<Map<String, Object>>forMonotonousTimestamps()
                        .withTimestampAssigner((e, ts) -> ((Number) e.get("ts")).longValue()))
                .registerBean("deptSumAgg", SumAmountByDeptAgg::new)
                .registerSink("outSink")
                .run("e2e-single-chain", xml)
                .assertOrderedEquals("outSink", List.of("WIN:eng=35", "WIN:eng=65"));
    }

    /**
     * E2E #2: Dual sources with independent pre-processing and event-time watermarks
     * merging into a windowed INNER equi-join → post-join map → sink.
     * Multi-input merge: multiset equality across both paths.
     */
    @Test
    void testE2eDualSourceWindowedJoinToSink() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"e2e-dual-join\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<windowingStrategies>"
                        + "<strategy strategyId=\"joinWin1s\" windowFnId=\"tumbling-event-time\" duration=\"1s\"/>"
                        + "</windowingStrategies>"
                        + "<joins>"
                        + "<joinSpec joinId=\"orderPayJoin\" joinType=\"INNER\""
                        + " leftKeyExprs=\"event.orderId\" rightKeyExprs=\"event.orderId\""
                        + " windowStrategyRef=\"joinWin1s\"/>"
                        + "</joins>"
                        + "<transforms>"
                        + "<source id=\"srcOrders\" bean=\"ordersSrc\"/>"
                        + "<filter id=\"fltOrders\"><source>event.amount &gt; 0</source></filter>"
                        + "<timestampsAndWatermarks id=\"tsL\" watermarkStrategyBean=\"wmStrategy\" watermarkInterval=\"0\"/>"
                        + "<source id=\"srcPays\" bean=\"paysSrc\"/>"
                        + "<timestampsAndWatermarks id=\"tsR\" watermarkStrategyBean=\"wmStrategy\" watermarkInterval=\"0\"/>"
                        + "<join id=\"jn\" joinRef=\"orderPayJoin\"/>"
                        + "<sink id=\"out\" bean=\"joinSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"eL1\" from=\"srcOrders\" to=\"fltOrders\"/>"
                        + "<edge id=\"eL2\" from=\"fltOrders\" to=\"tsL\"/>"
                        + "<edge id=\"eL3\" from=\"tsL\" to=\"jn\" side=\"left\"/>"
                        + "<edge id=\"eR1\" from=\"srcPays\" to=\"tsR\"/>"
                        + "<edge id=\"eR2\" from=\"tsR\" to=\"jn\" side=\"right\"/>"
                        + "<edge id=\"eOut\" from=\"jn\" to=\"out\"/>"
                        + "</edges>");

        // Window [0,1000): o1 matches p1; o2 has no matching payment in [0,1000) (payment is in [1000,2000))
        // Window [1000,2000): o3 matches p3
        List<Map<String, Object>> orders = List.of(
                Map.of("orderId", "o1", "amount", 100, "ts", 100L),
                Map.of("orderId", "oBad", "amount", 0, "ts", 150L),   // filtered
                Map.of("orderId", "o2", "amount", 200, "ts", 200L),   // different window than pay o2
                Map.of("orderId", "o3", "amount", 300, "ts", 1200L));
        List<Map<String, Object>> payments = List.of(
                Map.of("orderId", "o1", "status", "PAID", "ts", 250L),
                Map.of("orderId", "o2", "status", "LATE", "ts", 1500L),
                Map.of("orderId", "o3", "status", "PAID", "ts", 1300L));

        DualPathEquivalenceHarness.create()
                .registerSource("ordersSrc", orders)
                .registerSource("paysSrc", payments)
                .registerBean("wmStrategy", () -> WatermarkStrategy.<Map<String, Object>>forMonotonousTimestamps()
                        .withTimestampAssigner((e, ts) -> ((Number) e.get("ts")).longValue()))
                .registerSink("joinSink", v -> {
                    JoinMatch<?, ?> m = (JoinMatch<?, ?>) v;
                    Map<?, ?> l = (Map<?, ?>) m.getLeft();
                    Map<?, ?> r = (Map<?, ?>) m.getRight();
                    return l.get("orderId") + ":" + l.get("amount") + ":" + r.get("status");
                })
                .run("e2e-dual-join", xml)
                .assertMultisetEquals("joinSink", List.of("o1:100:PAID", "o3:300:PAID"));
    }

    /**
     * E2E #3: Multi-branch topology combining {@code sideOutput}, {@code union},
     * {@code keyBy}, and keyed {@code process} across two independent sinks.
     */
    @Test
    void testE2eMultiBranchSideOutputUnionAndKeyedProcess() throws Exception {
        String xml = DualPathEquivalenceHarness.streamXml(
                "name=\"e2e-multi-branch\" version=\"1\" parallelism=\"1\" watermarkInterval=\"0\"",
                "<transforms>"
                        + "<source id=\"srcMain\" bean=\"mainSrc\"/>"
                        + "<source id=\"srcAux\" bean=\"auxSrc\"/>"
                        + "<sideOutput id=\"tap\" tag=\"vip\" condition=\"event.vip == true\"/>"
                        + "<map id=\"mainFmt\"><source>\"M:\" + event.user</source></map>"
                        + "<union id=\"merged\"/>"
                        + "<sink id=\"mainOut\" bean=\"mainSink\"/>"
                        + "<map id=\"vipPass\"><source>event</source></map>"
                        + "<keyBy id=\"vipKb\" keyExpr=\"event.user\"/>"
                        + "<process id=\"vipProc\" bean=\"vipCounter\"/>"
                        + "<sink id=\"vipOut\" bean=\"vipSink\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e0\" from=\"srcMain\" to=\"tap\"/>"
                        + "<edge id=\"e1\" from=\"tap\" to=\"mainFmt\"/>"
                        + "<edge id=\"e2\" from=\"mainFmt\" to=\"merged\"/>"
                        + "<edge id=\"e3\" from=\"srcAux\" to=\"merged\"/>"
                        + "<edge id=\"e4\" from=\"merged\" to=\"mainOut\"/>"
                        + "<edge id=\"e5\" from=\"tap\" to=\"vipPass\" outputTag=\"vip\"/>"
                        + "<edge id=\"e6\" from=\"vipPass\" to=\"vipKb\"/>"
                        + "<edge id=\"e7\" from=\"vipKb\" to=\"vipProc\"/>"
                        + "<edge id=\"e8\" from=\"vipProc\" to=\"vipOut\"/>"
                        + "</edges>");

        List<Map<String, Object>> mainEvents = List.of(
                Map.of("user", "u1", "vip", true),
                Map.of("user", "u2", "vip", false),
                Map.of("user", "u1", "vip", true),
                Map.of("user", "u3", "vip", true));

        DualPathEquivalenceHarness.DualPathResult result = DualPathEquivalenceHarness.create()
                .registerSource("mainSrc", mainEvents)
                .registerSource("auxSrc", List.of("AUX:x", "AUX:y"))
                .registerBean("vipCounter", VipCountProcessFn::new)
                .registerSink("mainSink")
                .registerSink("vipSink")
                .run("e2e-multi-branch", xml);

        result.assertMultisetEquals("mainSink",
                List.of("M:u1", "M:u2", "M:u1", "M:u3", "AUX:x", "AUX:y"));
        result.assertOrderedEquals("vipSink",
                List.of("vip:u1#1", "vip:u1#2", "vip:u3#1"));
    }
}
