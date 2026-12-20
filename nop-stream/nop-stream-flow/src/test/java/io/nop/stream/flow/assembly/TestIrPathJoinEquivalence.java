package io.nop.stream.flow.assembly;

import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.functions.MapFunction;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.task.SubtaskTask;
import io.nop.stream.core.execution.task.TaskExecutor;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.JoinMatch;
import io.nop.stream.core.model.JoinSideRecord;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * WI6 S-D3: the equi-join pipeline agrees across compile paths. The legacy shape is
 * the flow buildJoin composition (per-side JoinSideTagFunction map → union →
 * keyBy(JoinSideKeySelector) → EquiJoinOperator); the IR shape is the tap-decomposed
 * graph (joinSideTag nodes on the incoming edges + HASH join edge keyed by
 * {@code JoinSideKeySelector}). Committed join matches must agree as multisets.
 */
class TestIrPathJoinEquivalence {

    /** String-valued bounded source (local: core test-jar is not a dependency). */
    public static final class StrListSource implements io.nop.stream.core.common.functions.source.SourceFunction<String> {
        private static final long serialVersionUID = 1L;
        private final List<String> data;

        public StrListSource(List<String> data) {
            this.data = data;
        }

        @Override
        public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<String> ctx) {
            for (String v : data) {
                ctx.collect(v);
            }
        }

        @Override
        public void cancel() {
        }
    }

    private static final String[] LEFT = {"a", "b", "c"};
    private static final String[] RIGHT = {"a", "c", "d"};

    private static Map<String, Integer> multiset(List<String> values) {
        Map<String, Integer> m = new HashMap<>();
        for (String v : values) {
            m.merge(v, 1, Integer::sum);
        }
        return m;
    }

    private static List<String> render(List<JoinMatch<String, String>> matches) {
        List<String> out = new ArrayList<>();
        for (JoinMatch<String, String> match : matches) {
            out.add(match.getLeft() + "=" + match.getRight());
        }
        return out;
    }

    @Test
    void equiJoinLegacyAndIrPathsProduceIdenticalMatches() throws Exception {
        // ---- legacy composition (flow buildJoin shape, built programmatically)
        List<JoinMatch<String, String>> legacySink =
                Collections.synchronizedList(new ArrayList<>());
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        io.nop.stream.core.datastream.DataStream<String> left =
                env.fromCollection(java.util.Arrays.asList(LEFT));
        io.nop.stream.core.datastream.DataStream<String> right =
                env.fromCollection(java.util.Arrays.asList(RIGHT));
        List<io.nop.core.lang.eval.IEvalAction> keys = List.of(
                io.nop.xlang.api.XLang.newCompileTool().allowUnregisteredScopeVar(true)
                        .compileSimpleExpr(null, "event"));
        io.nop.stream.flow.builder.functions.JoinSideTagFunction tagL =
                new io.nop.stream.flow.builder.functions.JoinSideTagFunction(true, keys);
        io.nop.stream.flow.builder.functions.JoinSideTagFunction tagR =
                new io.nop.stream.flow.builder.functions.JoinSideTagFunction(false, keys);
        @SuppressWarnings({"unchecked", "rawtypes"})
        io.nop.stream.core.datastream.DataStream tagged = left
                .<Object>map((MapFunction<String, Object>) tagL::map)
                .union(right.<Object>map((MapFunction<String, Object>) tagR::map));
        io.nop.stream.core.datastream.KeyedStream<Object, Object> keyed =
                tagged.keyBy(io.nop.stream.flow.builder.functions.JoinSideKeySelector.INSTANCE);
        io.nop.stream.core.operators.join.EquiJoinOperator joinOp =
                new io.nop.stream.core.operators.join.EquiJoinOperator(
                        io.nop.stream.core.model.JoinType.INNER, null, 0L, 0L);
        keyed.transform("Join:legacy", io.nop.stream.core.common.typeinfo.UnknownTypeInformation.INSTANCE,
                joinOp)
                .sink((SinkFunction<JoinMatch<String, String>>) m -> legacySink.add(
                        new JoinMatch<>(m.getLeft(), m.getRight())));
        env.execute("join-legacy");

        // ---- IR tap-decomposed shape
        List<JoinMatch<String, String>> irSink =
                Collections.synchronizedList(new ArrayList<>());
        AssemblyContext.FunctionResolver resolver = new AssemblyContext.FunctionResolver() {
            @Override
            @SuppressWarnings("unchecked")
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "leftSource":
                        return new StrListSource(java.util.Arrays.asList(LEFT));
                    case "rightSource":
                        return new StrListSource(java.util.Arrays.asList(RIGHT));
                    case "joinSink":
                        return (SinkFunction<JoinMatch<String, String>>) m -> irSink.add(
                                new JoinMatch<>(m.getLeft(), m.getRight()));
                    case "joinSideKey":
                        return io.nop.stream.flow.builder.functions.JoinSideKeySelector.INSTANCE;
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        };
        AssemblyContext ctx = new AssemblyContext(resolver);
        Map<String, io.nop.stream.core.assembly.NodeKindResolver> flowResolvers =
                io.nop.stream.flow.assembly.FlowKindResolvers.flowResolvers();
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("join1", "join", n -> {
            n.getParams().put("joinType", "INNER");
            n.getParams().put("leftKeyExprs", "event");
            n.getParams().put("rightKeyExprs", "event");
            // Plan 2648: explicit side binding — the launch face dispatches by it
            n.getParams().put("leftInput", "l1");
            n.getParams().put("rightInput", "r1");
        });
        b.source("ls", s -> {
            s.getParams().put("bean", "leftSource");
            s.getOutputs().add("l0");
        });
        b.source("rs", s -> {
            s.getParams().put("bean", "rightSource");
            s.getOutputs().add("r0");
        });
        b.sink("jsink", s -> {
            s.getParams().put("bean", "joinSink");
            s.setInput("matched");
        });
        b.stream("l1", "ls", "join1", st -> {
        });
        b.stream("r1", "rs", "join1", st -> {
        });
        b.stream("matched", "join1", "jsink", st -> {
        });
        GraphIR ir = io.nop.stream.flow.assembly.FlowKindResolvers.rewriteJoin(b.build());
        IrJobGraphCompiler compiler = new IrJobGraphCompiler(ir, ctx)
                .registerKindResolver("join", flowResolvers.get("join"))
                .registerKindResolver("joinSideTag", flowResolvers.get("joinSideTag"));
        if (ir.getStreams() != null) {
            for (io.nop.stream.core.model.graph.GraphStream st : ir.getStreams()) {
                if (st.getPartitioning() != null
                        && "joinSideKey".equals(st.getPartitioning().getKeyExpr())) {
                    compiler.registerEdgePartitioner(st.getId(),
                            new io.nop.stream.core.datastream.DataStreamImpl.KeySelectorPartitioner<>(
                                    io.nop.stream.flow.builder.functions.JoinSideKeySelector.INSTANCE, 128));
                }
            }
        }
        JobGraph jobGraph = compiler.compile("join-ir");
        GraphExecutionPlan plan = GraphExecutionPlan.build(jobGraph);
        TaskExecutor executor = new TaskExecutor();
        try {
            List<SubtaskTask> tasks = new ArrayList<>();
            for (String vertexId : plan.getSortedVertexIds()) {
                for (Subtask subtask : plan.getSubtasks(vertexId)) {
                    SubtaskTask task = new SubtaskTask(subtask,
                            plan.getExecutionVertices().get(vertexId));
                    tasks.add(task);
                    executor.submitTask(task);
                }
            }
            executor.awaitCompletion();
            for (SubtaskTask task : tasks) {
                if (task.getState() == SubtaskTask.State.FAILED) {
                    Throwable cause = task.getError();
                    while (cause.getCause() != null) {
                        cause = cause.getCause();
                    }
                    StringBuilder st = new StringBuilder();
                    for (StackTraceElement fr : cause.getStackTrace()) {
                        st.append(" \u21b3 ").append(fr).append(";");
                        if (st.length() > 600) break;
                    }
                    throw new IllegalStateException("IR join subtask failed: " + cause
                            + " | at " + st, cause);
                }
            }
        } finally {
            executor.cancelSubtasks(10_000);
            executor.shutdownNow();
            plan.closeBufferPool();
        }

        // both paths: INNER join over {a,b,c} × {a,c,d} → matches on a and c
        assertEquals(multiset(render(legacySink)), multiset(render(irSink)),
                "committed join matches must agree across compile paths");
        assertEquals(2, legacySink.size(), "legacy path precondition: matches on a and c");
    }
}
