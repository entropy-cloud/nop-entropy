/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.execution;

import io.nop.stream.core.checkpoint.ChannelState;
import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.InputChannel;
import io.nop.stream.core.execution.InputGate;
import io.nop.stream.core.execution.ResultPartition;
import io.nop.stream.core.execution.flow.EdgeConfig;
import io.nop.stream.core.execution.flow.FlowControlPolicy;
import io.nop.stream.core.execution.materialization.InMemoryMaterializationPoint;
import io.nop.stream.core.execution.task.StreamTaskInvokable;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.task.SubtaskTask;
import io.nop.stream.core.execution.task.TaskExecutor;
import io.nop.stream.core.jobgraph.JobEdge;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.jobgraph.ResultPartitionType;
import io.nop.stream.core.operators.StreamSinkOperator;
import io.nop.stream.core.operators.StreamSourceOperator;
import io.nop.stream.core.streamrecord.StreamElement;
import io.nop.stream.core.streamrecord.StreamRecord;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_BARRIER_ALIGNMENT_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BS-4 regression tests: verifies that {@link SupervisionLoop} region restart
 * preserves the initial {@link InputGate} configuration — {@link EdgeConfig},
 * {@link InputGate.AlignmentMode}, {@code barrierAlignmentTimeout},
 * {@code unalignedCheckpointEnabled}, and {@code unalignedThreshold} — instead
 * of silently downgrading rebuilt consumer gates to {@code (null, AT_LEAST_ONCE)}.
 */
class TestSupervisionLoopInputGateConfigFidelity {

    private static Object readField(InputGate gate, String fieldName) throws Exception {
        Field f = InputGate.class.getDeclaredField(fieldName);
        f.setAccessible(true);
        return f.get(gate);
    }

    /**
     * End-to-end through {@link GraphExecutionPlan#build} and
     * {@link SupervisionLoop#run}: a 2-subtask source feeds a 1-subtask sink
     * across a materialized edge carrying a custom {@link EdgeConfig}, built
     * with {@code STRICT_EXACTLY_ONCE}, custom {@code barrierAlignmentTimeout},
     * and custom {@code unalignedCheckpointEnabled}/{@code unalignedThreshold}.
     * The sink fails once on first consume, triggering a consumer-region
     * restart. The rebuilt {@link InputGate} installed on the restarted task
     * must preserve all five configuration properties of the initial gate.
     */
    @Test
    void regionRestartPreservesInputGateConfigFromInitialDeployment() throws Exception {
        List<String> sinkResults = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean failedOnce = new AtomicBoolean(false);

        SourceFunction<String> sourceFn = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) throws Exception {
                ctx.collect("r1");
                ctx.collect("r2");
            }

            @Override
            public void cancel() {
            }
        };

        SinkFunction<String> sinkFn = new SinkFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void consume(String value) {
                if (!failedOnce.getAndSet(true)) {
                    throw new StreamException("Injected first-consume failure (BS-4 fidelity)");
                }
                sinkResults.add(value);
            }
        };

        OperatorChain sourceChain = new OperatorChain(Collections.singletonList(new StreamSourceOperator<>(sourceFn)));
        OperatorChain sinkChain = new OperatorChain(Collections.singletonList(new StreamSinkOperator<>(sinkFn)));

        JobVertex sourceVertex = new JobVertex("bs4-src", "Source", 2,
                Collections.singletonList(sourceChain), new StreamTaskInvokable(sourceChain));
        JobVertex sinkVertex = new JobVertex("bs4-sink", "Sink", 1,
                Collections.singletonList(sinkChain), new StreamTaskInvokable(sinkChain));

        JobGraph jobGraph = new JobGraph("test-bs4-fidelity");
        jobGraph.addVertex(sourceVertex);
        jobGraph.addVertex(sinkVertex);

        EdgeConfig customEdgeConfig = new EdgeConfig(FlowControlPolicy.BLOCKING_QUEUE, 512, 256, 2048);
        JobEdge edge = new JobEdge("bs4-src", "bs4-sink", ResultPartitionType.PIPELINED);
        edge.setMaterializationEnabled(true);
        edge.setEdgeConfig(customEdgeConfig);
        jobGraph.addEdge(edge);

        long customAlignmentTimeout = 7777L;
        long customUnalignedThreshold = 444L;
        GraphExecutionPlan execPlan = GraphExecutionPlan.build(
                jobGraph, null, true, customAlignmentTimeout, true, customUnalignedThreshold);

        Map<String, SubtaskTask> tasks = new LinkedHashMap<>();
        for (String vertexId : execPlan.getSortedVertexIds()) {
            JobVertex vertex = execPlan.getExecutionVertices().get(vertexId);
            for (Subtask subtask : execPlan.getSubtasks(vertexId)) {
                String taskKey = vertexId + "-" + subtask.getTaskIndex();
                OperatorChain chain = subtask.getInvokable().getOperatorChain();
                tasks.put(taskKey, new SubtaskTask(subtask, vertex, Collections.singletonList(chain)));
            }
        }

        InputGate initialGate = tasks.get("bs4-sink-0").getSubtask().getInvokable().getInputGate();
        assertNotNull(initialGate);
        assertEquals(2, initialGate.getNumberOfChannels());
        assertSame(customEdgeConfig, readField(initialGate, "edgeConfig"));
        assertEquals(true, readField(initialGate, "barrierAlignment"));
        assertEquals(customAlignmentTimeout, readField(initialGate, "barrierAlignmentTimeout"));
        assertTrue(initialGate.isUnalignedCheckpointEnabled());
        assertEquals(customUnalignedThreshold, initialGate.getUnalignedThreshold());

        TaskExecutor executor = new TaskExecutor();
        try {
            SupervisionLoop.run(execPlan, tasks, executor, jobGraph, null, null,
                    SupervisionLoop.DEFAULT_MAX_RESTARTS_PER_REGION,
                    SupervisionLoop.DEFAULT_POLL_INTERVAL_MS);
        } finally {
            executor.shutdownNow();
            execPlan.closeBufferPool();
        }

        assertEquals(4, sinkResults.size(), "All 4 records from 2 source subtasks must be processed");
        SubtaskTask rebuiltTask = tasks.get("bs4-sink-0");
        assertEquals(SubtaskTask.State.COMPLETED, rebuiltTask.getState());

        InputGate rebuiltGate = rebuiltTask.getSubtask().getInvokable().getInputGate();
        assertNotNull(rebuiltGate);
        assertNotSame(initialGate, rebuiltGate, "Region restart must build a fresh InputGate");
        assertSame(customEdgeConfig, readField(rebuiltGate, "edgeConfig"),
                "Rebuilt InputGate must preserve original EdgeConfig");
        assertEquals(true, readField(rebuiltGate, "barrierAlignment"),
                "Rebuilt InputGate must preserve STRICT_EXACTLY_ONCE barrier alignment");
        assertEquals(customAlignmentTimeout, readField(rebuiltGate, "barrierAlignmentTimeout"),
                "Rebuilt InputGate must preserve original barrierAlignmentTimeout");
        assertTrue(rebuiltGate.isUnalignedCheckpointEnabled(),
                "Rebuilt InputGate must preserve unalignedCheckpointEnabled");
        assertEquals(customUnalignedThreshold, rebuiltGate.getUnalignedThreshold(),
                "Rebuilt InputGate must preserve unalignedThreshold");
    }

    /**
     * Behavioral proof for {@code STRICT_EXACTLY_ONCE} barrier alignment after
     * {@link SupervisionLoop#rebuildConsumerInputGateWithReplay}: channel 0
     * delivers barrier 10 followed by a post-barrier record while channel 1
     * still has a pre-barrier record ahead of its barrier 10.
     *
     * <p>With alignment preserved, channel 0 is blocked upon receiving barrier 10
     * so channel 1's pre-barrier record is delivered FIRST, then aligned
     * barrier 10 is emitted only after channel 1 delivers it, and channel 0's
     * post-barrier record arrives LAST. Under the pre-fix hardcoded
     * {@code AT_LEAST_ONCE}, barrier 10 is emitted immediately on first receipt
     * before channel 1's pre-barrier record.
     */
    @Test
    void rebuiltGatePreservesStrictExactlyOnceBarrierAlignmentBehavior() throws Exception {
        ResultPartition p0 = new ResultPartition(16);
        ResultPartition p1 = new ResultPartition(16);
        p0.setMaterializationPoint(new InMemoryMaterializationPoint("bs4-p0"));
        p1.setMaterializationPoint(new InMemoryMaterializationPoint("bs4-p1"));

        EdgeConfig customEdgeConfig = new EdgeConfig(FlowControlPolicy.BLOCKING_QUEUE, 256, 128, 1024);
        InputGate oldGate = new InputGate(
                Arrays.asList(new InputChannel(p0), new InputChannel(p1)),
                customEdgeConfig,
                InputGate.AlignmentMode.STRICT_EXACTLY_ONCE,
                5000L,
                false,
                1000L);

        InputGate rebuiltGate = SupervisionLoop.rebuildConsumerInputGateWithReplay(
                oldGate, 1L, "bs4-consumer", 0);

        p0.write(new CheckpointBarrier(10L, 0L, CheckpointType.CHECKPOINT));
        p0.write(new StreamRecord<>("ch0-post-barrier"));
        p1.write(new StreamRecord<>("ch1-pre-barrier"));

        Optional<StreamElement> first = rebuiltGate.read();
        assertTrue(first.isPresent());
        assertFalse(first.get().isCheckpointBarrier(),
                "STRICT_EXACTLY_ONCE gate must NOT emit barrier 10 before channel 1 delivers it");
        assertEquals("ch1-pre-barrier", ((StreamRecord<?>) first.get()).getValue());

        // Now channel 1 delivers barrier 10 — alignment completes.
        p1.write(new CheckpointBarrier(10L, 0L, CheckpointType.CHECKPOINT));

        Optional<StreamElement> second = rebuiltGate.read();
        assertTrue(second.isPresent());
        assertTrue(second.get().isCheckpointBarrier(),
                "Aligned barrier 10 must be emitted once all channels delivered it");
        assertEquals(10L, second.get().asCheckpointBarrier().getId());

        Optional<StreamElement> third = rebuiltGate.read();
        assertTrue(third.isPresent());
        assertEquals("ch0-post-barrier", ((StreamRecord<?>) third.get()).getValue(),
                "Blocked channel 0 post-barrier record must flow only after alignment completes");
    }

    /**
     * Behavioral proof for custom {@code barrierAlignmentTimeout} (with
     * {@code unalignedCheckpointEnabled = false}): when channel 1 stalls and
     * never delivers barrier 10, the rebuilt gate must trip
     * {@code ERR_STREAM_BARRIER_ALIGNMENT_TIMEOUT} after the configured custom
     * timeout instead of emitting immediately as {@code AT_LEAST_ONCE}.
     */
    @Test
    void rebuiltGatePreservesBarrierAlignmentTimeoutBehavior() throws Exception {
        ResultPartition p0 = new ResultPartition(16);
        ResultPartition p1 = new ResultPartition(16);

        InputGate oldGate = new InputGate(
                Arrays.asList(new InputChannel(p0), new InputChannel(p1)),
                null,
                InputGate.AlignmentMode.STRICT_EXACTLY_ONCE,
                60L,
                false,
                1000L);

        InputGate rebuiltGate = SupervisionLoop.rebuildConsumerInputGateWithReplay(
                oldGate, 1L, "bs4-timeout", 0);

        p0.write(new CheckpointBarrier(10L, 0L, CheckpointType.CHECKPOINT));

        StreamException ex = assertThrows(StreamException.class, () -> {
            long deadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < deadline) {
                Optional<StreamElement> el = rebuiltGate.read();
                if (el.isPresent() && el.get().isCheckpointBarrier()) {
                    throw new AssertionError("Barrier emitted without alignment/timeout (AT_LEAST_ONCE downgrade)");
                }
            }
            throw new AssertionError("Did not observe alignment timeout within 3s");
        });
        assertEquals(ERR_STREAM_BARRIER_ALIGNMENT_TIMEOUT.getErrorCode(), ex.getErrorCode());
    }

    /**
     * Behavioral proof for aligned-to-unaligned fallback preservation: when
     * {@code unalignedCheckpointEnabled = true} and {@code unalignedThreshold = 60ms},
     * a stalled channel 1 causes the rebuilt gate to wait at least the
     * threshold and then switch to unaligned mode with a non-null captured
     * {@link ChannelState} (never emitted immediately in 0ms as AT_LEAST_ONCE).
     */
    @Test
    void rebuiltGatePreservesUnalignedCheckpointFallbackBehavior() throws Exception {
        ResultPartition p0 = new ResultPartition(16);
        ResultPartition p1 = new ResultPartition(16);

        long unalignedThreshold = 80L;
        long alignmentTimeout = 5000L;
        InputGate oldGate = new InputGate(
                Arrays.asList(new InputChannel(p0), new InputChannel(p1)),
                null,
                InputGate.AlignmentMode.STRICT_EXACTLY_ONCE,
                alignmentTimeout,
                true,
                unalignedThreshold);

        InputGate rebuiltGate = SupervisionLoop.rebuildConsumerInputGateWithReplay(
                oldGate, 1L, "bs4-unaligned", 0);

        p0.write(new CheckpointBarrier(10L, 0L, CheckpointType.CHECKPOINT));

        long start = System.currentTimeMillis();
        CheckpointBarrier emitted = null;
        ChannelState captured = null;
        while (System.currentTimeMillis() - start < alignmentTimeout) {
            Optional<StreamElement> opt = rebuiltGate.read();
            if (opt.isPresent() && opt.get().isCheckpointBarrier()) {
                emitted = opt.get().asCheckpointBarrier();
                captured = rebuiltGate.consumePendingChannelState();
                break;
            }
        }
        long elapsed = System.currentTimeMillis() - start;

        assertNotNull(emitted, "Unaligned fallback must emit the barrier");
        assertEquals(10L, emitted.getId());
        assertNotNull(captured, "Unaligned switch must produce pending ChannelState (AT_LEAST_ONCE produces null)");
        assertTrue(elapsed >= unalignedThreshold,
                "Gate must wait for unalignedThreshold (" + unalignedThreshold + "ms) before switching, took " + elapsed + "ms");
        assertTrue(elapsed < alignmentTimeout);
    }
}
