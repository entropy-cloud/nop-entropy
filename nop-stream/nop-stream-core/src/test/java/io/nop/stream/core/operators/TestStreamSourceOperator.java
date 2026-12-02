package io.nop.stream.core.operators;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.common.functions.source.CheckpointedSourceFunction;
import io.nop.stream.core.common.functions.source.ReplayableSourceFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.streamrecord.LatencyMarker;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.testsupport.TestAwait;
import io.nop.stream.core.util.OutputTag;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestStreamSourceOperator {

    private static Output<StreamRecord<String>> nopOutput() {
        return new Output<>() {
            @Override public void collect(StreamRecord<String> record) {}
            @Override public void close() {}
            @Override public void emitWatermark(io.nop.stream.core.streamrecord.watermark.Watermark watermark) {}
            @Override public void emitWatermarkStatus(io.nop.stream.core.streamrecord.watermark.WatermarkStatus status) {}
            @Override public <X> void collect(OutputTag<X> outputTag, StreamRecord<X> record) {}
            @Override public void emitLatencyMarker(LatencyMarker latencyMarker) {}
            @Override public void emitBarrier(CheckpointBarrier barrier) {}
        };
    }

    @Test
    void testCloseCancelsSourceFunction() throws Exception {
        AtomicBoolean cancelCalled = new AtomicBoolean(false);
        SourceFunction<String> source = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) {
            }

            @Override
            public void cancel() {
                cancelCalled.set(true);
            }
        };

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(source);
        operator.close();
        assertTrue(cancelCalled.get(), "close() should call sourceFunction.cancel()");
    }

    @Test
    void testCloseCancelsSourceFunctionEvenWhenCancelThrows() throws Exception {
        AtomicInteger closeCallCount = new AtomicInteger(0);
        SourceFunction<String> source = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) {
            }

            @Override
            public void cancel() {
                closeCallCount.incrementAndGet();
                throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_UNSUPPORTED);
            }
        };

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(source);
        assertDoesNotThrow(() -> operator.close());
        assertEquals(1, closeCallCount.get(), "cancel() should have been called once");
    }

    @Test
    void testSourceFunctionCancelCancelsRunningSource() throws Exception {
        CountDownLatch runStarted = new CountDownLatch(1);
        // 显式跨线程交接：source 阻塞等待 cancel()，不再轮询 sleep。
        CountDownLatch cancelRequested = new CountDownLatch(1);

        SourceFunction<String> source = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) throws Exception {
                runStarted.countDown();
                cancelRequested.await();
            }

            @Override
            public void cancel() {
                cancelRequested.countDown();
            }
        };

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(source);
        operator.setOutput(nopOutput());

        Thread runner = new Thread(() -> {
            try {
                operator.run();
            } catch (Exception e) {
                // expected
            }
        });
        runner.start();
        assertTrue(runStarted.await(2, TimeUnit.SECONDS));
        operator.close();
        runner.join(3000);
        assertFalse(runner.isAlive(), "Source thread should exit after close() calls cancel()");
    }

    @Test
    void testBarrierInjectedDuringSourceRun() throws Exception {
        List<Object> emitted = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch ready = new CountDownLatch(1);
        // 确定性交接：主线程 offerBarrier 完成后再放行 source 的下一次 collect，
        // 保证 trigger mail 已在 mailbox 中、collect 点必然 drain 并发射。
        CountDownLatch barrierRequested = new CountDownLatch(1);

        SourceFunction<String> source = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) throws Exception {
                ctx.collect("element-1");
                ready.countDown();
                barrierRequested.await(2, TimeUnit.SECONDS);
                ctx.collect("element-after-barrier");
            }

            @Override
            public void cancel() {
                barrierRequested.countDown();
            }
        };

        Output<StreamRecord<String>> output = new Output<>() {
            @Override public void collect(StreamRecord<String> record) { emitted.add(record.getValue()); }
            @Override public void close() {}
            @Override public void emitWatermark(io.nop.stream.core.streamrecord.watermark.Watermark watermark) {}
            @Override public void emitWatermarkStatus(io.nop.stream.core.streamrecord.watermark.WatermarkStatus status) {}
            @Override public <X> void collect(OutputTag<X> outputTag, StreamRecord<X> record) {}
            @Override public void emitLatencyMarker(LatencyMarker latencyMarker) {}
            @Override public void emitBarrier(CheckpointBarrier barrier) { emitted.add("barrier-" + barrier.getId()); }
        };

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(source);
        operator.setOutput(output);
        // Wire a mailbox executor so offerBarrier delivers a trigger-checkpoint mail that
        // is drained at the SourceContext.collect() emission point on the source thread.
        operator.setMailboxExecutor(new io.nop.stream.core.execution.MailboxExecutor());

        Thread runner = new Thread(() -> {
            try { operator.run(); } catch (Exception e) { /* expected */ }
        });
        runner.start();
        assertTrue(ready.await(2, TimeUnit.SECONDS));

        CheckpointBarrier barrier = new CheckpointBarrier(1L, System.currentTimeMillis(), CheckpointType.CHECKPOINT);
        assertTrue(operator.offerBarrier(barrier));
        barrierRequested.countDown();

        // 条件等待（确定性事实：trigger mail 已在 collect 点 drain 并发射 barrier），
        // 超时仅作挂死保护——不再用固定 sleep 观察窗。
        TestAwait.until("barrier-1 emitted on the next collect", () -> emitted.contains("barrier-1"));
        assertTrue(emitted.contains("barrier-1"), "Barrier should have been emitted on next collect");

        operator.close();
        runner.join(3000);
    }

    @Test
    void testBarrierOfferedAfterSourceFinishes() throws Exception {
        List<String> emitted = new ArrayList<>();

        SourceFunction<String> source = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) {
                ctx.collect("done");
            }

            @Override
            public void cancel() {}
        };

        Output<StreamRecord<String>> output = new Output<>() {
            @Override public void collect(StreamRecord<String> record) { emitted.add(record.getValue()); }
            @Override public void close() {}
            @Override public void emitWatermark(io.nop.stream.core.streamrecord.watermark.Watermark watermark) {}
            @Override public void emitWatermarkStatus(io.nop.stream.core.streamrecord.watermark.WatermarkStatus status) {}
            @Override public <X> void collect(OutputTag<X> outputTag, StreamRecord<X> record) {}
            @Override public void emitLatencyMarker(LatencyMarker latencyMarker) {}
            @Override public void emitBarrier(CheckpointBarrier barrier) { emitted.add("barrier-" + barrier.getId()); }
        };

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(source);
        operator.setOutput(output);
        operator.run();

        // After run() the source is finished; offerBarrier takes the finished-source
        // exception path and directly injects on the caller (injector) thread.
        CheckpointBarrier barrier = new CheckpointBarrier(42L, System.currentTimeMillis(), CheckpointType.SAVEPOINT);
        assertTrue(operator.offerBarrier(barrier), "Barrier should be accepted after source finished");
        assertTrue(emitted.contains("barrier-42"), "Barrier should have been directly injected");

        operator.close();
    }

    @Test
    void testOffsetSnapshotAndRestore() throws Exception {
        AtomicLong currentOffset = new AtomicLong(0);
        AtomicLong restoredOffset = new AtomicLong(-1);

        ReplayableSourceFunction<String> source = new ReplayableSourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override public void run(SourceContext<String> ctx) { currentOffset.incrementAndGet(); }
            @Override public void cancel() {}
            @Override public long getCurrentOffset() { return currentOffset.get(); }
            @Override public void seek(long offset) { restoredOffset.set(offset); }
        };

        currentOffset.set(42);

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(source);
        operator.setOutput(nopOutput());

        io.nop.stream.core.checkpoint.StateSnapshotContext ctx =
                new io.nop.stream.core.checkpoint.StateSnapshotContext(1L, System.currentTimeMillis());
        OperatorSnapshotResult snapshot = operator.snapshotState(ctx);

        assertEquals(42L, snapshot.getOperatorState(StreamSourceOperator.SOURCE_OFFSET_KEY),
                "Snapshot should contain current offset");

        StreamSourceOperator<String> restored = new StreamSourceOperator<>(source);
        restored.setOutput(nopOutput());
        restored.restoreState(snapshot);

        assertEquals(42L, restoredOffset.get(), "seek() should have been called with snapshot offset");

        operator.close();
    }

    @Test
    void testCloseReleasesAutoCloseableSourceFunction() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);

        class CloseableSource implements SourceFunction<String>, AutoCloseable {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) {
            }

            @Override
            public void cancel() {
                cancelled.set(true);
            }

            @Override
            public void close() {
                closed.set(true);
            }
        }

        StreamSourceOperator<String> operator = new StreamSourceOperator<>(new CloseableSource());
        operator.close();

        assertTrue(cancelled.get(), "sourceFunction.cancel() must run on close");
        assertTrue(closed.get(), "BS-6: AutoCloseable sourceFunction.close() must run on operator close");
    }
}
