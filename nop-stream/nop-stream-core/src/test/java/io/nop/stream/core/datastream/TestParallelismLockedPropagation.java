package io.nop.stream.core.datastream;

import io.nop.stream.core.common.typeinfo.BasicTypeInfo;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.plan.DeploymentPlan;
import io.nop.stream.core.execution.plan.PartitionedPlan;
import io.nop.stream.core.execution.plan.PartitionedPlan.EdgePlan;
import io.nop.stream.core.execution.plan.PartitionedPlan.VertexPlan;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.operators.SimpleStreamOperatorFactory;
import io.nop.stream.core.operators.StreamMap;
import io.nop.stream.core.transformation.OneInputTransformation;
import io.nop.stream.core.transformation.SinkTransformation;
import io.nop.stream.core.transformation.SourceTransformation;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the {@code parallelismLocked} propagation chain
 * {@code Transformation → StreamNode → JobVertex → GraphExecutionPlan}
 * that backs {@link SingleOutputStreamOperator#forceNonParallel()}.
 *
 * <p>Plan {@code 2026-07-26-0804-2-parallel-execution-cep-correctness.md} Phase 1
 * exit criterion: "{@code parallelismLocked} 经 {@code Transformation → StreamNode
 * → JobVertex} 传播（三处新增字段），{@code GraphExecutionPlan.build()} 读取
 * {@code JobVertex.parallelismLocked} 强制并行度=1".
 */
public class TestParallelismLockedPropagation {

    /**
     * WI6 S-E2: the lock propagation chain is now
     * {@code forceNonParallel() → GraphNode(parallelism=1, parallelismLocked) →
     * JobVertex(parallelismLocked) → GraphExecutionPlan forces parallel-1}.
     * The legacy StreamNode intermediate is gone with the Transformation compile
     * chain.
     */
    @Test
    void forceNonParallelLocksTheIrNodeAndCompiledVertex() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        var source = env.fromElements("a", "b");
        var mapped = source.map(v -> v);
        ((SingleOutputStreamOperator<String>) mapped).forceNonParallel();
        mapped.sink(new NoopSinkFn());

        // GraphNode face: parallelism 1 + locked
        var ir = env.apiIr().ir();
        var mapNode = ir.getOperators().stream()
                .filter(n -> n.getKind().equals("custom")).findFirst().orElseThrow();
        assertEquals(1, mapNode.getParallelism(), "locked node forced to parallel-1");
        assertTrue(mapNode.isParallelismLocked(), "node must carry the lock flag");

        // JobVertex face: the compiled vertex inherits the lock
        JobGraph jobGraph = new io.nop.stream.core.assembly.IrJobGraphCompiler(
                ir, env.apiIr().assemblyContext()).compile("lock-propagation");
        var lockedVertex = jobGraph.getVertices().values().stream()
                .filter(JobVertex::isParallelismLocked).findFirst().orElse(null);
        assertNotNull(lockedVertex, "compiled JobVertex must carry the lock");
        assertEquals(1, lockedVertex.getParallelism(),
                "locked JobVertex must be forced to parallel-1");
    }

    @Test
    void graphExecutionPlanForcesLockedVertexToOneEvenWithHigherDeploymentPlan() {
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        var source = env.fromElements("a", "b");
        var mapped = source.map(v -> v);
        ((SingleOutputStreamOperator<String>) mapped).forceNonParallel();
        mapped.sink(new NoopSinkFn());

        JobGraph jobGraph = new io.nop.stream.core.assembly.IrJobGraphCompiler(
                env.apiIr().ir(), env.apiIr().assemblyContext()).compile("lock-plan");

        // DeploymentPlan attempts to override every vertex parallelism to 4.
        Map<String, VertexPlan> vertexPlans = new LinkedHashMap<>();
        for (String vertexId : jobGraph.getVertices().keySet()) {
            vertexPlans.put(vertexId, new VertexPlan(vertexId, 4, "op-" + vertexId));
        }
        List<EdgePlan> edgePlans = Collections.emptyList();
        PartitionedPlan partitionedPlan = new PartitionedPlan(
                "lock-test", "p-0", vertexPlans, edgePlans, Collections.emptySet(), null);
        DeploymentPlan deploymentPlan = new DeploymentPlan(
                "lock-test", "p-0", partitionedPlan, "local", "memory", "local", null, null);

        GraphExecutionPlan plan = GraphExecutionPlan.build(jobGraph, deploymentPlan);

        boolean foundLocked = false;
        for (Map.Entry<String, List<Subtask>> entry : plan.getSubtasks().entrySet()) {
            JobVertex vertex = jobGraph.getVertex(entry.getKey());
            if (vertex != null && vertex.isParallelismLocked()) {
                foundLocked = true;
                assertEquals(1, entry.getValue().size(),
                        "Locked vertex " + entry.getKey() + " must be forced to parallel-1 "
                                + "regardless of DeploymentPlan override");
            }
        }
        assertTrue(foundLocked, "Test setup must include at least one locked vertex");
    }

    private static class NoopSourceFunction<T> implements SourceFunction<T> {
        private static final long serialVersionUID = 1L;
        @Override public void run(SourceContext<T> ctx) {}
        @Override public void cancel() {}
    }

    private static class IdentityMapFn implements io.nop.stream.core.common.functions.MapFunction<String, String> {
        private static final long serialVersionUID = 1L;
        @Override public String map(String value) { return value; }
    }

    private static class NoopSinkFn implements io.nop.stream.core.common.functions.SinkFunction<String> {
        private static final long serialVersionUID = 1L;
        @Override public void consume(String value) {}
    }
}
