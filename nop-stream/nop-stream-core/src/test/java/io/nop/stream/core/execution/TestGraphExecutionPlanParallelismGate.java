/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.execution;

import io.nop.stream.core.common.functions.source.ParallelismCheckable;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.Invokable;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.operators.StreamSourceOperator;

import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 368 Phase 4 (audit R5-CON-05) + WI5 declarative gate (graph-ir design §3.5):
 * a source/sink endpoint implementing {@link ParallelismCheckable} is consulted at
 * JOB-GRAPH GENERATION time with the vertex's effective parallelism (typed failure at
 * generation, outcome written as the {@code shardable} declaration on the vertex);
 * plan build validates only the declaration — a vertex declared {@code shardable=false}
 * must run at parallelism 1.
 */
class TestGraphExecutionPlanParallelismGate {

    /** Source that cannot honor parallelism > 1 (the batch-loader shape). */
    static class SingleWriterSource implements SourceFunction<String>, ParallelismCheckable {
        private static final long serialVersionUID = 1L;

        int reportedParallelism = -1;
        /** true = the endpoint accepts every parallelism (declares sharding semantics). */
        boolean acceptAll = false;

        @Override
        public void run(SourceContext<String> ctx) {
        }

        @Override
        public void cancel() {
        }

        @Override
        public void validateParallelism(int parallelism) {
            reportedParallelism = parallelism;
            if (!acceptAll && parallelism > 1) {
                throw new StreamException("single-writer source does not support parallelism "
                        + parallelism);
            }
        }
    }

    private static JobGraph graphWithSource(int parallelism, SingleWriterSource source) {
        OperatorChain chain = new OperatorChain(
                Collections.singletonList(new StreamSourceOperator<>(source)));
        JobVertex vertex = new JobVertex("src", "src", parallelism,
                Collections.singletonList(chain), (Invokable<Void>) () -> {
                });
        JobGraph graph = new JobGraph("parallelism-gate-test");
        graph.addVertex(vertex);
        return graph;
    }

    /**
     * R6 CON-03 (plan 2326): the gate extends to SINK functions — a sink UDF
     * implementing {@link ParallelismCheckable} (the batch-consumer shared-buffer
     * shape: the UDF itself carries the single-consumer contract) is consulted at
     * generation with the sink vertex's effective parallelism. The probe lives in
     * {@code GraphExecutionPlan.probeShardableDeclaration} (WI5).
     */
    static class GatedSinkFunction implements io.nop.stream.core.common.functions.SinkFunction<String>,
            ParallelismCheckable {
        int reportedParallelism = -1;

        @Override
        public void consume(String value) {
        }

        @Override
        public void validateParallelism(int parallelism) {
            reportedParallelism = parallelism;
            if (parallelism > 1) {
                throw new StreamException("single-consumer sink does not support parallelism "
                        + parallelism);
            }
        }
    }

    @Test
    void generationProbeConsultsSinkSideParallelismGate() {
        GatedSinkFunction sinkUdf = new GatedSinkFunction();
        OperatorChain chain = new OperatorChain(
                Collections.singletonList(new io.nop.stream.core.operators.StreamSinkOperator<>(sinkUdf)));

        StreamException e = assertThrows(StreamException.class,
                () -> io.nop.stream.core.execution.GraphExecutionPlan.probeShardableDeclaration(chain, 2),
                "generation must fail fast for a sink that rejects parallelism > 1 (R6 CON-03)");
        assertTrue(String.valueOf(e.getMessage()).contains("single-consumer sink"),
                "failure must name the offending sink constraint");
        assertEquals(2, sinkUdf.reportedParallelism,
                "the gate must be consulted with the sink vertex's effective parallelism");
    }

    @Test
    void planBuildRejectsShardableFalseDeclaration() {
        GatedSinkFunction sinkUdf = new GatedSinkFunction();
        OperatorChain chain = new OperatorChain(
                Collections.singletonList(new io.nop.stream.core.operators.StreamSinkOperator<>(sinkUdf)));
        JobVertex vertex = new JobVertex("sink", "sink", 2,
                Collections.singletonList(chain), (Invokable<Void>) () -> {
                });
        // WI5: the explicit single-writer declaration (DSL/spec override shape) —
        // plan build reads ONLY the declaration.
        vertex.setShardable(Boolean.FALSE);
        JobGraph graph = new JobGraph("parallelism-gate-declaration-test");
        graph.addVertex(vertex);

        StreamException e = assertThrows(StreamException.class, () -> GraphExecutionPlan.build(graph),
                "plan build must fail fast for a vertex declared shardable=false at parallelism > 1");
        assertTrue(String.valueOf(e.getMessage()).contains("shardable=false"),
                "failure must name the declaration");
    }

    @Test
    void generationProbeConsultsSourceParallelismGate() {
        SingleWriterSource source = new SingleWriterSource();
        OperatorChain chain = new OperatorChain(
                Collections.singletonList(new StreamSourceOperator<>(source)));

        StreamException e = assertThrows(StreamException.class,
                () -> io.nop.stream.core.execution.GraphExecutionPlan.probeShardableDeclaration(chain, 2),
                "generation must fail fast for a source that rejects parallelism > 1");
        assertTrue(String.valueOf(e.getMessage()).contains("single-writer source"),
                "failure must name the offending source constraint");
        assertEquals(2, source.reportedParallelism,
                "the gate must be consulted with the vertex's effective parallelism");
    }

    @Test
    void generationProbeDeclaresShardableForValidatingSource() {
        // A ParallelismCheckable endpoint that ACCEPTS the parallelism produces a
        // shardable=true declaration (the per-subtask sharding contract holds).
        SingleWriterSource source = new SingleWriterSource();
        source.acceptAll = true;
        OperatorChain chain = new OperatorChain(
                Collections.singletonList(new StreamSourceOperator<>(source)));
        assertEquals(Boolean.TRUE,
                io.nop.stream.core.execution.GraphExecutionPlan.probeShardableDeclaration(chain, 4),
                "a passing ParallelismCheckable endpoint declares the vertex shardable");
    }

    @Test
    void generationProbeLeavesUndeclaredForPlainUdf() {
        OperatorChain chain = new OperatorChain(Collections.singletonList(
                new io.nop.stream.core.operators.StreamSinkOperator<>(v -> {})));
        assertEquals(null,
                io.nop.stream.core.execution.GraphExecutionPlan.probeShardableDeclaration(chain, 4),
                "a plain shared UDF carries no declaration (no gate)");
    }

    @Test
    void testPlanBuildAllowsParallelismOne() {
        SingleWriterSource source = new SingleWriterSource();
        JobGraph graph = graphWithSource(1, source);

        GraphExecutionPlan plan = GraphExecutionPlan.build(graph);
        assertEquals(1, plan.getSubtasks("src").size());
    }

    /**
     * WI2 plan 2343 Phase 1 (G5): the gate extends to the FLIP-27 path — a split source
     * implementing {@link ParallelismCheckable} (the batch-loader shape) is consulted
     * through {@code SourceReaderOperator.getSource()} at generation. Reverting the
     * SourceReaderOperator branch in the WI5 probe turns this red.
     */
    static class SingleWriterSplitSource implements io.nop.stream.core.source.Source<
            String, io.nop.stream.core.source.SimpleSourceSplit, Void>, ParallelismCheckable {
        private static final long serialVersionUID = 1L;

        int reportedParallelism = -1;

        @Override
        public io.nop.stream.core.source.SplitEnumerator<
                io.nop.stream.core.source.SimpleSourceSplit, Void> createEnumerator() {
            throw new UnsupportedOperationException("not needed for the gate pin");
        }

        @Override
        public io.nop.stream.core.source.SplitEnumerator<
                io.nop.stream.core.source.SimpleSourceSplit, Void> restoreEnumerator(Void state) {
            throw new UnsupportedOperationException("not needed for the gate pin");
        }

        @Override
        public io.nop.stream.core.source.SourceReader<String, io.nop.stream.core.source.SimpleSourceSplit>
                createReader(io.nop.stream.core.source.SourceReaderContext ctx) {
            throw new UnsupportedOperationException("not needed for the gate pin");
        }

        @Override
        public io.nop.stream.core.source.SimpleVersionedSerializer<Void> getEnumeratorStateSerializer() {
            throw new UnsupportedOperationException("not needed for the gate pin");
        }

        @Override
        public io.nop.stream.core.source.SimpleVersionedSerializer<io.nop.stream.core.source.SimpleSourceSplit>
                getSplitSerializer() {
            throw new UnsupportedOperationException("not needed for the gate pin");
        }

        @Override
        public io.nop.stream.core.source.Boundedness getBoundedness() {
            return io.nop.stream.core.source.Boundedness.BOUNDED;
        }

        @Override
        public void validateParallelism(int parallelism) {
            reportedParallelism = parallelism;
            if (parallelism > 1) {
                throw new StreamException("single-writer split source does not support parallelism "
                        + parallelism);
            }
        }
    }

    @Test
    void generationProbeConsultsFlip27SourceParallelismGate() {
        SingleWriterSplitSource source = new SingleWriterSplitSource();
        OperatorChain chain = new OperatorChain(Collections.singletonList(
                new io.nop.stream.core.operators.SourceReaderOperator<>(source, 7)));

        StreamException e = assertThrows(StreamException.class,
                () -> io.nop.stream.core.execution.GraphExecutionPlan.probeShardableDeclaration(chain, 2),
                "generation must fail fast for a split source that rejects parallelism > 1");
        assertTrue(String.valueOf(e.getMessage()).contains("single-writer split source"),
                "failure must name the offending source constraint");
        assertEquals(2, source.reportedParallelism,
                "the gate must be consulted with the vertex's effective parallelism");
    }
}
