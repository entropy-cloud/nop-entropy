package io.nop.stream.flow.normalize;

import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphStream;
import io.nop.stream.core.exceptions.StreamException;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI3 规范化编译器 pins（design §3.2 归一化规则表）：
 * 1. canonical form——同一语义的等价 DSL 写法（keyBy 顶点 vs 边 partition HASH）
 *    normalize 结果逐字节相同；
 * 2. 注册表内联（windowingStrategies/aggregators/joins）无引用残留；
 * 3. keyBy 顶点摊平（HASH 边 + 下游 keying），keyBy 不成为节点；
 * 4. sink 提交协议显式声明化（consistencyCapability → commitProtocol、
 *    checkpointParticipants → participant）；
 * 5. 列表按 id 排序（写序无关）；
 * 6. sql/sqlTransform fail-fast（WI9 之前的显式拒绝，无静默跳过）。
 */
class TestStreamModelNormalizer {

    @org.junit.jupiter.api.BeforeAll
    static void initCore() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    private static XNode parseXml(String xml) {
        return XNodeParser.instance().parseFromText(null, xml);
    }

    private static final String KEYBY_VERTEX_FORM = """
            <stream name="t" version="0" parallelism="1" watermarkInterval="200">
              <transforms>
                <source id="src" parallelism="1">
                  <source><![CDATA[ctx.emit(1)]]></source>
                </source>
                <keyBy id="k1" keyExpr="event.key"/>
                <map id="m1" parallelism="2">
                  <source><![CDATA[event + 1]]></source>
                </map>
                <sink id="out">
                  <source><![CDATA[collect(event)]]></source>
                </sink>
              </transforms>
              <edges>
                <edge id="e1" from="src" to="k1"/>
                <edge id="e2" from="k1" to="m1"/>
                <edge id="e3" from="m1" to="out"/>
              </edges>
            </stream>
            """;

    private static final String EDGE_PARTITION_FORM = """
            <stream name="t" version="0" parallelism="1" watermarkInterval="200">
              <transforms>
                <source id="src" parallelism="1">
                  <source><![CDATA[ctx.emit(1)]]></source>
                </source>
                <map id="m1" parallelism="2">
                  <source><![CDATA[event + 1]]></source>
                </map>
                <sink id="out">
                  <source><![CDATA[collect(event)]]></source>
                </sink>
              </transforms>
              <edges>
                <edge id="e1" from="src" to="m1"/>
                <edge id="e3" from="m1" to="out"/>
              </edges>
            </stream>
            """;

    /** pin 1: keyBy 顶点与边 partition 是同一语义 → canonical JSON 逐字节相同。 */
    @Test
    void keyByVertexAndEdgePartitionAreByteIdentical() {
        // 顶点形态摊平后：e1(src→k1 的上游边)改写为 e1(src→m1, HASH key)
        GraphIR vertexForm = StreamModelNormalizer.normalize(parseXml(KEYBY_VERTEX_FORM));

        // 边形态等价构造：e1 直接是 src→m1 HASH 边
        String edgeFormXml = EDGE_PARTITION_FORM.replace(
                "<edge id=\"e1\" from=\"src\" to=\"m1\"/>",
                "<edge id=\"e1\" from=\"src\" to=\"m1\" partition=\"HASH\" keyExpr=\"event.key\"/>");
        GraphIR edgeForm = StreamModelNormalizer.normalize(parseXml(edgeFormXml));

        assertEquals(edgeForm.toCanonicalJson(), vertexForm.toCanonicalJson(),
                "keyBy vertex and HASH-partitioned edge are the same semantics — "
                        + "normalize must produce byte-identical IR");
    }

    /** WI6 keyBy 扇出 canonical 契约：扇出按 downstream 节点 id 排序（首边保留
     * 原 id），声明边序重排不改变 canonical JSON；X→keyBy 物理边的边级元数据
     * 完整保留到全部派生边；keyBy→consumer 边上的边级元数据 typed fail。 */
    @Test
    void keyByFanOutIsCanonicalAndMetadataIsPreserved() {
        String fanOutXml = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src">
                      <source><![CDATA[ctx.emit(1)]]></source>
                    </source>
                    <keyBy id="k1" keyExpr="event.key"/>
                    <map id="mB" parallelism="1"><source><![CDATA[event]]></source></map>
                    <map id="mA" parallelism="1"><source><![CDATA[event]]></source></map>
                    <sink id="outB"><source><![CDATA[collect(event)]]></source></sink>
                    <sink id="outA"><source><![CDATA[collect(event)]]></source></sink>
                  </transforms>
                  <edges>
                    <edge id="e1" from="src" to="k1" outputTag="tagA"/>
                    <edge id="e2" from="k1" to="mB"/>
                    <edge id="e3" from="k1" to="mA"/>
                    <edge id="e4" from="mB" to="outB"/>
                    <edge id="e5" from="mA" to="outA"/>
                  </edges>
                </stream>
                """;
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(fanOutXml));

        var byId = new java.util.HashMap<String, io.nop.stream.core.model.graph.GraphStream>();
        ir.getStreams().forEach(s -> byId.put(s.getId(), s));
        assertEquals("mA", byId.get("e1").getToOperator(),
                "first fan-out edge (original id) targets the smallest downstream id");
        assertEquals("mB", byId.get("e1@mB").getToOperator(),
                "derived edge id = original id + @ + downstream id");
        for (String id : new String[]{"e1", "e1@mB"}) {
            // FDP-6 (Phase 3): flow-control attrs are keep-reject on every edge —
            // metadata preservation is pinned with outputTag instead
            assertEquals("tagA", byId.get(id).getOutputTag(),
                    "edge metadata must be preserved on derived edge " + id);
            assertEquals("HASH", byId.get(id).getPartitioning().getType());
            assertEquals("event.key", byId.get(id).getPartitioning().getKeyExpr());
        }

        String reordered = fanOutXml.replace(
                "<edge id=\"e2\" from=\"k1\" to=\"mB\"/>\n                    <edge id=\"e3\" from=\"k1\" to=\"mA\"/>",
                "<edge id=\"e3\" from=\"k1\" to=\"mA\"/>\n                    <edge id=\"e2\" from=\"k1\" to=\"mB\"/>");
        GraphIR ir2 = StreamModelNormalizer.normalize(parseXml(reordered));
        assertEquals(ir.toCanonicalJson(), ir2.toCanonicalJson(),
                "declaring the keyBy→consumer edges in a different order must not "
                        + "change the canonical JSON");

        String ambiguous = fanOutXml.replace(
                "<edge id=\"e2\" from=\"k1\" to=\"mB\"/>",
                "<edge id=\"e2\" from=\"k1\" to=\"mB\" outputTag=\"7\"/>");
        StreamException ex = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(ambiguous)));
        assertTrue(ex.getMessage().contains("outputTag"));
    }

    /** pin 3: keyBy 不成为节点；下游节点获得 keying；合并边分区为 HASH。 */
    @Test
    void keyByIsFlattenedIntoEdgeAndKeying() {
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(KEYBY_VERTEX_FORM));

        assertTrue(ir.getOperators().stream().noneMatch(n -> "keyBy".equals(n.getKind())),
                "keyBy must never become an IR node");
        assertEquals(1, ir.getOperators().size(), "only map remains as an operator");
        GraphNode map = ir.getOperators().get(0);
        assertEquals("m1", map.getId());
        assertNotNull(map.getKeying(), "downstream of keyBy carries the keying spec");
        assertEquals("event.key", map.getKeying().getKeyExpr());

        GraphStream merged = ir.getStreams().stream()
                .filter(s -> s.getToOperator().equals("m1")).findFirst().orElse(null);
        assertNotNull(merged);
        assertEquals("HASH", merged.getPartitioning().getType());
        assertEquals("event.key", merged.getPartitioning().getKeyExpr());
        assertEquals("src", merged.getFromOperator(), "keyBy hop collapsed to upstream edge");
    }

    /**
     * keyBy 扇出（S1 形态：kb-enriched → 两条 CEP 分支）：上游边按 keyBy 出边展开为
     * 每下游一条 HASH 摊平边；首个展开边保留原边 id，后续 = 原id + "@" + 下游 id；
     * 每个下游节点各自持有 keying。不支持的扇出 fail-fast 已被确定性展开取代。
     */
    @Test
    void keyByFanOutExpandsIntoPerDownstreamHashEdges() {
        String xml = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src" parallelism="1">
                      <source><![CDATA[ctx.emit(1)]]></source>
                    </source>
                    <keyBy id="k1" keyExpr="event.key"/>
                    <filter id="f1" parallelism="2">
                      <source><![CDATA[event != null]]></source>
                    </filter>
                    <map id="m1" parallelism="2">
                      <source><![CDATA[event + 1]]></source>
                    </map>
                    <sink id="out">
                      <source><![CDATA[collect(event)]]></source>
                    </sink>
                  </transforms>
                  <edges>
                    <edge id="e1" from="src" to="k1"/>
                    <edge id="e2" from="k1" to="f1"/>
                    <edge id="e2b" from="k1" to="m1"/>
                    <edge id="e3" from="f1" to="out"/>
                  </edges>
                </stream>
                """;
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(xml));

        assertTrue(ir.getOperators().stream().noneMatch(n -> "keyBy".equals(n.getKind())),
                "keyBy must never become an IR node");
        // keyBy k1 不成为节点；f1/m1 各持有 keying
        for (String id : new String[]{"f1", "m1"}) {
            GraphNode n = ir.getOperators().stream().filter(x -> x.getId().equals(id))
                    .findFirst().orElseThrow();
            assertNotNull(n.getKeying(), id + " downstream of keyBy carries keying");
            assertEquals("event.key", n.getKeying().getKeyExpr());
        }
        // 展开边：e1(src→f1, HASH) + e1@m1(src→m1, HASH)
        GraphStream toF1 = ir.getStreams().stream().filter(s -> s.getToOperator().equals("f1"))
                .findFirst().orElseThrow();
        assertEquals("e1", toF1.getId());
        assertEquals("HASH", toF1.getPartitioning().getType());
        assertEquals("event.key", toF1.getPartitioning().getKeyExpr());
        GraphStream toM1 = ir.getStreams().stream().filter(s -> s.getToOperator().equals("m1"))
                .findFirst().orElseThrow();
        assertEquals("e1@m1", toM1.getId());
        assertEquals("HASH", toM1.getPartitioning().getType());
        assertEquals("event.key", toM1.getPartitioning().getKeyExpr());
        // e2/e2b（keyBy 出边）被丢弃，不产生流
        assertTrue(ir.getStreams().stream().noneMatch(s ->
                        s.getId().equals("e2") || s.getId().equals("e2b")),
                "keyBy outgoing edges are absorbed into the expanded upstream edges");
    }

    /** pin 2: window strategyRef + 子元素覆盖 → 全量内联，无引用残留。 */
    @Test
    void windowStrategyInlinedWithoutReference() {
        String xml = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <windowingStrategies>
                    <strategy strategyId="tumble10" windowFnId="TUMBLE" duration="10s"
                              allowedLateness="0" accumulationMode="DISCARDING" emit="CLOSE"/>
                  </windowingStrategies>
                  <transforms>
                    <source id="src"><source><![CDATA[ctx.emit(1)]]></source></source>
                    <window id="w1" strategyRef="tumble10">
                      <allowedLateness>5000</allowedLateness>
                    </window>
                    <reduce id="r1"><source><![CDATA[event]]></source></reduce>
                    <sink id="out"><source><![CDATA[collect(event)]]></source></sink>
                  </transforms>
                  <edges>
                    <edge id="e1" from="src" to="w1"/>
                    <edge id="e2" from="w1" to="r1"/>
                    <edge id="e3" from="r1" to="out"/>
                  </edges>
                </stream>
                """;
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(xml));
        // <window> 是虚拟构建点：不成为节点，其内联 WindowSpec 绑定到消费者 r1
        assertTrue(ir.getOperators().stream().noneMatch(n -> n.getId().equals("w1")),
                "virtual window build point must not become an operator");
        GraphNode consumer = ir.getOperators().stream()
                .filter(n -> n.getId().equals("r1")).findFirst().orElseThrow();
        assertNotNull(consumer.getWindow());
        assertEquals("TUMBLE", consumer.getWindow().getType());
        assertEquals("10s", consumer.getWindow().getConfig().get("duration"));
        assertEquals(5000L, consumer.getWindow().getAllowedLatenessMs(),
                "child override wins over the registry value");
        assertEquals("CLOSE", consumer.getWindow().getEmit());
        String json = io.nop.core.lang.json.JsonTool.serialize(consumer, false);
        assertFalse(json.contains("strategyRef") || json.contains("tumble10"),
                "no registry reference may survive inlining");
    }

    /** pin 4: sink commit protocol declared, participant flag from checkpointParticipants. */
    @Test
    void sinkCommitProtocolAndParticipantDeclared() {
        String xml = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src"><source><![CDATA[ctx.emit(1)]]></source></source>
                    <sink id="out" consistencyCapability="TWO_PHASE_COMMIT">
                      <source><![CDATA[collect(event)]]></source>
                    </sink>
                    <cep id="cep1" patternRef="p1"/>
                  </transforms>
                  <checkpointParticipants>
                    <participant value="out"/>
                    <participant value="cep1"/>
                  </checkpointParticipants>
                  <edges>
                    <edge id="e1" from="src" to="out"/>
                  </edges>
                </stream>
                """;
        // pattern p1 missing → the cep node fails; use a well-formed model instead
        // (FDP-9: the participant declaration must go with the removed cep node —
        // a participant id without an existing transform is a typed reject now)
        xml = xml.replace("<cep id=\"cep1\" patternRef=\"p1\"/>", "");
        xml = xml.replace("<participant value=\"cep1\"/>", "");
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(xml));

        var sink = ir.getSinks().get(0);
        assertTrue(sink.isParticipant(), "sink named in checkpointParticipants is a participant");
        assertEquals("two-phase-commit", sink.getCommitProtocol(),
                "commit protocol must be an explicit IR declaration, not runtime probing");
        assertEquals("e1", sink.getInput(), "single incoming edge becomes the sink input");
    }

    /** pin 5: operator/stream order is id-sorted regardless of DSL write order. */
    @Test
    void listsSortedByIdRegardlessOfWriteOrder() {
        String a = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src"><source><![CDATA[ctx.emit(1)]]></source></source>
                    <map id="zz"><source><![CDATA[event]]></source></map>
                    <map id="aa"><source><![CDATA[event]]></source></map>
                    <sink id="out"><source><![CDATA[collect(event)]]></source></sink>
                  </transforms>
                  <edges>
                    <edge id="e1" from="src" to="zz"/>
                    <edge id="e2" from="zz" to="aa"/>
                    <edge id="e3" from="aa" to="out"/>
                  </edges>
                </stream>
                """;
        String b = a.replace(
                "<map id=\"zz\"><source><![CDATA[event]]></source></map>\n    <map id=\"aa\"><source><![CDATA[event]]></source></map>",
                "<map id=\"aa\"><source><![CDATA[event]]></source></map>\n    <map id=\"zz\"><source><![CDATA[event]]></source></map>");
        GraphIR irA = StreamModelNormalizer.normalize(parseXml(a));
        GraphIR irB = StreamModelNormalizer.normalize(parseXml(b));
        assertEquals(irA.toCanonicalJson(), irB.toCanonicalJson(),
                "transform write order is not semantic — canonical form must be identical");
        List<String> ids = irA.getOperators().stream().map(n -> n.getId()).toList();
        assertEquals(List.of("aa", "zz"), ids, "operators sorted by id");
    }

    /** pin 6: sql / sqlTransform fail fast (WI9), never silently skipped. */
    @Test
    void sqlSurfacesFailFast() {
        String sqlModel = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <sql sinkBean="sinkBean"><source>SELECT 1</source></sql>
                </stream>
                """;
        // plan 2648 (F-flow-04): typed StreamException instead of bare UOE
        io.nop.stream.core.exceptions.StreamException e1 = assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(sqlModel)));
        assertTrue(e1.getMessage().contains("WI9"));

        String sqlTransformModel = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <sqlTransform id="s1"><source>SELECT 1</source></sqlTransform>
                  </transforms>
                </stream>
                """;
        io.nop.stream.core.exceptions.StreamException e2 = assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(sqlTransformModel)));
        assertTrue(e2.getMessage().contains("WI9"));
    }

    /** WI6 声明契约对齐：source/sink 的无消费面声明（outputType/inputType/
     * maxParallelism>0/负 rateLimit）normalize typed fail——不静默忽略。 */
    @Test
    void unsupportedEndpointDeclarationsFailFast() {
        String outputTypeModel = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src">
                      <source><![CDATA[ctx.emit(1)]]></source>
                      <outputType>java.lang.String</outputType>
                    </source>
                    <sink id="out">
                      <source><![CDATA[collect(event)]]></source>
                    </sink>
                  </transforms>
                  <edges><edge id="e1" from="src" to="out"/></edges>
                </stream>
                """;
        StreamException e1 = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(outputTypeModel)));
        assertTrue(e1.getMessage().contains("outputType"));

        String sinkInputTypeModel = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src">
                      <source><![CDATA[ctx.emit(1)]]></source>
                    </source>
                    <sink id="out">
                      <source><![CDATA[collect(event)]]></source>
                      <inputType>java.lang.String</inputType>
                    </sink>
                  </transforms>
                  <edges><edge id="e1" from="src" to="out"/></edges>
                </stream>
                """;
        StreamException e2 = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(sinkInputTypeModel)));
        assertTrue(e2.getMessage().contains("inputType"));

        String maxParallelismModel = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src" maxParallelism="4">
                      <source><![CDATA[ctx.emit(1)]]></source>
                    </source>
                    <sink id="out">
                      <source><![CDATA[collect(event)]]></source>
                    </sink>
                  </transforms>
                  <edges><edge id="e1" from="src" to="out"/></edges>
                </stream>
                """;
        StreamException e3 = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(maxParallelismModel)));
        assertTrue(e3.getMessage().contains("maxParallelism"));

        String negativeRateModel = """
                <stream name="t" version="0" parallelism="1" watermarkInterval="200">
                  <transforms>
                    <source id="src" rateLimitRowsPerSecond="-1">
                      <source><![CDATA[ctx.emit(1)]]></source>
                    </source>
                    <sink id="out">
                      <source><![CDATA[collect(event)]]></source>
                    </sink>
                  </transforms>
                  <edges><edge id="e1" from="src" to="out"/></edges>
                </stream>
                """;
        StreamException e4 = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(negativeRateModel)));
        assertTrue(e4.getMessage().contains("rateLimit"));
    }

    /** pure-function property: normalize twice — identical result. */
    @Test
    void normalizeIsDeterministic() {
        GraphIR first = StreamModelNormalizer.normalize(parseXml(KEYBY_VERTEX_FORM));
        GraphIR second = StreamModelNormalizer.normalize(parseXml(KEYBY_VERTEX_FORM));
        assertEquals(first.toCanonicalJson(), second.toCanonicalJson(),
                "normalize is a pure function — no hidden state");
    }

    /** real .stream.xml from the test VFS normalizes and round-trips. */
    @Test
    void realTestModelNormalizes() throws Exception {
        String path = "/nop/stream/test/test-reduce-pipeline.stream.xml";
        InputStream in = VirtualFileSystem.instance().getResource(path).getInputStream();
        assertNotNull(in, "test resource missing: " + path);
        String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(xml));
        assertFalse(ir.getSources().isEmpty(), "a real pipeline has sources");
        assertFalse(ir.getSinks().isEmpty(), "a real pipeline has sinks");
        // round-trip stable
        GraphIR parsed = GraphIR.parseCanonicalJson(ir.toCanonicalJson());
        assertEquals(ir.toCanonicalJson(), parsed.toCanonicalJson());
    }

    @Test
    public void sourceTableIdCanonicalization() throws Exception {
        // WI3 重开契约：非空 tableId 保留为 GraphSourceSpec.params.declaredTableId
        // (FDP-1, Phase 3: the key is unified with the assembly consumer
        // StreamJobBuilder.sourceProvider, which reads declaredTableId);
        // 空串与缺省归一一致（不占位）。
        String withId = "<stream name=\"t\" version=\"1\"><transforms>"
                + "<source id=\"s1\" name=\"S1\" bean=\"b\" tableId=\"db.orders\"/>"
                + "<sink id=\"o\" name=\"O\" bean=\"k\"/>"
                + "</transforms><edges>"
                + "<edge id=\"e0\" from=\"s1\" to=\"o\"/>"
                + "</edges></stream>";
        GraphIR kept = StreamModelNormalizer.normalize(parseXml(withId));
        assertEquals("db.orders", kept.getSources().get(0).getParams().get("declaredTableId"),
                "non-empty tableId preserved verbatim under the consumer key");

        String blankId = withId.replace("tableId=\"db.orders\"", "tableId=\"\"");
        String noId = withId.replace(" tableId=\"db.orders\"", "");
        GraphIR blank = StreamModelNormalizer.normalize(parseXml(blankId));
        GraphIR missing = StreamModelNormalizer.normalize(parseXml(noId));
        assertTrue(!blank.getSources().get(0).getParams().containsKey("declaredTableId"),
                "empty tableId must normalize to absent");
        assertTrue(!missing.getSources().get(0).getParams().containsKey("declaredTableId"),
                "absent tableId stays absent");
        // 空值与缺省归一一致（同一 IR，忽略输入差异）
        assertEquals(missing.toCanonicalJson(), blank.toCanonicalJson(),
                "empty and absent tableId produce byte-identical IR");
    }

    @Test
    public void testDAF5aNumericAttrParseFailsTypedWithAnchor() {
        // DA-F5a (plan 2026-11-29-3): a malformed numeric attribute fails with a
        // typed IllegalArgumentException carrying the attribute name, raw value
        // and source location — never a bare NumberFormatException.
        String xml = KEYBY_VERTEX_FORM.replace(
                "<source id=\"src\" parallelism=\"1\">",
                "<source id=\"src\" parallelism=\"1\" rateLimitRowsPerSecond=\"oops\">");
        StreamException ex = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(xml)));
        String msg = ex.getMessage();
        assertTrue(msg.contains("rateLimitRowsPerSecond"), "message names the attribute: " + msg);
        assertTrue(msg.contains("oops"), "message carries the raw value: " + msg);
        assertTrue(msg.contains("source") || msg.contains("at "), "message carries an anchor: " + msg);
        // The typed failure must wrap the parse failure as cause, not rethrow bare.
        assertTrue(ex.getCause() instanceof NumberFormatException,
                "cause is the NumberFormatException");
    }

    /**
     * FDP-13 (Phase 5): {@code <params>} on source/sink/custom has no execution
     * consumer in bean/xpl form — Path B (normalize) must typed-reject instead of
     * copying dead data into IR params (Path A builder typed-rejects at
     * failFastOnUnsupportedSourceConfig / failFastOnUnsupportedSinkConfig /
     * AdvancedTransforms <custom> guard).
     */
    @Test
    void declaredParamsTypedRejectOnSourceSinkCustom() {
        String baseXml = "<stream name=\"t\" version=\"1\"><transforms>"
                + "<source id=\"s1\" name=\"S1\" bean=\"b\"/>"
                + "<sink id=\"o\" name=\"O\" bean=\"k\"/>"
                + "</transforms><edges>"
                + "<edge id=\"e0\" from=\"s1\" to=\"o\"/>"
                + "</edges></stream>";

        String sourceParams = baseXml.replace(
                "<source id=\"s1\" name=\"S1\" bean=\"b\"/>",
                "<source id=\"s1\" name=\"S1\" bean=\"b\">"
                        + "<params><param name=\"topic\" defaultValue=\"demo\"/></params>"
                        + "</source>");
        StreamException exSource = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(sourceParams)));
        assertTrue(exSource.getMessage().contains("<source id=s1>")
                && exSource.getMessage().contains("<params>"),
                () -> exSource.getMessage());

        String sinkParams = baseXml.replace(
                "<sink id=\"o\" name=\"O\" bean=\"k\"/>",
                "<sink id=\"o\" name=\"O\" bean=\"k\">"
                        + "<params><param name=\"x\" defaultValue=\"1\"/></params>"
                        + "</sink>");
        StreamException exSink = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(sinkParams)));
        assertTrue(exSink.getMessage().contains("<sink id=o>")
                && exSink.getMessage().contains("<params>"),
                () -> exSink.getMessage());

        String customParams = "<stream name=\"t\" version=\"1\"><transforms>"
                + "<source id=\"s1\" name=\"S1\" bean=\"b\"/>"
                + "<custom id=\"c1\" name=\"C1\" customType=\"customBean\">"
                + "<params><param name=\"k\" defaultValue=\"v\"/></params>"
                + "</custom>"
                + "<sink id=\"o\" name=\"O\" bean=\"k\"/>"
                + "</transforms><edges>"
                + "<edge id=\"e0\" from=\"s1\" to=\"c1\"/>"
                + "<edge id=\"e1\" from=\"c1\" to=\"o\"/>"
                + "</edges></stream>";
        StreamException exCustom = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parseXml(customParams)));
        assertTrue(exCustom.getMessage().contains("<custom id=c1>")
                && exCustom.getMessage().contains("<params>"),
                () -> exCustom.getMessage());

        // An EMPTY <params/> declaration (no children) is inert and stays accepted —
        // the dead-data face only exists for declared children.
        String emptyParams = baseXml.replace(
                "<source id=\"s1\" name=\"S1\" bean=\"b\"/>",
                "<source id=\"s1\" name=\"S1\" bean=\"b\"><params/></source>");
        GraphIR ir = StreamModelNormalizer.normalize(parseXml(emptyParams));
        assertFalse(ir.getSources().isEmpty());
    }
}