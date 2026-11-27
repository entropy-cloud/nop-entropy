package io.nop.stream.flow.assembly;

import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.task.SubtaskTask;
import io.nop.stream.core.execution.task.TaskExecutor;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.cep.PatternStream;
import io.nop.stream.cep.pattern.Pattern;
import io.nop.stream.cep.model.CepPatternModel;
import io.nop.stream.cep.model.builder.CepPatternBuilder;
import io.nop.stream.cep.operator.CepOperator;
import io.nop.stream.cep.nfa.compiler.NFACompiler;
import io.nop.xlang.api.XLang;
import io.nop.xlang.xdsl.DslModelParser;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.nop.stream.core.common.typeinfo.UnknownTypeInformation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI6 S-D3: CEP dual-run — the same single-pattern alert pipeline runs on the legacy
 * CEP.pattern DataStream path and the IR cep-node path (pattern XML bound through the
 * production DslModelParser → CepPatternModel → Pattern chain; the operator constructs
 * exactly as the keyed PatternStreamBuilder path). Committed alerts must agree as
 * multisets.
 */
class TestIrPathCepEquivalence {

    @org.junit.jupiter.api.BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @org.junit.jupiter.api.AfterAll
    static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private static final String PATTERN_XML =
            "<pattern name=\"p1\" start=\"s1\">" +
            "  <single name=\"s1\">" +
            "    <where>return event.intValue() > 100;</where>" +
            "  </single>" +
            "</pattern>";

    private static final List<Integer> INPUT = buildInput();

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

    private static Map<String, Integer> multiset(List<String> values) {
        Map<String, Integer> m = new HashMap<>();
        for (String v : values) {
            m.merge(v, 1, Integer::sum);
        }
        return m;
    }

    private static List<Integer> buildInput() {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            out.add(50 + i * 10); // 50..340; amounts > 100 fire alerts
        }
        return out;
    }

    /** The shared select bean: one alert per matched sequence. */
    public static class AlertSelect
            extends io.nop.stream.cep.functions.PatternProcessFunction<Integer, String> {
        private static final long serialVersionUID = 1L;

        @Override
        public void processMatch(Map<String, List<Integer>> match, Context ctx,
                                 io.nop.stream.core.util.Collector<String> out) {
            List<Integer> seq = match.get("s1");
            if (seq != null) {
                for (Integer v : seq) {
                    out.collect("alert:" + v);
                }
            }
        }
    }

    private static Pattern<Integer, ?> buildPattern() throws Exception {
        XNode node = XNodeParser.instance().parseFromText(null, PATTERN_XML);
        DslModelParser parser = new DslModelParser();
        IXDefinition xdef = io.nop.xlang.xmeta.SchemaLoader.loadXDefinition(
                "/nop/schema/stream/pattern.xdef");
        CepPatternModel model = (CepPatternModel) parser.parseWithXDef(xdef, node);
        return new CepPatternBuilder().buildFromModel(model);
    }

    @Test
    void cepLegacyAndIrPathsProduceIdenticalAlerts() throws Exception {
        Pattern<Integer, ?> pattern = buildPattern();
        AlertSelect selectFn = new AlertSelect();

        // ---- legacy: CEP.pattern on a keyed DataStream
        List<String> legacy = Collections.synchronizedList(new ArrayList<>());
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        io.nop.stream.core.datastream.DataStream<Integer> source =
                env.fromCollection(INPUT)
                        .assignTimestampsAndWatermarks(
                                io.nop.stream.core.common.eventtime.WatermarkStrategy
                                        .<Integer>forMonotonousTimestamps()
                                        .withTimestampAssigner((v, ts) -> v.longValue()));
        io.nop.stream.core.datastream.KeyedStream<Integer, Integer> keyed =
                source.keyBy((KeySelector<Integer, Integer>) v -> 1);
        io.nop.stream.core.datastream.DataStream<Integer> typed = source;
        io.nop.stream.core.datastream.KeyedStream<Integer, Integer> keyed2 =
                typed.keyBy((KeySelector<Integer, Integer>) v -> 1);
        PatternStream<Integer> patternStream =
                io.nop.stream.cep.CEP.pattern((io.nop.stream.core.datastream.DataStream<Integer>) keyed2,
                        (Pattern<Integer, ?>) pattern);
        patternStream.process(selectFn,
                        (io.nop.stream.core.common.typeinfo.TypeInformation) UnknownTypeInformation.INSTANCE)
                .sink((SinkFunction<String>) legacy::add);
        env.execute("cep-legacy");

        // ---- IR: cep node resolved through the flow resolver
        List<String> ir = Collections.synchronizedList(new ArrayList<>());
        AssemblyContext ctx = new AssemblyContext(new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                switch (ref) {
                    case "cepSource":
                        return new IntListSource(INPUT);
                    case "tsStrategy":
                        return io.nop.stream.core.common.eventtime.WatermarkStrategy
                                .<Integer>forMonotonousTimestamps()
                                .withTimestampAssigner((v, ts) -> v.longValue());
                    case "keyConst":
                        return (KeySelector<Integer, Integer>) v -> 1;
                    case "alertSelect":
                        return new AlertSelect();
                    case "alertSink":
                        return (SinkFunction<String>) ir::add;
                    default:
                        throw new IllegalArgumentException("unknown ref " + ref);
                }
            }
        });
        ctx.patternXml("p1", PATTERN_XML);

        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("ts1", "timestamps-and-watermarks", n -> {
            n.getParams().put("watermarkStrategyBean", "tsStrategy");
            n.getParams().put("watermarkInterval", 200L);
        });
        b.operator("cep1", "cep", n -> {
            n.getParams().put("patternRef", "p1");
            n.getParams().put("bean", "alertSelect");
            io.nop.stream.core.model.graph.KeyingSpec keying =
                    new io.nop.stream.core.model.graph.KeyingSpec();
            keying.setKeyExpr("keyConst");
            n.setKeying(keying);
        });
        b.source("csrc", s -> {
            s.getParams().put("bean", "cepSource");
            s.getOutputs().add("raw");
        });
        b.sink("csink", s -> {
            s.getParams().put("bean", "alertSink");
            s.setInput("alerts");
        });
        b.stream("raw", "csrc", "ts1", st -> {
        });
        b.stream("tsd", "ts1", "cep1", st -> {
            io.nop.stream.core.model.graph.EdgePartitioning part =
                    new io.nop.stream.core.model.graph.EdgePartitioning();
            part.setType("HASH");
            part.setKeyExpr("keyConst");
            st.setPartitioning(part);
        });
        b.stream("alerts", "cep1", "csink", st -> {
        });
        GraphIR irGraph = b.build();
        JobGraph jobGraph = new IrJobGraphCompiler(irGraph, ctx)
                .registerKindResolver("cep", FlowKindResolvers.flowResolvers().get("cep"))
                .compile("cep-ir");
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
                    throw new IllegalStateException("IR cep subtask failed: " + task.getError(),
                            task.getError());
                }
            }
        } finally {
            executor.cancelSubtasks(10_000);
            executor.shutdownNow();
            plan.closeBufferPool();
        }

        assertEquals(multiset(legacy), multiset(ir),
                "committed alerts must agree across compile paths: legacy=" + legacy
                        + " ir=" + ir);
        assertTrue(legacy.size() >= 24, "legacy precondition: amounts > 100 fired alerts, got "
                + legacy.size());
    }
}
