/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.execution.task;

import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.operators.AbstractStreamOperator;
import io.nop.stream.core.operators.Input;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.operators.SourceReaderOperator;
import io.nop.stream.core.source.Boundedness;
import io.nop.stream.core.source.SimpleSourceSplit;
import io.nop.stream.core.source.Source;
import io.nop.stream.core.source.SourceReader;
import io.nop.stream.core.source.SourceReaderContext;
import io.nop.stream.core.source.SplitEnumerator;
import io.nop.stream.core.source.SplitEnumeratorContext;
import io.nop.stream.core.source.SimpleVersionedSerializer;
import io.nop.stream.core.source.coordinator.SourceCoordinatorRegistry;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2026-12-02 Phase 1 pins:
 *
 * <ul>
 *   <li><b>REG-8</b>: a source head with NO wired output still RUNS
 *       (adjudicated: "继续无条件 run" over typed fail-fast — a headless
 *       source-only vertex is a legitimate topology, and fail-fast would break
 *       it). The run, EOS and finish semantics execute and the boundary is
 *       declared (discarding output + WARN log); the pre-fix
 *       {@code getOutput() != null} gate silently skipped all of it.</li>
 *   <li><b>2597-AR-7(i)</b>: a bounded FLIP-27 {@link SourceReaderOperator}
 *       head driven through {@code StreamTaskInvokable.invokeSource()} emits
 *       MAX_WATERMARK at EOS so the tail operator sees the terminal watermark
 *       (pre-2597-fix the reader path never emitted it and tail windows were
 *       silently dropped).</li>
 * </ul>
 */
class TestSourceHeadNullOutputAndReaderEos {

    @AfterEach
    void tearDown() {
        SourceCoordinatorRegistry.clearForTest();
    }

    // ------------------------------------------------------------------
    // REG-8: null-output source head still runs (declared discard, no silent skip)
    // ------------------------------------------------------------------

    /**
     * A chain element that is deliberately NOT {@link AbstractStreamOperator}
     * and NOT an {@link Input}, so the task wiring never wires any output onto
     * the head — the exact mis-wiring the old gate silently skipped.
     */
    static class NonWirableTail implements io.nop.stream.core.operators.StreamOperator<String> {
        @Override
        public void open() throws Exception {
        }

        @Override
        public void finish() throws Exception {
        }

        @Override
        public void close() throws Exception {
        }

        @Override
        public void setCurrentKey(Object key) {
        }

        @Override
        public Object getCurrentKey() {
            return null;
        }

        @Override
        public void notifyCheckpointComplete(long checkpointId) {
        }

        @Override
        public void prepareSnapshotPreBarrier(long checkpointId) {
        }

        @Override
        public void setKeyContextElement1(StreamRecord<?> record) {
        }

        @Override
        public void setKeyContextElement2(StreamRecord<?> record) {
        }
    }

    @Test
    void sourceRoleNullOutputHeadStillRunsTheSource() throws Exception {
        CountingReader reader = new CountingReader();
        SourceReaderOperator<String> head =
                new SourceReaderOperator<>(new ReaderBoundSource(reader), 0);
        OperatorChain chain = new OperatorChain(new ArrayList<>(List.of(head, new NonWirableTail())));
        StreamTaskInvokable invokable = new StreamTaskInvokable(
                chain, new io.nop.stream.core.execution.RecordWriter<>(new io.nop.stream.core.execution.ResultPartition()),
                null); // SOURCE role: writer set, no gate

        assertEquals(StreamTaskInvokable.TaskRole.SOURCE, invokable.getRole());
        invokable.invoke();

        assertTrue(reader.polled >= 1,
                "REG-8: a null-output source head must still RUN its source "
                        + "(pre-fix: the getOutput()!=null gate silently skipped the whole run), "
                        + "polled=" + reader.polled);
        assertTrue(reader.closed, "the run must reach a normal terminal close");
    }

    @Test
    void selfContainedRoleNullOutputHeadStillRunsTheSource() throws Exception {
        CountingReader reader = new CountingReader();
        SourceReaderOperator<String> head =
                new SourceReaderOperator<>(new ReaderBoundSource(reader), 0);
        OperatorChain chain = new OperatorChain(new ArrayList<>(List.of(head))); // head-only: no wiring
        StreamTaskInvokable invokable = new StreamTaskInvokable(chain); // SELF_CONTAINED role

        assertEquals(StreamTaskInvokable.TaskRole.SELF_CONTAINED, invokable.getRole());
        invokable.invoke();

        assertTrue(reader.polled >= 1,
                "REG-8: a null-output source head must still RUN its source (no silent skip), "
                        + "polled=" + reader.polled);
    }

    // ------------------------------------------------------------------
    // 2597-AR-7(i): bounded FLIP-27 reader head emits MAX_WATERMARK at EOS
    // ------------------------------------------------------------------

    @Test
    void readerHeadTaskEmitsMaxWatermarkAtEos() throws Exception {
        SourceReaderOperator<String> head = new SourceReaderOperator<>(new OneRecordBoundedSource(), 0);
        RecordingSink sink = new RecordingSink();
        OperatorChain chain = new OperatorChain(new ArrayList<>(List.of(head, sink)));
        StreamTaskInvokable invokable = new StreamTaskInvokable(chain); // SELF_CONTAINED role

        invokable.invoke();

        assertEquals(List.of("only"), sink.received,
                "the reader's record reached the tail through the unified head dispatch");
        assertTrue(sink.sawMaxWatermark.get(),
                "2597-AR-7(i): a bounded FLIP-27 reader head must emit MAX_WATERMARK at EOS "
                        + "(pre-fix: never emitted, tail event-time windows silently dropped)");
    }

    // ------------------------------------------------------------------
    // stubs
    // ------------------------------------------------------------------

    static class RecordingSink extends AbstractStreamOperator<String>
            implements OneInputStreamOperator<String, String>, Input<String> {
        private static final long serialVersionUID = 1L;

        final List<String> received = new ArrayList<>();
        final AtomicBoolean sawMaxWatermark = new AtomicBoolean(false);

        @Override
        public void processElement(StreamRecord<String> element) {
            received.add(element.getValue());
        }

        @Override
        public void processWatermark(Watermark mark) {
            if (mark.getTimestamp() == Long.MAX_VALUE) {
                sawMaxWatermark.set(true);
            }
            if (getOutput() != null) {
                getOutput().emitWatermark(mark);
            }
        }
    }

    /** Reader instance injected into the descriptor so the test can observe the run. */
    static class ReaderBoundSource implements Source<String, SimpleSourceSplit, Void> {
        private static final long serialVersionUID = 1L;
        final CountingReader reader;

        ReaderBoundSource(CountingReader reader) {
            this.reader = reader;
        }

        @Override
        public SplitEnumerator<SimpleSourceSplit, Void> createEnumerator() {
            return new NoOpEnumerator();
        }

        @Override
        public SplitEnumerator<SimpleSourceSplit, Void> restoreEnumerator(Void state) {
            return new NoOpEnumerator();
        }

        @Override
        public SourceReader<String, SimpleSourceSplit> createReader(SourceReaderContext ctx) {
            return reader;
        }

        @Override
        public SimpleVersionedSerializer<Void> getEnumeratorStateSerializer() {
            throw new UnsupportedOperationException("Void enumerator state needs no serializer");
        }

        @Override
        public SimpleVersionedSerializer<SimpleSourceSplit> getSplitSerializer() {
            throw new UnsupportedOperationException("not exercised by this test");
        }

        @Override
        public Boundedness getBoundedness() {
            return Boundedness.BOUNDED;
        }
    }

    /** Counting bounded reader: one record, then finished. */
    static class CountingReader implements SourceReader<String, SimpleSourceSplit> {
        int polled;
        volatile boolean closed;

        @Override
        public void start() {
        }

        @Override
        public void addSplits(List<SimpleSourceSplit> splits) {
        }

        @Override
        public Optional<String> pollNext() {
            if (polled < 1) {
                polled++;
                return Optional.of("only");
            }
            return Optional.empty();
        }

        @Override
        public List<SimpleSourceSplit> snapshotState(long checkpointId) {
            return new ArrayList<>();
        }

        @Override
        public void restoreState(List<SimpleSourceSplit> restored) {
        }

        @Override
        public boolean isFinished() {
            return polled >= 1;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** Bounded FLIP-27 source: one record, then finished. */
    static class OneRecordBoundedSource implements Source<String, SimpleSourceSplit, Void> {
        private static final long serialVersionUID = 1L;

        @Override
        public SplitEnumerator<SimpleSourceSplit, Void> createEnumerator() {
            return new NoOpEnumerator();
        }

        @Override
        public SplitEnumerator<SimpleSourceSplit, Void> restoreEnumerator(Void state) {
            return new NoOpEnumerator();
        }

        @Override
        public SourceReader<String, SimpleSourceSplit> createReader(SourceReaderContext ctx) {
            return new OneRecordReader();
        }

        @Override
        public SimpleVersionedSerializer<Void> getEnumeratorStateSerializer() {
            throw new UnsupportedOperationException("Void enumerator state needs no serializer");
        }

        @Override
        public SimpleVersionedSerializer<SimpleSourceSplit> getSplitSerializer() {
            throw new UnsupportedOperationException("not exercised by this test");
        }

        @Override
        public Boundedness getBoundedness() {
            return Boundedness.BOUNDED;
        }
    }

    static class OneRecordReader implements SourceReader<String, SimpleSourceSplit> {
        int polled;

        @Override
        public void start() {
        }

        @Override
        public void addSplits(List<SimpleSourceSplit> splits) {
        }

        @Override
        public Optional<String> pollNext() {
            if (polled < 1) {
                polled++;
                return Optional.of("only");
            }
            return Optional.empty();
        }

        @Override
        public List<SimpleSourceSplit> snapshotState(long checkpointId) {
            return new ArrayList<>();
        }

        @Override
        public void restoreState(List<SimpleSourceSplit> restored) {
        }

        @Override
        public boolean isFinished() {
            return polled >= 1;
        }

        @Override
        public void close() {
        }
    }

    static class NoOpEnumerator implements SplitEnumerator<SimpleSourceSplit, Void> {
        @Override
        public void start(SplitEnumeratorContext<SimpleSourceSplit> context) {
        }

        @Override
        public void addReader(int subtaskIndex) {
        }

        @Override
        public void handleSplitRequest(int subtaskIndex, Optional<Throwable> reason) {
        }

        @Override
        public void restoreState(Void state) {
        }

        @Override
        public Void snapshotState(long checkpointId) {
            return null;
        }

        @Override
        public void close() {
        }
    }
}
