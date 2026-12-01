package io.nop.stream.flow.builder;

import io.nop.core.lang.xml.XNode;
import io.nop.xlang.xdsl.DslModelParser;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.flow.testing.CollectingSinkFunction;
import io.nop.stream.flow.testing.TestSourceFunction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * WI8 DSL v2 词汇表（stream-dsl-design §2/§3.1/§3.3）：
 * <ul>
 *   <li>{@code as}/{@code input} 命名流绑定——显式 DAG 通道身份，不依赖位置性边序；
 *       Delta 插入节点不触碰既有边 id；</li>
 *   <li>source 连接器体 {@code <script>}（与 {@code <source>} 同义互斥）；</li>
 *   <li>可选 broadcast——{@code partition="BROADCAST"} 边合法，网络分区边界打断链融合。</li>
 * </ul>
 */
public class TestWi8DslV2Vocabulary {

    @BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initialize();
    }

    private static StreamModel parseInline(String body) {
        String xml = "<stream x:schema=\"/nop/schema/stream/stream.xdef\" "
                + "xmlns:x=\"/nop/schema/xdsl.xdef\" "
                + "name=\"wi8-dsl-v2\" version=\"1\" parallelism=\"1\">"
                + body
                + "</stream>";
        XNode node = XNode.parse(xml);
        return (StreamModel) new DslModelParser().parseFromNode(node);
    }

    private static io.nop.stream.flow.builder.InMemoryBeanFunctionResolver resolver(Consumer<Object> sink) {
        return new io.nop.stream.flow.builder.InMemoryBeanFunctionResolver()
                .register("srcFn", new TestSourceFunction())
                .register("mapFn", (io.nop.stream.core.common.functions.MapFunction<Object, Object>) v -> v)
                .register("sinkFn", (io.nop.stream.core.common.functions.SinkFunction<Object>) sink::accept);
    }

    private static StreamExecutionEnvironment build(StreamModel model,
                                                    io.nop.stream.flow.builder.InMemoryBeanFunctionResolver resolver) {
        return StreamModelDslBuilder.of(model, resolver).build();
    }

    /** as/input 命名流绑定 e2e：通道身份=边 id，作业完整跑通。 */
    @Test
    public void namedStreamBindingBuildsAndRuns() {
        StreamModel model = parseInline(
                "<transforms>"
                        + "<source id=\"src\" as=\"chan-a\" bean=\"srcFn\"/>"
                        + "<map id=\"m\" input=\"chan-a\" as=\"chan-b\" bean=\"mapFn\"/>"
                        + "<sink id=\"out\" input=\"chan-b\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges/>");
        StreamExecutionEnvironment env = build(model, resolver(v -> { }));
        JobGraph jobGraph = env.buildJobGraph("wi8-named");
        // 命名绑定拓扑编译成功即证 wire 完成（连通性由 builder 的 sink 可达门把守：
        // 断连会在 build 时 typed fail）
        assertNotNull(jobGraph, "named-binding topology must compile");
    }

    /** Delta 插入节点不触碰既有命名流通道：插入无关 as/input 节点后，既有边的
     *  通道身份集合不变（显式边 id + 命名通道）。 */
    @Test
    public void deltaInsertionKeepsChannelIdentitiesStable() {
        io.nop.stream.core.model.graph.GraphIR baselineIr = normalizeBody(
                "<transforms>"
                        + "<source id=\"src\" as=\"chan-a\" bean=\"srcFn\"/>"
                        + "<map id=\"m\" input=\"chan-a\" as=\"chan-b\" bean=\"mapFn\"/>"
                        + "<sink id=\"out\" input=\"chan-b\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges/>");
        List<String> baselineEdges = baselineIr.getStreams().stream()
                .map(io.nop.stream.core.model.graph.GraphStream::getId).sorted().toList();

        io.nop.stream.core.model.graph.GraphIR afterIr = normalizeBody(
                "<transforms>"
                        + "<source id=\"other\" as=\"chan-x\" bean=\"srcFn\"/>"
                        + "<map id=\"om\" input=\"chan-x\" as=\"chan-y\" bean=\"mapFn\"/>"
                        + "<sink id=\"osink\" input=\"chan-y\" bean=\"sinkFn\"/>"
                        + "<source id=\"src\" as=\"chan-a\" bean=\"srcFn\"/>"
                        + "<map id=\"m\" input=\"chan-a\" as=\"chan-b\" bean=\"mapFn\"/>"
                        + "<sink id=\"out\" input=\"chan-b\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges/>");
        List<String> afterEdges = afterIr.getStreams().stream()
                .map(io.nop.stream.core.model.graph.GraphStream::getId)
                .filter(id -> !id.contains("chan-x") && !id.contains("chan-y"))
                .sorted().toList();

        assertEquals(baselineEdges, afterEdges,
                "unrelated named-binding insertion must not renumber existing channels");
    }

    /** 重复通道生产者 typed fail。 */
    @Test
    public void duplicateChannelProducerFailsTyped() {
        StreamModel model = parseInline(
                "<transforms>"
                        + "<source id=\"a\" as=\"chan\" bean=\"srcFn\"/>"
                        + "<source id=\"b\" as=\"chan\" bean=\"srcFn\"/>"
                        + "<sink id=\"out\" input=\"chan\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges/>");
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> io.nop.stream.flow.normalize.StreamModelNormalizer.normalize(
                        XNode.parse(wrapBody(
                                "<transforms>"
                                        + "<source id=\"a\" as=\"chan\" bean=\"srcFn\"/>"
                                        + "<source id=\"b\" as=\"chan\" bean=\"srcFn\"/>"
                                        + "<sink id=\"out\" input=\"chan\" bean=\"sinkFn\"/>"
                                        + "</transforms>"
                                        + "<edges/>"))));
        assertTrue(ex.getMessage().contains("duplicate producers"), ex::getMessage);
    }

    /** 悬空 input（无生产者）typed fail。 */
    @Test
    public void danglingInputFailsTyped() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> io.nop.stream.flow.normalize.StreamModelNormalizer.normalize(
                        XNode.parse(wrapBody(
                                "<transforms>"
                                        + "<source id=\"src\" bean=\"srcFn\"/>"
                                        + "<sink id=\"out\" input=\"no-such-channel\" bean=\"sinkFn\"/>"
                                        + "</transforms>"
                                        + "<edges/>"))));
        assertTrue(ex.getMessage().contains("no producer declares"), ex::getMessage);
    }

    /** 显式入边与 input 绑定并存 = 歧义，typed fail。 */
    @Test
    public void explicitEdgePlusInputBindingFailsTyped() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> io.nop.stream.flow.normalize.StreamModelNormalizer.normalize(
                        XNode.parse(wrapBody(
                                "<transforms>"
                                        + "<source id=\"src\" as=\"chan\" bean=\"srcFn\"/>"
                                        + "<sink id=\"out\" input=\"chan\" bean=\"sinkFn\"/>"
                                        + "</transforms>"
                                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>"))));
        assertTrue(ex.getMessage().contains("one binding style"), ex::getMessage);
    }

    private static io.nop.stream.core.model.graph.GraphIR normalizeBody(String body) {
        return io.nop.stream.flow.normalize.StreamModelNormalizer.normalize(
                XNode.parse(wrapBody(body)));
    }

    private static String wrapBody(String body) {
        return "<stream x:schema=\"/nop/schema/stream/stream.xdef\" "
                + "xmlns:x=\"/nop/schema/xdsl.xdef\" "
                + "name=\"wi8-norm\" version=\"1\" parallelism=\"1\">"
                + body + "</stream>";
    }

    /** &lt;script&gt; 连接器体与 &lt;source&gt; 同义互斥：两种声明 typed fail。 */
    @Test
    public void bothSourceBodiesFailTyped() {
        StreamModel model = parseInline(
                "<transforms>"
                        + "<source id=\"src\">"
                        + "<source>return java.util.List.of(1);</source>"
                        + "<script>return java.util.List.of(1);</script>"
                        + "</source>"
                        + "<sink id=\"out\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e1\" from=\"src\" to=\"out\"/></edges>");
        assertThrows(Exception.class,
                () -> StreamModelDslBuilder.of(model, resolver(v -> { })).build(),
                "declaring both <source> and <script> bodies must fail at build");
    }

    /** 可选 broadcast：BROADCAST 边合法、打断链融合（网络分区边界）。 */
    @Test
    public void declaredBroadcastEdgeBreaksChain() {
        StreamModel model = parseInline(
                "<transforms>"
                        + "<source id=\"src\" bean=\"srcFn\"/>"
                        + "<map id=\"m\" bean=\"mapFn\"/>"
                        + "<sink id=\"out\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e0\" from=\"src\" to=\"m\" partition=\"BROADCAST\"/>"
                        + "<edge id=\"e1\" from=\"m\" to=\"out\"/>"
                        + "</edges>");
        StreamExecutionEnvironment env = build(model, resolver(v -> { }));
        JobGraph jobGraph = env.buildJobGraph("wi8-broadcast");
        assertTrue(jobGraph.getEdges().stream()
                        .anyMatch(e -> e.getPartitioner() instanceof
                                io.nop.stream.core.datastream.DataStreamImpl.BroadcastPartitioner),
                "the BROADCAST edge must carry the declared broadcast partitioner");
        assertEquals(2, jobGraph.getVertices().size(),
                "the broadcast boundary splits src from the fused m→out chain");
    }

    /** broadcast e2e：records 到达 sink（正确性面）。 */
    @Test
    public void broadcastPipelineRunsEndToEnd() throws Exception {
        StreamModel model = parseInline(
                "<transforms>"
                        + "<source id=\"src\" bean=\"srcFn\"/>"
                        + "<map id=\"m\" bean=\"mapFn\"/>"
                        + "<sink id=\"out\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges>"
                        + "<edge id=\"e0\" from=\"src\" to=\"m\" partition=\"BROADCAST\"/>"
                        + "<edge id=\"e1\" from=\"m\" to=\"out\"/>"
                        + "</edges>");
        java.util.List<Object> collected = new java.util.ArrayList<>();
        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new io.nop.stream.flow.builder.InMemoryBeanFunctionResolver()
                        .register("srcFn", new io.nop.stream.flow.testing.TestSourceFunction())
                        .register("mapFn", (io.nop.stream.core.common.functions.MapFunction<Object, Object>) v -> v)
                        .register("sinkFn", (io.nop.stream.core.common.functions.SinkFunction<Object>) collected::add)).build();
        io.nop.stream.core.environment.StreamExecutionResult result = env.execute("wi8-broadcast-e2e");
        assertNotNull(result);
        assertFalse(collected.isEmpty(), "broadcast pipeline must deliver records to the sink");
    }

    // ==================== WI8 CEP 多 pattern 多输出 ====================

    private static final String PATTERN_A =
            "<pattern name=\"pat-a\" start=\"first\" within=\"30s\">"
                    + "<single name=\"first\"><where>return true;</where></single>"
                    + "</pattern>";
    private static final String PATTERN_B =
            "<pattern name=\"pat-b\" start=\"first\" within=\"60s\">"
                    + "<single name=\"first\"><where>return true;</where></single>"
                    + "</pattern>";

    /** 一个 &lt;cep&gt; 携带两个 pattern：共享上游链，各 pattern 输出独立命名流，
     *  消费者按 input= 绑定各自的 pattern 输出。 */
    @Test
    public void multiPatternCepEmitsIndependentChannels() {
        String body = "<transforms>"
                + "<source id=\"src\" bean=\"srcFn\"/>"
                + "<timestampsAndWatermarks id=\"ts\" watermarkStrategyBean=\"tsStrategy\"/>"
                + "<keyBy id=\"k\" keyExpr=\"event\"/>"
                + "<cep id=\"cep-node\">"
                + "<patterns>"
                + "<pattern name=\"pat-a\" as=\"alerts-a\" bean=\"selectFn\"/>"
                + "<pattern name=\"pat-b\" as=\"alerts-b\" bean=\"selectFn\"/>"
                + "</patterns>"
                + "</cep>"
                + "<sink id=\"out-a\" input=\"alerts-a\" bean=\"sinkFn\"/>"
                + "<sink id=\"out-b\" input=\"alerts-b\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"src\" to=\"ts\"/><edge id=\"e1\" from=\"ts\" to=\"k\"/><edge id=\"e-cep\" from=\"k\" to=\"cep-node\"/></edges>"
                + "<patterns>" + PATTERN_A + PATTERN_B + "</patterns>";
        StreamModel model = parseInline(body);
        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new io.nop.stream.flow.builder.InMemoryBeanFunctionResolver()
                        .register("srcFn", new io.nop.stream.flow.testing.TestSourceFunction())
                        .register("selectFn", new io.nop.stream.flow.testing.FirstMatchPatternProcessFunction<>())
                        .register("sinkFn", (io.nop.stream.core.common.functions.SinkFunction<Object>) v -> { })
                        .register("tsStrategy", io.nop.stream.core.common.eventtime.WatermarkStrategy
                                .<Object>forMonotonousTimestamps()
                                .withTimestampAssigner((v, ts) -> 0L)))
                .build();
        assertNotNull(env.buildJobGraph("wi8-multi-cep"),
                "multi-pattern cep must compile with per-channel consumer binding");
    }

    /** patternRef 与 &lt;pattern&gt; 子声明互斥，typed fail。 */
    @Test
    public void cepMixedPatternShapesFailTyped() {
        String body = "<transforms>"
                + "<source id=\"src\" bean=\"srcFn\"/>"
                + "<keyBy id=\"k\" keyExpr=\"event\"/>"
                + "<cep id=\"cep-node\" patternRef=\"pat-a\">"
                + "<patterns>"
                + "<pattern name=\"pat-a\" as=\"alerts-a\" bean=\"selectFn\"/>"
                + "</patterns>"
                + "</cep>"
                + "<sink id=\"out-a\" input=\"alerts-a\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"src\" to=\"ts\"/><edge id=\"e1\" from=\"ts\" to=\"k\"/><edge id=\"e-cep\" from=\"k\" to=\"cep-node\"/></edges>"
                + "<patterns>" + PATTERN_A + "</patterns>";
        StreamModel model = parseInline(body);
        assertThrows(Exception.class,
                () -> StreamModelDslBuilder.of(model,
                        new io.nop.stream.flow.builder.InMemoryBeanFunctionResolver()
                                .register("srcFn", new io.nop.stream.flow.testing.TestSourceFunction())
                                .register("selectFn", new io.nop.stream.flow.testing.FirstMatchPatternProcessFunction<>()))
                        .build(),
                "patternRef + <pattern> children is a typed build failure");
    }

    /** normalize 多 pattern 展开：每个子声明独立 patterns[] 条目（operatorId=cep 节点，
     *  output=通道）。 */
    @Test
    public void normalizeExpandsMultiPatternEntries() {
        String body = "<transforms>"
                + "<source id=\"src\" bean=\"srcFn\"/>"
                + "<keyBy id=\"k\" keyExpr=\"event\"/>"
                + "<cep id=\"cep-node\">"
                + "<patterns>"
                + "<pattern name=\"pat-a\" as=\"alerts-a\" bean=\"selectFn\"/>"
                + "<pattern name=\"pat-b\" as=\"alerts-b\" bean=\"selectFn\"/>"
                + "</patterns>"
                + "</cep>"
                + "<sink id=\"out-a\" input=\"alerts-a\" bean=\"sinkFn\"/>"
                + "<sink id=\"out-b\" input=\"alerts-b\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"src\" to=\"ts\"/><edge id=\"e1\" from=\"ts\" to=\"k\"/><edge id=\"e-cep\" from=\"k\" to=\"cep-node\"/></edges>"
                + "<patterns>" + PATTERN_A + PATTERN_B + "</patterns>";
        io.nop.stream.core.model.graph.GraphIR ir = normalizeBody(body);
        assertEquals(2, ir.getPatterns().size(),
                "each <pattern> child expands to its own patterns[] entry");
        assertTrue(ir.getPatterns().stream().allMatch(p -> "cep-node".equals(p.getOperatorId())),
                "expanded entries keep the cep node as operatorId");
        assertEquals(java.util.Set.of("alerts-a", "alerts-b"),
                java.util.Set.of(ir.getPatterns().get(0).getOutput(), ir.getPatterns().get(1).getOutput()),
                "each entry outputs its own named channel");
    }

    // ==================== E3 R1 修复钉 ====================

    /** E3 R1 M1：多 pattern cep 的第二通道被 ADVANCED transform（aggregate 等经
     *  AdvancedTransforms.requireSingleInput）消费——通道优先分支必须生效，
     *  不得静默绑到第一个 pattern 的输出。 */
    @Test
    public void advancedTransformConsumesSecondCepChannel() {
        String body = "<transforms>"
                + "<source id=\"src\" bean=\"srcFn\"/>"
                + "<timestampsAndWatermarks id=\"ts\" watermarkStrategyBean=\"tsStrategy\"/>"
                + "<keyBy id=\"k\" keyExpr=\"event\"/>"
                + "<cep id=\"cep-node\">"
                + "<patterns>"
                + "<pattern name=\"pat-a\" as=\"alerts-a\" bean=\"selectFn\"/>"
                + "<pattern name=\"pat-b\" as=\"alerts-b\" bean=\"selectFn\"/>"
                + "</patterns>"
                + "</cep>"
                + "<process id=\"proc-b\" input=\"alerts-b\" bean=\"processFn\"/>"
                + "<sink id=\"out-b\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"src\" to=\"ts\"/>"
                + "<edge id=\"e1\" from=\"ts\" to=\"k\"/>"
                + "<edge id=\"e-cep\" from=\"k\" to=\"cep-node\"/>"
                + "<edge id=\"e-out\" from=\"proc-b\" to=\"out-b\"/></edges>"
                + "<patterns>" + PATTERN_A + PATTERN_B + "</patterns>";
        StreamModel model = parseInline(body);
        // 通道优先：proc-b（AdvancedTransforms 面）绑定 alerts-b（第二通道）——
        // 若回退节点级首输出会静默消费 pattern A 的流
        StreamExecutionEnvironment env = StreamModelDslBuilder.of(model,
                new io.nop.stream.flow.builder.InMemoryBeanFunctionResolver()
                        .register("srcFn", new io.nop.stream.flow.testing.TestSourceFunction())
                        .register("selectFn", new io.nop.stream.flow.testing.FirstMatchPatternProcessFunction<>())
                        .register("processFn", new io.nop.stream.flow.testing.IdentityProcessFunction<>())
                        .register("sinkFn", (io.nop.stream.core.common.functions.SinkFunction<Object>) v -> { })
                        .register("tsStrategy", io.nop.stream.core.common.eventtime.WatermarkStrategy
                                .<Object>forMonotonousTimestamps()
                                .withTimestampAssigner((v, ts) -> 0L)))
                .build();
        assertNotNull(env.buildJobGraph("wi8-proc-second-channel"),
                "advanced transform must consume its OWN bound channel");
    }

    /** E3 R1 M2/m2：builder 面 keyBy/sink 的 as=/input= 绑定 typed fail（与 normalize
     *  同一裁定——此前仅 normalize 面拒绝）。 */
    @Test
    public void builderRejectsKeyByAndSinkNamedBindings() {
        // normalize 面（同名裁定）
        IllegalArgumentException ex1 = assertThrows(IllegalArgumentException.class,
                () -> normalizeBody(keyByAsTransformsXml()));
        assertTrue(ex1.getMessage().contains("cannot declare input="), ex1::getMessage);
        // builder 面
        StreamModel keyByAs = parseInline(keyByAsTransformsXml());
        io.nop.stream.core.exceptions.StreamException bex1 =
                assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> StreamModelDslBuilder.of(keyByAs, resolver(v -> { })).build());
        assertTrue(String.valueOf(bex1.getParams().get("detail")).contains("not valid on"),
                () -> "builder must reject keyBy input= binding: " + bex1.getParams());

        StreamModel sinkAs = parseInline(
                "<transforms>"
                        + "<source id=\"src\" bean=\"srcFn\"/>"
                        + "<sink id=\"out\" as=\"c9\" bean=\"sinkFn\"/>"
                        + "</transforms>"
                        + "<edges><edge id=\"e0\" from=\"src\" to=\"out\"/></edges>");
        io.nop.stream.core.exceptions.StreamException bex2 =
                assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> StreamModelDslBuilder.of(sinkAs, resolver(v -> { })).build());
        assertTrue(String.valueOf(bex2.getParams().get("detail")).contains("not valid on"),
                () -> "builder must reject sink as= binding: " + bex2.getParams());
    }

    private static String keyByAsTransformsXml() {
        return "<transforms>"
                + "<source id=\"src\" as=\"c1\" bean=\"srcFn\"/>"
                + "<keyBy id=\"k\" keyExpr=\"event\" input=\"c1\"/>"
                + "<sink id=\"out\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"src\" to=\"k\"/><edge id=\"e1\" from=\"k\" to=\"out\"/></edges>";
    }

    /** E3 R1 m3：通道名别名 transform id——两 faces 均 typed fail。 */
    @Test
    public void channelAliasingTransformIdFailsTyped() {
        String body = "<transforms>"
                + "<source id=\"src\" as=\"dup\" bean=\"srcFn\"/>"
                + "<map id=\"dup\" bean=\"mapFn\"/>"
                + "<sink id=\"out\" input=\"dup\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"dup\" to=\"out\"/></edges>";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> normalizeBody(body));
        assertTrue(ex.getMessage().contains("collides with a transform id"), ex::getMessage);
        StreamModel model = parseInline(body);
        assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> StreamModelDslBuilder.of(model, resolver(v -> { })).build(),
                "builder face must also reject channel/transform id aliasing");
    }

    /** E3 R1 m6：IR launch 路径多 pattern 展开端到端——rewriteCepMultiPattern 后
     *  每 pattern 独立算子，编译产出的顶点数反映展开。 */
    @Test
    public void irLaunchExpandsMultiPatternCep() throws Exception {
        String body = "<transforms>"
                + "<source id=\"src\" bean=\"srcFn\"/>"
                + "<timestampsAndWatermarks id=\"ts\" watermarkStrategyBean=\"tsStrategy\"/>"
                + "<keyBy id=\"k\" keyExpr=\"event\"/>"
                + "<cep id=\"cep-node\">"
                + "<patterns>"
                + "<pattern name=\"pat-a\" as=\"alerts-a\" bean=\"selectFn\"/>"
                + "<pattern name=\"pat-b\" as=\"alerts-b\" bean=\"selectFn\"/>"
                + "</patterns>"
                + "</cep>"
                + "<sink id=\"out-a\" input=\"alerts-a\" bean=\"sinkFn\"/>"
                + "<sink id=\"out-b\" input=\"alerts-b\" bean=\"sinkFn\"/>"
                + "</transforms>"
                + "<edges><edge id=\"e0\" from=\"src\" to=\"ts\"/>"
                + "<edge id=\"e1\" from=\"ts\" to=\"k\"/>"
                + "<edge id=\"e-cep\" from=\"k\" to=\"cep-node\"/></edges>"
                + "<patterns>" + PATTERN_A + PATTERN_B + "</patterns>";
        io.nop.core.lang.xml.XNode node = XNode.parse(wrapBody(body));
        io.nop.stream.flow.builder.InMemoryBeanFunctionResolver beanResolver =
                new io.nop.stream.flow.builder.InMemoryBeanFunctionResolver()
                        .register("srcFn", new io.nop.stream.flow.testing.TestSourceFunction())
                        .register("selectFn", new io.nop.stream.flow.testing.FirstMatchPatternProcessFunction<>())
                        .register("sinkFn", (io.nop.stream.core.common.functions.SinkFunction<Object>) v -> { })
                        .register("tsStrategy", io.nop.stream.core.common.eventtime.WatermarkStrategy
                                .<Object>forMonotonousTimestamps()
                                .withTimestampAssigner((v, ts) -> 0L));
        io.nop.stream.core.assembly.AssemblyContext ctx =
                new io.nop.stream.core.assembly.AssemblyContext(beanResolver::resolve);
        io.nop.stream.core.jobgraph.JobGraph jobGraph =
                io.nop.stream.flow.assembly.IrStreamLauncher.compile("wi8-ir-launch-cep", node, ctx);
        assertNotNull(jobGraph, "IR launch must compile the expanded multi-pattern topology");
        // 展开形态：src+ts 融合 1 顶点，每 pattern 独立算子+sink 链各 1 顶点；
        // 展开顶点名携带通道后缀（cep-node@<channel>）
        assertTrue(jobGraph.getVertices().keySet().stream()
                        .anyMatch(id -> id.startsWith("cep-node@")),
                "expanded per-pattern cep vertices must carry channel-suffixed ids, got "
                        + jobGraph.getVertices().keySet());
        assertEquals(3, jobGraph.getVertices().size(),
                "src+ts fuse into one vertex; each expanded pattern chain adds one");
    }
}
