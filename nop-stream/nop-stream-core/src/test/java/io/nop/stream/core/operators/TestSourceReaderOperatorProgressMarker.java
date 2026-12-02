/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators;

import io.nop.stream.core.source.SimpleSourceSplit;
import io.nop.stream.core.source.Source;
import io.nop.stream.core.source.SourceReader;
import io.nop.stream.core.source.SourceReaderContext;
import io.nop.stream.core.source.SplitEnumerator;
import io.nop.stream.core.source.SplitEnumeratorContext;
import io.nop.stream.core.source.Boundedness;
import io.nop.stream.core.source.SimpleVersionedSerializer;
import io.nop.stream.core.test.TestOutput;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-2 regression pin (plan 2026-12-02 Phase 1): the progress marker wired on a
 * {@link SourceReaderOperator} via {@code setProgressMarker} must actually be
 * CONSUMED — invoked once per emitted record in {@link SourceReaderOperator#run()}.
 *
 * <p>Pre-fix the field was write-only (set by StreamTaskInvokable's unified
 * SourceHeadOperator wiring, never invoked by the run loop), so a FLIP-27
 * source emitting records looked idle on the liveness channel — a fake
 * "closed" liveness signal for a healthy source.
 */
class TestSourceReaderOperatorProgressMarker {

    @Test
    void runLoopInvokesProgressMarkerPerEmittedRecord() throws Exception {
        SourceReaderOperator<String> operator =
                new SourceReaderOperator<>(new TwoRecordBoundedSource(), 0);
        TestOutput<String> output = new TestOutput<>();
        operator.setOutput(output);

        AtomicInteger progressMarks = new AtomicInteger();
        operator.setProgressMarker(progressMarks::incrementAndGet);

        // inject the live reader directly (bypassing open() so the test stays
        // independent of the coordinator registry)
        setReader(operator, new TwoRecordReader());

        operator.run();

        assertEquals(2, output.getRecords().size(), "both records are emitted");
        assertTrue(progressMarks.get() >= 2,
                "AR-2: the wired progress marker must be consumed per emitted record "
                        + "(pre-fix: marker was write-only, count stayed 0), got "
                        + progressMarks.get());
    }

    private static void setReader(SourceReaderOperator<?> operator,
                                  SourceReader<String, SimpleSourceSplit> reader) throws Exception {
        Field f = SourceReaderOperator.class.getDeclaredField("reader");
        f.setAccessible(true);
        f.set(operator, reader);
    }

    /** Bounded reader: emits two records, then reports finished. */
    static class TwoRecordReader implements SourceReader<String, SimpleSourceSplit> {
        int polled;

        @Override
        public void start() {
        }

        @Override
        public void addSplits(List<SimpleSourceSplit> splits) {
        }

        @Override
        public Optional<String> pollNext() {
            if (polled < 2) {
                polled++;
                return Optional.of("r" + polled);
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
            return polled >= 2;
        }

        @Override
        public void close() {
        }
    }

    /** Minimal FLIP-27 Source descriptor (contract-complete, no coordinator needed). */
    static class TwoRecordBoundedSource implements Source<String, SimpleSourceSplit, Void> {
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
            return new TwoRecordReader();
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
