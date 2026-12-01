package io.nop.stream.core.assembly;

import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.task.SubtaskTask;
import io.nop.stream.core.execution.task.TaskExecutor;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 S-B slice-1: the FIRST dual-run pin (roadmap E2 先钉后拆). The same bounded
 * pipeline runs twice — once on the legacy Transformation compile path
 * ({@code env.execute()}) and once on the IR-driven compile path
 * ({@code GraphIR → IrJobGraphCompiler → GraphExecutionPlan}) — and the committed
 * sink record sequences must be identical (multiset + order-normalized). The
 * IR-side source/sink are bean-resolved through the AssemblyContext, so both paths
 * execute the SAME user functions.
 */
class TestIrPathDualRunEquivalence {

    /** Bounded collection source bean shared by both runs (fresh data per run). */
    public static class ListSource implements SourceFunction<String> {
        private static final long serialVersionUID = 1L;
        private final List<String> data;

        public ListSource(List<String> data) {
            this.data = data;
        }

        @Override
        public void run(SourceContext<String> ctx) {
            for (String v : data) {
                ctx.collect(v);
            }
        }

        @Override
        public void cancel() {
        }
    }

    private static List<String> runLegacy(List<String> input) throws Exception {
        List<String> out = Collections.synchronizedList(new ArrayList<>());
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        env.fromCollection(input)
                .map((io.nop.stream.core.common.functions.MapFunction<String, String>) v -> v + "-m")
                .filter((io.nop.stream.core.common.functions.FilterFunction<String>) v -> !v.startsWith("drop"))
                .sink((io.nop.stream.core.common.functions.SinkFunction<String>) out::add);
        env.execute("dual-run-legacy");
        return out;
    }

    private static List<String> runIrPath(List<String> input) throws Exception {
        List<String> out = Collections.synchronizedList(new ArrayList<>());

        AssemblyContext.FunctionResolver resolver = new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "testSource":
                        return new ListSource(input);
                    case "testSink":
                        return (io.nop.stream.core.common.functions.SinkFunction<String>) out::add;
                    case "mapFn":
                        return (io.nop.stream.core.common.functions.MapFunction<String, String>) v -> v + "-m";
                    case "filterFn":
                        return (io.nop.stream.core.common.functions.FilterFunction<String>) v -> !v.startsWith("drop");
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        };
        AssemblyContext ctx = new AssemblyContext(resolver);

        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("map1", "map", n -> n.getParams().put("source", "mapFn"));
        b.operator("filter1", "filter", n -> n.getParams().put("source", "filterFn"));
        b.source("src1", s -> {
            s.getParams().put("bean", "testSource");
            s.setParallelism(1);
            s.getOutputs().add("raw");
        });
        b.sink("snk1", s -> {
            s.getParams().put("bean", "testSink");
            s.setInput("filtered");
        });
        b.stream("e1", "src1", "map1", st -> {
        });
        b.stream("e2", "map1", "filter1", st -> {
        });
        b.stream("filtered", "filter1", "snk1", st -> {
        });
        GraphIR ir = b.build();

        JobGraph jobGraph = new IrJobGraphCompiler(ir, ctx).compile("dual-run-ir");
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
                    StackTraceElement[] frames = cause.getStackTrace();
                    for (int k = 0; k < Math.min(8, frames.length); k++) {
                        st.append(" \u21b3 ").append(frames[k]).append(";");
                    }
                    throw new IllegalStateException("IR-path subtask failed: " + cause
                            + " | at " + st, cause);
                }
            }
        } finally {
            executor.cancelSubtasks(10_000);
            executor.shutdownNow();
            plan.closeBufferPool();
        }
        return out;
    }

    @Test
    void legacyAndIrPathsProduceIdenticalSinkSequences() throws Exception {
        List<String> input = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            input.add(i % 5 == 0 ? "drop-" + i : "value-" + i);
        }

        List<String> legacy = runLegacy(input);
        List<String> ir = runIrPath(input);

        assertEquals(legacy.size(), ir.size(), "both paths must commit the same record count");
        Map<String, Integer> legacyMultiset = multiset(legacy);
        Map<String, Integer> irMultiset = multiset(ir);
        assertEquals(legacyMultiset, irMultiset,
                "committed sink records must match as multisets (dual-run slice-1 pin)");
        // order-normalized comparison too (bounded source is deterministic per subtask)
        List<String> legacySorted = new ArrayList<>(legacy);
        List<String> irSorted = new ArrayList<>(ir);
        legacySorted.sort(Comparator.naturalOrder());
        irSorted.sort(Comparator.naturalOrder());
        assertEquals(legacySorted, irSorted, "sorted record sequences must be identical");
        assertTrue(legacy.stream().noneMatch(v -> v.startsWith("drop")),
                "the filter semantics held on the legacy path (precondition)");
        assertTrue(ir.stream().noneMatch(v -> v.startsWith("drop")),
                "the filter semantics held on the IR path");
    }

    @Test
    void keyedReduceLegacyAndIrPathsProduceIdenticalSequences() throws Exception {
        List<Integer> input = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            input.add(i);
        }
        List<String> strInput = toStrings(input);

        // ---- legacy: keyBy(v%2) → reduce(sum)
        List<String> legacy = Collections.synchronizedList(new ArrayList<>());
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        env.fromCollection(strInput)
                .keyBy((io.nop.stream.core.common.functions.KeySelector<String, Integer>) v -> Integer.parseInt(v) % 2)
                .reduce((io.nop.stream.core.common.functions.ReduceFunction<String>) (a, b) ->
                        String.valueOf(Integer.parseInt(a) + Integer.parseInt(b)))
                .map((io.nop.stream.core.common.functions.MapFunction<String, String>) v -> "k" + v)
                .sink((io.nop.stream.core.common.functions.SinkFunction<String>) legacy::add);
        env.execute("dual-run-keyed-legacy");

        // ---- IR: HASH stream (keyExpr ref) → reduce node with keying
        List<String> ir = Collections.synchronizedList(new ArrayList<>());
        AssemblyContext.FunctionResolver resolver = new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "keyedSource":
                        return new ListSource(toStrings(input));
                    case "keyByMod2":
                        return (io.nop.stream.core.common.functions.KeySelector<String, Integer>) v -> Integer.parseInt(v) % 2;
                    case "sum":
                        return (io.nop.stream.core.common.functions.ReduceFunction<String>) (a, b) ->
                                String.valueOf(Integer.parseInt(a) + Integer.parseInt(b));
                    case "toStr":
                        return (io.nop.stream.core.common.functions.MapFunction<String, String>) v -> "k" + v;
                    case "keyedSink":
                        return (io.nop.stream.core.common.functions.SinkFunction<String>) ir::add;
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        };
        AssemblyContext ctx2 = new AssemblyContext(resolver);
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("sum1", "reduce", n -> {
            n.getParams().put("source", "sum");
            io.nop.stream.core.model.graph.KeyingSpec keying = new io.nop.stream.core.model.graph.KeyingSpec();
            keying.setKeyExpr("keyByMod2");
            keying.setMaxParallelism(128);
            n.setKeying(keying);
        });
        b.operator("str1", "map", n -> n.getParams().put("source", "toStr"));
        b.source("ksrc", s -> {
            s.getParams().put("bean", "keyedSource");
            s.getOutputs().add("raw");
        });
        b.sink("ksink", s -> {
            s.getParams().put("bean", "keyedSink");
            s.setInput("out");
        });
        b.stream("raw", "ksrc", "sum1", st -> {
            io.nop.stream.core.model.graph.EdgePartitioning part =
                    new io.nop.stream.core.model.graph.EdgePartitioning();
            part.setType("HASH");
            part.setKeyExpr("keyByMod2");
            st.setPartitioning(part);
        });
        b.stream("out", "sum1", "str1", st -> {
        });
        b.stream("to-sink", "str1", "ksink", st -> {
        });
        GraphIR irGraph = b.build();

        JobGraph jobGraph = new IrJobGraphCompiler(irGraph, ctx2).compile("dual-run-keyed-ir");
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
                    throw new IllegalStateException("IR keyed subtask failed: " + task.getError(),
                            task.getError());
                }
            }
        } finally {
            executor.cancelSubtasks(10_000);
            executor.shutdownNow();
            plan.closeBufferPool();
        }

        assertEquals(legacy.size(), ir.size(), "keyed reduce emits the same record count");
        assertEquals(multiset(legacy), multiset(ir),
                "keyed reduce running sums must agree across compile paths");
    }

    @Test
    void tumblingWindowLegacyAndIrPathsProduceIdenticalSequences() throws Exception {
        // records: (ts = i*10, value = i); window 100ms → 4 tumbling event-time
        // windows; keyed by v%2; reduce sum; emit "k<sum>".
        List<Integer> input = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            input.add(i);
        }

        // ---- legacy
        List<String> legacy = Collections.synchronizedList(new ArrayList<>());
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        env.fromCollection(input)
                .assignTimestampsAndWatermarks(
                        io.nop.stream.core.common.eventtime.WatermarkStrategy
                                .<Integer>forMonotonousTimestamps()
                                .withTimestampAssigner((v, ts) -> v * 10L))
                .keyBy((io.nop.stream.core.common.functions.KeySelector<Integer, Integer>) v -> v % 2)
                .window(io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(100L))
                .reduce((io.nop.stream.core.common.functions.ReduceFunction<Integer>) Integer::sum)
                .map((io.nop.stream.core.common.functions.MapFunction<Integer, String>) v -> "w" + v)
                .sink((io.nop.stream.core.common.functions.SinkFunction<String>) legacy::add);
        env.execute("dual-run-window-legacy");

        // ---- IR
        List<String> ir = Collections.synchronizedList(new ArrayList<>());
        AssemblyContext.FunctionResolver resolver = new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "winSource":
                        return new IntListSource(input);
                    case "tsStrategy":
                        return io.nop.stream.core.common.eventtime.WatermarkStrategy
                                .<Integer>forMonotonousTimestamps()
                                .withTimestampAssigner((v, ts) -> v * 10L);
                    case "keyByMod2":
                        return (io.nop.stream.core.common.functions.KeySelector<Integer, Integer>) v -> v % 2;
                    case "sum":
                        return (io.nop.stream.core.common.functions.ReduceFunction<Integer>) Integer::sum;
                    case "wToStr":
                        return (io.nop.stream.core.common.functions.MapFunction<Integer, String>) v -> "w" + v;
                    case "winSink":
                        return (io.nop.stream.core.common.functions.SinkFunction<String>) ir::add;
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        };
        AssemblyContext ctx2 = new AssemblyContext(resolver);
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("ts1", "timestamps-and-watermarks", n -> {
            n.getParams().put("watermarkStrategyBean", "tsStrategy");
            n.getParams().put("watermarkInterval", 200L);
        });
        b.operator("win1", "window", n -> {
            n.getParams().put("source", "sum");
            n.getParams().put("function", "reduce");
            io.nop.stream.core.model.graph.WindowSpec ws =
                    new io.nop.stream.core.model.graph.WindowSpec();
            ws.setType("TUMBLE");
            ws.getConfig().put("size", 100L);
            n.setWindow(ws);
            io.nop.stream.core.model.graph.KeyingSpec keying =
                    new io.nop.stream.core.model.graph.KeyingSpec();
            keying.setKeyExpr("keyByMod2");
            keying.setMaxParallelism(128);
            n.setKeying(keying);
        });
        b.operator("wstr", "map", n -> n.getParams().put("source", "wToStr"));
        b.source("wsrc", s2 -> {
            s2.getParams().put("bean", "winSource");
            s2.getOutputs().add("raw");
        });
        b.sink("wsink", s2 -> {
            s2.getParams().put("bean", "winSink");
            s2.setInput("out");
        });
        b.stream("raw", "wsrc", "ts1", st -> {
        });
        b.stream("tsd", "ts1", "win1", st -> {
            io.nop.stream.core.model.graph.EdgePartitioning part =
                    new io.nop.stream.core.model.graph.EdgePartitioning();
            part.setType("HASH");
            part.setKeyExpr("keyByMod2");
            st.setPartitioning(part);
        });
        b.stream("win-out", "win1", "wstr", st -> {
        });
        b.stream("out", "wstr", "wsink", st -> {
        });
        GraphIR irGraph = b.build();
        JobGraph jobGraph = new IrJobGraphCompiler(irGraph, ctx2).compile("dual-run-window-ir");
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
                    throw new IllegalStateException("IR window subtask failed: " + task.getError(),
                            task.getError());
                }
            }
        } finally {
            executor.cancelSubtasks(10_000);
            executor.shutdownNow();
            plan.closeBufferPool();
        }

        assertEquals(multiset(legacy), multiset(ir),
                "tumbling window sums must agree across compile paths");
        assertFalse(legacy.isEmpty(), "windows must have fired on the legacy path");
    }

    /** Integer-valued bounded source for the window dual-run. */
    public static final class IntListSource implements SourceFunction<Integer> {
        private static final long serialVersionUID = 1L;
        private final List<Integer> data;

        public IntListSource(List<Integer> data) {
            this.data = data;
        }

        @Override
        public void run(SourceContext<Integer> ctx) {
            for (Integer v : data) {
                ctx.collect(v);
            }
        }

        @Override
        public void cancel() {
        }
    }

    private static List<String> toStrings(List<Integer> input) {
        List<String> out = new ArrayList<>();
        for (Integer v : input) {
            out.add(String.valueOf(v));
        }
        return out;
    }

    private static Map<String, Integer> multiset(List<String> values) {
        Map<String, Integer> m = new HashMap<>();
        for (String v : values) {
            m.merge(v, 1, Integer::sum);
        }
        return m;
    }
}
