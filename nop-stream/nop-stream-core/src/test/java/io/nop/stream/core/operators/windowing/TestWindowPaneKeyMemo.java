package io.nop.stream.core.operators.windowing;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.operators.HeapInternalTimerService;
import io.nop.stream.core.operators.Output;
import io.nop.stream.core.streamrecord.LatencyMarker;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.streamrecord.watermark.WatermarkStatus;
import io.nop.stream.core.util.OutputTag;
import io.nop.stream.core.windowing.AccumulationMode;
import io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows;
import io.nop.stream.core.windowing.triggers.EventTimeTrigger;
import io.nop.stream.core.windowing.windows.TimeWindow;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2601 Phase 2 (C9-009): the paneKey single-slot memo must be invisible to
 * behavior — records alternating across keys and windows produce exactly the
 * same registry contents, firing, and cleanup as without the memo. A stale or
 * wrongly-reused memo entry would route a record's registry probe to a foreign
 * pane key (skipped OPEN, wrong pane, missing fire), which this test makes
 * observable.
 */
class TestWindowPaneKeyMemo {

    private static final long WINDOW_SIZE = 100L;

    static class RecordingOutput implements Output<StreamRecord<String>> {
        final List<String> main = new ArrayList<>();

        @Override
        public void collect(StreamRecord<String> record) {
            main.add(record.getValue());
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

    @SuppressWarnings("unchecked")
    private WindowOperator<String, Integer, Object, String, TimeWindow> newOperator(RecordingOutput out) {
        WindowOperator<String, Integer, Object, String, TimeWindow> op = new WindowOperator<>(
                TumblingEventTimeWindows.of(WINDOW_SIZE),
                new WindowingTestSupport.SimpleTimeWindowSerializer(),
                (KeySelector<Integer, String>) v -> v % 2 == 0 ? "even" : "odd",
                new WindowingTestSupport.SimpleStringSerializer(),
                String.class,
                new WindowingTestSupport.ToStringWindowFunction<>(),
                EventTimeTrigger.create(),
                0L,
                null,
                Object.class,
                null,
                null,
                null,
                AccumulationMode.ACCUMULATING,
                0L,
                false,
                null);
        op.setOutput((Output) out);
        return op;
    }

    @Test
    void interleavedKeysAndWindows_keepRegistryAndFirePerPane() throws Exception {
        RecordingOutput out = new RecordingOutput();
        WindowOperator<String, Integer, Object, String, TimeWindow> op = newOperator(out);
        op.open();

        // Alternate keys AND windows each record — every record switches the
        // memo slot, exercising the rebuild path (never a memo hit).
        op.processElement(new StreamRecord<>(2, 10));  // even, [0,100)
        op.processElement(new StreamRecord<>(3, 20));  // odd,  [0,100)
        op.processElement(new StreamRecord<>(4, 110)); // even, [100,200)
        op.processElement(new StreamRecord<>(5, 130)); // odd,  [100,200)
        op.processElement(new StreamRecord<>(6, 15));  // even, [0,100) again

        Set<String> panes = op.activeWindowsForTest().keySet();
        assertEquals(4, panes.size(), "two keys x two windows = four distinct panes");

        // fire the first windows: each key's [0,100) pane fires with its OWN key's
        // data (ACCUMULATING mode emits the pane's accumulated result — the even
        // pane holds records 2 and 6, the odd pane record 3; the [100,200) panes
        // must not fire at watermark 100)
        ((HeapInternalTimerService<String, TimeWindow>) op.internalTimerService)
                .advanceWatermark(100);
        assertEquals(2, out.main.size(), "both [0,100) panes fire, later windows do not");
        // per-key separation: even pane fires 6 (its accumulated result from records
        // 2+6), odd pane fires 3 — a stale memo routing a probe to a foreign pane
        // would misassign records and show up here as a wrong or missing value
        assertEquals(new java.util.HashSet<>(java.util.List.of("3", "6")),
                new java.util.HashSet<>(out.main));
        String combined = String.join("|", out.main);
        assertTrue(!combined.contains("4") && !combined.contains("5"),
                "later windows ([100,200)) must NOT fire at watermark 100, got: " + combined);

        // cleanup retires every fired pane; nothing may survive past watermark 300
        ((HeapInternalTimerService<String, TimeWindow>) op.internalTimerService)
                .advanceWatermark(300);
        assertTrue(op.activeWindowsForTest().isEmpty(),
                "all panes cleaned up after watermark 300 (memo must not resurrect panes)");
        op.close();
    }
}
