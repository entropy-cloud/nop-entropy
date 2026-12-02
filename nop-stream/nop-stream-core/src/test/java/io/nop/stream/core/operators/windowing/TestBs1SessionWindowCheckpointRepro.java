/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators.windowing;

import io.nop.api.core.config.AppConfig;
import io.nop.commons.tuple.Tuple2;
import io.nop.core.CoreConfigs;
import io.nop.core.lang.json.JsonTool;
import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.StateSnapshotContext;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.functions.ProcessWindowFunction;
import io.nop.stream.core.common.state.backend.StateSnapshot;
import io.nop.stream.core.common.typeutils.TypeSerializer;
import io.nop.stream.core.operators.Output;
import io.nop.stream.core.streamrecord.LatencyMarker;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.streamrecord.watermark.WatermarkStatus;
import io.nop.stream.core.util.Collector;
import io.nop.stream.core.util.OutputTag;
import io.nop.stream.core.windowing.assigners.EventTimeSessionWindows;
import io.nop.stream.core.windowing.assigners.WindowAssigner;
import io.nop.stream.core.windowing.triggers.EventTimeTrigger;
import io.nop.stream.core.windowing.triggers.Trigger;
import io.nop.stream.core.windowing.windows.TimeWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BS-1 复核（audit 2026-12-02 30-blindspot §盲区1）：event-time session window 作业
 * （2 个 key，各含在途 session）执行 checkpoint（本地 JSON 状态面）→ restore。
 *
 * <p>Phase 2 修复后（元素为 @DataBean MergingWindowEntry， Tuple2 已弃用）：
 * - testDefaultGateSnapshotAndRestoreMergesCorrectly：缺省 nop.core.json.serialize-only-data-bean=true
 *   门下快照必须成功，且 JSON 往返 + restore 后合并/fire 完整（回归钉）。
 * - testGateOffJsonRoundTripRestoreKeepsMerging：关门后走真实 JSON 往返（defensiveCopy 的
 *   JSON-native 形态 → parse 回 Map → restoreState），恢复后继续合并/触发，输出必须完整。
 */
public class TestBs1SessionWindowCheckpointRepro {

    private static final long GAP = 300L;

    @AfterEach
    void resetConfig() {
        AppConfig.getConfigProvider().reset();
    }

    static final List<String> FIRED = new ArrayList<>();

    static class RecordingPwf implements ProcessWindowFunction<Integer, String, String, TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public void process(String key, TimeWindow window, Iterable<Integer> input,
                            Context context, Collector<String> out) {
            StringBuilder values = new StringBuilder();
            for (Integer value : input) {
                if (values.length() > 0)
                    values.append(',');
                values.append(value);
            }
            String line = key + "|" + window + "|[" + values + ']';
            FIRED.add(line);
            out.collect(line);
        }
    }

    static class RecOutput implements Output<StreamRecord<String>> {
        final List<String> elements = new ArrayList<>();

        @Override
        public void collect(StreamRecord<String> record) {
            elements.add(record.getValue());
        }

        @Override
        public <X> void collect(OutputTag<X> outputTag, StreamRecord<X> record) {
        }

        @Override
        public void emitWatermark(Watermark mark) {
        }

        @Override
        public void emitWatermarkStatus(WatermarkStatus watermarkStatus) {
        }

        @Override
        public void emitLatencyMarker(LatencyMarker latencyMarker) {
        }

        @Override
        public void emitBarrier(CheckpointBarrier barrier) {
        }

        @Override
        public void close() {
        }
    }

    static class SerStr implements TypeSerializer<String> {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean isImmutableType() {
            return true;
        }

        @Override
        public TypeSerializer<String> duplicate() {
            return this;
        }

        @Override
        public String createInstance() {
            return "";
        }

        @Override
        public String copy(String from) {
            return from;
        }

        @Override
        public String copy(String from, String reuse) {
            return from;
        }

        @Override
        public int getLength() {
            return -1;
        }
    }

    static class SerWin implements TypeSerializer<TimeWindow> {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean isImmutableType() {
            return true;
        }

        @Override
        public TypeSerializer<TimeWindow> duplicate() {
            return this;
        }

        @Override
        public TimeWindow createInstance() {
            return new TimeWindow(0, 0);
        }

        @Override
        public TimeWindow copy(TimeWindow from) {
            return new TimeWindow(from.getStart(), from.getEnd());
        }

        @Override
        public TimeWindow copy(TimeWindow from, TimeWindow reuse) {
            return new TimeWindow(from.getStart(), from.getEnd());
        }

        @Override
        public int getLength() {
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    private static WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> newOperator() {
        WindowOperatorBuilder<Integer, String, TimeWindow> builder = new WindowOperatorBuilder<>();
        return builder
                .windowAssigner((WindowAssigner<? super Integer, TimeWindow>)
                        EventTimeSessionWindows.withGap(GAP))
                .trigger((Trigger<? super Integer, ? super TimeWindow>) EventTimeTrigger.create())
                .allowedLateness(0L)
                .keySelector((KeySelector<Integer, String>) v -> (v < 10 ? "a" : "b"))
                .keyClass(String.class)
                .keySerializer(new SerStr())
                .windowSerializer(new SerWin())
                .process(new RecordingPwf(), Integer.class);
    }

    /** key a: 1@0,2@100 → 在途 session [0,400)；key b: 13@0,14@100 → 在途 session [0,400)。 */
    private static void feedTwoKeys(WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> op)
            throws Exception {
        op.processElement(new StreamRecord<>(1, 0));
        op.processElement(new StreamRecord<>(2, 100));
        op.processElement(new StreamRecord<>(13, 0));
        op.processElement(new StreamRecord<>(14, 100));
    }

    /**
     * BS-1 修复后的语义（原 testDefaultGateSnapshotThrowsTyped）：缺省
     * nop.core.json.serialize-only-data-bean=true 门下，merging-window-set 元素已是
     * @DataBean MergingWindowEntry，快照必须成功，且 JSON 往返恢复后合并/fire 完整。
     */
    @Test
    public void testDefaultGateSnapshotAndRestoreMergesCorrectly() throws Exception {
        FIRED.clear();
        // 缺省配置：serialize-only-data-bean 门保持开启（不 updateConfigValue）
        WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> op1 = newOperator();
        op1.setOutput((Output) new RecOutput());
        op1.open();
        OperatorSnapshotResult snap;
        try {
            feedTwoKeys(op1);
            // 默认门下快照必须成功（修复前此处 typed 抛 only-data-bean-is-serializable）
            snap = op1.snapshotState(new StateSnapshotContext(1L, System.currentTimeMillis()));
        } finally {
            op1.close();
        }
        assertNotNull(snap, "default gate: session-window checkpoint snapshotState must succeed after BS-1 fix");

        // 真实持久化面：JSON 文本往返（写盘再读回），验证 DataBean 元素不退化为 Map
        StateSnapshot keyed = (StateSnapshot) snap.getKeyedStates().get("keyed-state");
        assertNotNull(keyed, "default gate: keyed state must be present");
        String json = JsonTool.serialize(keyed.getStateData(), false);
        System.out.println("[BS1-default-gate] snapshot json (truncated): "
                + json.substring(0, Math.min(600, json.length())));
        assertTrue(json.contains("MergingWindowEntry"),
                "default gate: merging-window-set elements must persist as typed MergingWindowEntry");
        StateSnapshot restoredKeyed = new StateSnapshot(JsonTool.parseMap(json));

        OperatorSnapshotResult restored = new OperatorSnapshotResult();
        for (Map.Entry<String, Object> e : snap.getOperatorStates().entrySet()) {
            restored.putOperatorState(e.getKey(), e.getValue());
        }
        restored.putKeyedState("keyed-state", restoredKeyed);

        // kill + restore → 合并/fire 完整（默认门下完整回归钉）
        WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> op2 = newOperator();
        RecOutput output2 = new RecOutput();
        op2.setOutput((Output) output2);
        op2.restoreState(restored);
        op2.open();
        try {
            op2.setCurrentKey("a");
            op2.processElement(new StreamRecord<>(5, 300)); // 与恢复的 [0,400) 合并 → [0,600)
            op2.processWatermark(new Watermark(1000));

            System.out.println("[BS1-default-gate] fired after restore: " + FIRED);
            assertTrue(FIRED.stream().anyMatch(l -> l.startsWith("a|") && l.contains("[1,2,5]")),
                    "restored session for key a must merge with the post-restore event [1,2,5]; fired: " + FIRED);
            assertTrue(FIRED.stream().anyMatch(l -> l.startsWith("b|") && l.contains("[13,14]")),
                    "restored session for key b must fire [13,14]; fired: " + FIRED);
            assertEquals(2, output2.elements.size(),
                    "exactly one fire per key after restore; fired: " + FIRED);
        } finally {
            op2.close();
        }
    }

    @Test
    public void testGateOffJsonRoundTripRestoreKeepsMerging() throws Exception {
        FIRED.clear();
        // 关门（合法部署配置）：快照不应失败，恢复侧必须保持 TimeWindow 类型
        AppConfig.getConfigProvider().updateConfigValue(CoreConfigs.CFG_JSON_SERIALIZE_ONLY_DATA_BEAN, false);

        WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> op1 = newOperator();
        op1.setOutput((Output) new RecOutput());
        op1.open();
        OperatorSnapshotResult snap;
        try {
            feedTwoKeys(op1);
            snap = op1.snapshotState(new StateSnapshotContext(1L, System.currentTimeMillis()));
        } finally {
            op1.close();
        }
        assertNotNull(snap, "gate off: snapshot must succeed");
        StateSnapshot keyed = (StateSnapshot) snap.getKeyedStates().get("keyed-state");
        assertNotNull(keyed, "gate off: keyed state must be present");

        // 真实持久化面：JSON 文本往返（模拟 local storage 写盘再读回）
        String json = JsonTool.serialize(keyed.getStateData(), false);
        System.out.println("[BS1-gate-off] snapshot json (truncated): "
                + json.substring(0, Math.min(600, json.length())));
        Map<String, Object> reparsed = JsonTool.parseMap(json);
        StateSnapshot restoredKeyed = new StateSnapshot(reparsed);

        inspectMergingSet(restoredKeyed.getStates());

        // full snapshot restore, incl. operator states (internal-timers) — mirrors
        // the coordinator's restore so timer loss cannot masquerade as state loss
        OperatorSnapshotResult restored = new OperatorSnapshotResult();
        for (Map.Entry<String, Object> e : snap.getOperatorStates().entrySet()) {
            restored.putOperatorState(e.getKey(), e.getValue());
        }
        restored.putKeyedState("keyed-state", restoredKeyed);

        // kill + restore：restoreState 先于 open（deferred 模式）
        WindowOperator<String, Integer, Iterable<Integer>, String, TimeWindow> op2 = newOperator();
        RecOutput output2 = new RecOutput();
        op2.setOutput((Output) output2);
        op2.restoreState(restored);
        op2.open();
        try {
            // 恢复后的 merging-window-set 元素必须是 MergingWindowEntry 且字段仍是 TimeWindow，
            // 否则下一次 addWindow 的合并/映射在类型漂移的键上运行
            op2.setCurrentKey("a");
            op2.processElement(new StreamRecord<>(5, 300)); // 与恢复的 [0,400) 合并 → [0,600)
            op2.processWatermark(new Watermark(1000));

            System.out.println("[BS1-gate-off] fired after restore: " + FIRED);
            // key a 必须带着恢复前的事件合并触发一次：[1,2,5]
            assertTrue(FIRED.stream().anyMatch(l -> l.startsWith("a|") && l.contains("[1,2,5]")),
                    "restored session for key a must merge with the post-restore event [1,2,5]; fired: " + FIRED);
            // key b 的恢复 session 必须原样触发：[13,14]
            assertTrue(FIRED.stream().anyMatch(l -> l.startsWith("b|") && l.contains("[13,14]")),
                    "restored session for key b must fire [13,14]; fired: " + FIRED);
            assertEquals(2, output2.elements.size(),
                    "exactly one fire per key after restore; fired: " + FIRED);
        } finally {
            op2.close();
        }
        AppConfig.getConfigProvider().reset();
    }

    // keep imports used by diagnostic output (linked-hash-map shape inspection helper)
    @SuppressWarnings("unused")
    private static void inspectMergingSet(Map<String, Object> states) {
        Object set = states.get("merging-window-set");
        System.out.println("[BS1] merging-window-set entry class: "
                + (set == null ? "null" : set.getClass().getName()));
        if (set instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) set).entrySet()) {
                System.out.println("[BS1]   entry key=" + e.getKey() + " value=" + e.getValue());
                if (e.getValue() instanceof Map) {
                    Object listValue = ((Map<?, ?>) e.getValue()).get("listValue");
                    if (listValue instanceof List) {
                        for (Object elem : (List<?>) listValue) {
                            System.out.println("[BS1]     element=" + elem + " class="
                                    + (elem == null ? "null" : elem.getClass().getName())
                                    + " isTuple2=" + (elem instanceof Tuple2));
                            if (elem instanceof Tuple2) {
                                Object f0 = ((Tuple2<?, ?>) elem).f0;
                                System.out.println("[BS1]       f0=" + f0 + " class="
                                        + (f0 == null ? "null" : f0.getClass().getName())
                                        + " isTimeWindow=" + (f0 instanceof TimeWindow)
                                        + " isMap=" + (f0 instanceof LinkedHashMap));
                            }
                        }
                    }
                }
            }
        }
    }
}
