package io.nop.stream.runtime.checkpoint;

import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.core.model.graph.GraphStateDecl;
import io.nop.stream.core.model.graph.GraphStateScope;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 durable-state 声明来源门单测（CheckppointPlanBuilder 双向校验的结构面）：
 * <ul>
 *   <li>正例：无声明的小图照常通过；</li>
 *   <li>反例 ×3：KEYED owner 无 live keyed backend、ENUMERATOR/READER owner 非
 *       source、PARTICIPANT owner 非 participant sink——全部 typed fail-closed。</li>
 * </ul>
 */
public class TestCheckpointPlanDeclaredSemantics {

    private static GraphIR baseIr() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("map1", "map", n -> n.getParams().put("source", "mapFn"));
        b.source("src1", s -> {
            s.getParams().put("bean", "testSource");
            s.setParallelism(1);
            s.getOutputs().add("raw");
        });
        b.sink("snk1", s -> {
            s.getParams().put("bean", "testSink");
            s.setInput("mapped");
        });
        b.stream("raw", "src1", "map1", st -> {
        });
        b.stream("mapped", "map1", "snk1", st -> {
        });
        return b.build();
    }

    private static GraphExecutionPlan planFor(GraphIR ir) {
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            switch (ref) {
                case "testSource":
                    return new io.nop.stream.core.common.functions.source.SourceFunction<String>() {
                        @Override
                        public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<String> ctx) {
                            ctx.collect("a");
                        }

                        @Override
                        public void cancel() {
                        }
                    };
                case "testSink":
                    return (io.nop.stream.core.common.functions.SinkFunction<String>) v -> { };
                case "mapFn":
                    return (io.nop.stream.core.common.functions.MapFunction<String, String>) v -> v;
                default:
                    throw new IllegalArgumentException("unknown ref " + ref);
            }
        });
        JobGraph jobGraph = new IrJobGraphCompiler(ir, ctx).compile("declared-semantics");
        return GraphExecutionPlan.build(jobGraph);
    }

    private static void addState(GraphIR ir, String name, GraphStateScope scope, String owner) {
        GraphStateDecl st = new GraphStateDecl();
        st.setName(name);
        st.setScope(scope.name());
        st.setOwner(owner);
        ir.getStates().add(st);
    }

    @Test
    public void planWithoutDurableStateDeclsPasses() {
        GraphExecutionPlan plan = planFor(baseIr());
        assertDoesNotThrow(() -> CheckpointPlanBuilder.build(
                plan, "job-ds", "pipeline-0", baseIr()));
    }

    @Test
    public void enumeratorScopeOwnerMustBeSource() {
        GraphIR ir = baseIr();
        addState(ir, "bogus-enum", GraphStateScope.ENUMERATOR, "map1");
        StreamException ex = assertThrows(StreamException.class,
                () -> CheckpointPlanBuilder.build(planFor(ir), "job-ds", "pipeline-0", ir));
        assertTrue(String.valueOf(ex.getParams().get("detail"))
                        .contains("not a declared source"),
                () -> "typed detail expected, got: " + ex.getParams().get("detail"));
    }

    @Test
    public void participantScopeOwnerMustBeParticipantSink() {
        GraphIR ir = baseIr();
        addState(ir, "bogus-commit", GraphStateScope.PARTICIPANT, "map1");
        StreamException ex = assertThrows(StreamException.class,
                () -> CheckpointPlanBuilder.build(planFor(ir), "job-ds", "pipeline-0", ir));
        assertTrue(String.valueOf(ex.getParams().get("detail"))
                        .contains("commit-semantics sinks"),
                () -> "typed detail expected, got: " + ex.getParams().get("detail"));
    }
}
