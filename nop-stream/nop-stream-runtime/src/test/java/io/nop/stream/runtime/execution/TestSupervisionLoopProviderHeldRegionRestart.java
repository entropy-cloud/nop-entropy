package io.nop.stream.runtime.execution;

import io.nop.stream.core.assembly.OperatorChainProvider;
import io.nop.stream.core.assembly.SubtaskCtx;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.task.SubtaskTask;
import io.nop.stream.core.execution.task.TaskExecutor;
import io.nop.stream.core.execution.buffer.BufferPool;
import io.nop.stream.core.jobgraph.JobEdge;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.jobgraph.ResultPartitionType;
import io.nop.stream.core.operators.StreamSinkOperator;
import io.nop.stream.core.operators.StreamSourceOperator;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2648 Phase 4 item 1 (F-nop-stream-runtime-04): region restart on a
 * provider-held (IR-compiled, WI6 S-E2) vertex must assemble the fresh chain
 * through the chain provider — the same branch RemoteGraphExecutionPlanBuilder
 * already takes — instead of indexing into the empty template chain list.
 *
 * <p>Before the fix, restartRegion on an IR-compiled job threw a bare
 * IndexOutOfBoundsException (template chains empty), interrupting recovery
 * before the consistent-cut restore ran.
 */
class TestSupervisionLoopProviderHeldRegionRestart {

    @Test
    void providerHeldVertexRegionRestart_assemblesViaChainProvider() throws Exception {
        List<String> sinkResults = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean sourceHasFailed = new AtomicBoolean(false);
        AtomicInteger sourceInvocations = new AtomicInteger(0);

        SourceFunction<String> sourceFn = new SourceFunction<>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(SourceContext<String> ctx) {
                sourceInvocations.incrementAndGet();
                if (!sourceHasFailed.getAndSet(true)) {
                    throw new StreamException("Injected source first-attempt failure");
                }
                ctx.collect("restart-1");
                ctx.collect("restart-2");
            }

            @Override
            public void cancel() {
            }
        };

        SinkFunction<String> sinkFn = new SinkFunction<String>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void consume(String value) {
                sinkResults.add(value);
            }
        };

        StreamSourceOperator<String> sourceOp = new StreamSourceOperator<>(sourceFn);
        StreamSinkOperator<String> sinkOp = new StreamSinkOperator<>(sinkFn);

        OperatorChain sourceChain = new OperatorChain(Collections.singletonList(sourceOp));
        OperatorChain sinkChain = new OperatorChain(Collections.singletonList(sinkOp));

        // WI6 S-E2 provider-held face: template chains empty, chain provider set.
        OperatorChainProvider sourceProvider = sourceChain.toProvider();
        OperatorChainProvider sinkProvider = sinkChain.toProvider();
        JobVertex sourceVertex = JobVertex.fromProvider(
                "prov-src", "Source", 1, sourceProvider, null, false);
        JobVertex sinkVertex = JobVertex.fromProvider(
                "prov-sink", "Sink", 1, sinkProvider, null, false);

        assertTrue(sourceVertex.getOperatorChains().isEmpty(),
                "provider-held vertex must have empty template chains");

        JobGraph jobGraph = new JobGraph("test-provider-held-region-restart");
        jobGraph.addVertex(sourceVertex);
        jobGraph.addVertex(sinkVertex);

        JobEdge edge = new JobEdge("prov-src", "prov-sink", ResultPartitionType.PIPELINED);
        edge.setMaterializationEnabled(true);
        jobGraph.addEdge(edge);

        assertEquals(2, jobGraph.decomposeRegions().getRegionCount(),
                "Materialization edge should split into 2 regions");

        BufferPool bufferPool = new BufferPool(64);
        GraphExecutionPlan execPlan = GraphExecutionPlan.build(jobGraph, null, false, 0L, bufferPool);

        Map<String, SubtaskTask> tasks = new LinkedHashMap<>();
        for (String vertexId : execPlan.getSortedVertexIds()) {
            JobVertex vertex = execPlan.getExecutionVertices().get(vertexId);
            for (Subtask subtask : execPlan.getSubtasks(vertexId)) {
                String taskKey = vertexId + "-" + subtask.getTaskIndex();
                OperatorChain chain = subtask.getInvokable().getOperatorChain();
                tasks.put(taskKey, new SubtaskTask(subtask, vertex, Collections.singletonList(chain)));
            }
        }

        TaskExecutor executor = new TaskExecutor();
        try {
            SupervisionLoop.run(execPlan, tasks, executor, jobGraph, null, null,
                    SupervisionLoop.DEFAULT_MAX_RESTARTS_PER_REGION,
                    SupervisionLoop.DEFAULT_POLL_INTERVAL_MS);
        } finally {
            executor.shutdownNow();
            execPlan.closeBufferPool();
        }

        assertEquals(2, sourceInvocations.get(),
                "Source should run twice: first-attempt (failed) + restart (succeeded)");
        assertEquals(List.of("restart-1", "restart-2"), new ArrayList<>(sinkResults),
                "Surviving sink should read data from the restarted producer");

        SubtaskTask sourceTask = tasks.get("prov-src-0");
        assertNotNull(sourceTask);
        assertEquals(SubtaskTask.State.COMPLETED, sourceTask.getState(),
                "Restarted provider-held source task should complete successfully");

        SubtaskTask sinkTask = tasks.get("prov-sink-0");
        assertNotNull(sinkTask);
        assertEquals(SubtaskTask.State.COMPLETED, sinkTask.getState(),
                "Sink task should complete successfully");
    }
}
