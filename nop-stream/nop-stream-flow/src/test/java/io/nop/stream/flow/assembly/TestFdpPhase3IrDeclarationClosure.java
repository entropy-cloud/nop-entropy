package io.nop.stream.flow.assembly;

import io.nop.api.core.ioc.BeanContainer;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.BeanContainerBuilder;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.source.RateLimitedSourceFunction;
import io.nop.stream.flow.normalize.StreamModelNormalizer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2026-12-02 post-2597 Phase 3 regression pins (FDP-1 ~ FDP-10, FDP-14): every
 * declaration consumed on the IR path has a consumption/typed-reject pin at the
 * consumer face — never a silent fork between the DSL build path and the IR launch
 * path (design invariant 4: declared means consumed or typed-rejected).
 */
class TestFdpPhase3IrDeclarationClosure {

    private static IBeanContainerImplementor sqlContainer;

    @BeforeAll
    static void init() {
        // full initialization (not to IOC-1): the xpl scope-var access in the sideInput
        // bodies needs the complete runtime expression provider
        io.nop.core.initialize.CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        if (sqlContainer != null) {
            sqlContainer.stop();
            BeanContainer.registerInstance(null);
        }
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    // ==================== harness ====================

    private static XNode parse(String xml) {
        return XNodeParser.instance().parseFromText(null, xml);
    }

    private static final String XDEF = "x:schema=\"/nop/schema/stream/stream.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\"";

    private static AssemblyContext ctx(Map<String, Object> bindings) {
        return new AssemblyContext((ref, expectedType) -> {
            Object b = bindings.get(ref);
            if (b == null) {
                throw new IllegalArgumentException("no bean binding for " + ref);
            }
            if (!expectedType.isInstance(b)) {
                throw new IllegalArgumentException("bean " + ref + " does not implement "
                        + expectedType.getName());
            }
            return b;
        });
    }

    /** bounded source that stamps each record with an event timestamp (Number value or 0) */
    private static SourceFunction<Object> timestampedSource(List<Object> data) {
        return new SourceFunction<Object>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<Object> c) {
                for (Object v : data) {
                    long ts = v instanceof Number n ? n.longValue() : 0L;
                    c.collectWithTimestamp(v, ts);
                }
                c.emitWatermark(Long.MAX_VALUE);
            }

            @Override
            public void cancel() {
            }
        };
    }

    private static SourceFunction<Object> boundedSource(List<Object> data) {
        return new SourceFunction<Object>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<Object> c) {
                for (Object v : data) {
                    c.collect(v);
                }
            }

            @Override
            public void cancel() {
            }
        };
    }

    private static String streamBody(String transforms, String edges) {
        return "<stream " + XDEF + " name=\"fdp-p3\" version=\"1\">" + transforms
                + edges + "</stream>";
    }

    /** compile through the IR launch face; returns the compiled JobGraph's IR. */
    private static GraphIR compileIr(String xml, Map<String, Object> bindings) {
        var jobGraph = IrStreamLauncher.compile("fdp-p3", parse(xml), ctx(bindings));
        return jobGraph.getGraphIR();
    }

    /** compile through the IR launch face WITH the xdef-parsed compiled model. */
    @SuppressWarnings("unchecked")
    private static <T> T compileModel(String xml, Map<String, Object> bindings) {
        XNode node = parse(xml);
        var compiledModel = (io.nop.stream.flow.model.StreamModel)
                new io.nop.xlang.xdsl.DslModelParser().parseFromNode(node);
        return (T) IrStreamLauncher.compile("fdp-p3", node, compiledModel, ctx(bindings));
    }

    // ==================== FDP-1 ====================

    @Test
    void fdp1TableIdTravelsUnderTheAssemblyConsumerKey() {
        String xml = streamBody(
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src\" tableId=\"db.orders\"/>"
                        + "<sink id=\"o\" bean=\"sink\"/>"
                        + "</transforms>",
                "<edges><edge id=\"e1\" from=\"s1\" to=\"o\"/></edges>");
        GraphIR ir = compileIr(xml, new HashMap<>(Map.of(
                "src", boundedSource(List.of("a")),
                "sink", (SinkFunction<Object>) v -> {
                })));
        var spec = ir.getSources().get(0);
        assertEquals("db.orders", spec.getParams().get("declaredTableId"),
                "FDP-1: the declared tableId must ride the param key the assembly "
                        + "consumer (StreamJobBuilder.sourceProvider) reads");
        assertFalse(spec.getParams().containsKey("tableId"),
                "FDP-1: the dead 'tableId' key must not come back (single consumer key)");
    }

    // ==================== FDP-2 ====================

    @Test
    void fdp2BeanSourceRateLimitIsWrappedOnTheIrPath() {
        var spec = new io.nop.stream.core.model.graph.GraphSourceSpec();
        spec.setId("s1");
        spec.getParams().put("rateLimitRowsPerSecond", 5L);
        SourceFunction<Object> fn = boundedSource(List.of("a"));
        SourceFunction<Object> wrapped = io.nop.stream.core.assembly.StreamJobBuilder
                .wrapRateLimitDeclaration(spec, fn);
        assertTrue(wrapped instanceof RateLimitedSourceFunction,
                "FDP-2: the bean/xpl source branch must wrap the function with the "
                        + "engine-side token bucket (path-A semantics)");
        assertEquals(5L, ((RateLimitedSourceFunction<Object>) wrapped).getLimiter()
                .getRowsPerSecond(), "declared rows-per-second reaches the limiter");
        // 0/0 = unwrapped (no wrapper overhead), negative = typed reject
        var zeroSpec = new io.nop.stream.core.model.graph.GraphSourceSpec();
        zeroSpec.setId("s1");
        assertEquals(fn, io.nop.stream.core.assembly.StreamJobBuilder
                        .wrapRateLimitDeclaration(zeroSpec, fn),
                "0/0 declaration must not add a wrapper");
        var negSpec = new io.nop.stream.core.model.graph.GraphSourceSpec();
        negSpec.setId("s1");
        negSpec.getParams().put("rateLimitRowsPerSecond", -1L);
        StreamException ex = assertThrows(StreamException.class,
                () -> io.nop.stream.core.assembly.StreamJobBuilder
                        .wrapRateLimitDeclaration(negSpec, fn));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("must not be negative"),
                "negative rate-limit declaration is a typed reject");
    }

    // ==================== FDP-3 ====================

    private static final String SIDE_INPUT_DSL = streamBody(
            "<transforms>"
                    + "<source id=\"s1\" bean=\"src\"/>"
                    + "<map id=\"m1\"><source>return sideInputs['rate']['k'];</source></map>"
                    + "<sink id=\"o\" bean=\"sink\"/>"
                    + "</transforms>"
                    + "<sideInputs>"
                    + "<sideInput id=\"rate\" from=\"rateSupplier\" to=\"m1\" broadcast=\"true\"/>"
                    + "</sideInputs>",
            "<edges><edge id=\"e1\" from=\"s1\" to=\"m1\"/><edge id=\"e2\" from=\"m1\" to=\"o\"/></edges>");

    @Test
    void fdp3SideInputSnapshotIsMaterializedAndInjectedOnTheIrPath() throws Exception {
        List<Object> out = Collections.synchronizedList(new java.util.ArrayList<>());
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("src", boundedSource(List.of("v")));
        bindings.put("sink", (SinkFunction<Object>) out::add);
        bindings.put("rateSupplier", (Supplier<Map<String, Object>>) () -> Map.of("k", 42));
        XNode node = parse(SIDE_INPUT_DSL);
        var compiledModel = (io.nop.stream.flow.model.StreamModel)
                new io.nop.xlang.xdsl.DslModelParser().parseFromNode(node);
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        IrStreamLauncher.launch("fdp3", node, compiledModel, ctx(bindings), env);
        assertTrue(out.contains(42),
                "FDP-3: the xpl body must see the materialized sideInputs snapshot "
                        + "(Supplier invoked, frozen, injected as the sideInputs binding); got "
                        + out);
    }

    @Test
    void fdp3BeanFormTargetAndNonInjectedCompileAreTypedRejects() {
        // bean-form target: the snapshot could never reach the function
        String beanTarget = SIDE_INPUT_DSL.replace(
                "<map id=\"m1\"><source>return sideInputs['rate']['k'];</source></map>",
                "<map id=\"m1\" bean=\"src\"/>");
        var ex = assertThrows(StreamException.class,
                () -> compileModel(beanTarget, new HashMap<>(Map.of(
                        "src", boundedSource(List.of("a")),
                        "sink", (SinkFunction<Object>) v -> {
                        },
                        "rateSupplier", (Supplier<Map<String, Object>>) Map::of))));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("bean-form"),
                "FDP-3: bean-form sideInput target is a typed reject");
        // declarations-only compile cannot materialize the snapshot — explicit failure
        var ex2 = assertThrows(StreamException.class,
                () -> compileIr(SIDE_INPUT_DSL, new HashMap<>()));
        assertTrue(String.valueOf(ex2.getParams().get(ARG_DETAIL)).contains("declarations-only"),
                "FDP-3: declarations-only compile with <sideInputs> fails typed, "
                        + "never silently uninjected");
    }

    // ==================== FDP-4 ====================

    private static final String WINDOW_DSL_BODY = streamBody(
            "<transforms>"
                    + "<source id=\"s1\" bean=\"src\"/>"
                    + "<keyBy id=\"k1\" keyExpr=\"0\"/>"
                    + "<window id=\"w1\" strategyRef=\"ws1\"/>"
                    + "<aggregate id=\"agg\" bean=\"sumAgg\"/>"
                    + "<sink id=\"o\" bean=\"sink\"/>"
                    + "</transforms>"
                    + "<windowingStrategies>"
                    + "<strategy strategyId=\"ws1\" windowFnId=\"TUMBLE\" duration=\"60000\"%s/>"
                    + "</windowingStrategies>",
            "<edges>"
                    + "<edge id=\"e1\" from=\"s1\" to=\"k1\"/>"
                    + "<edge id=\"e2\" from=\"k1\" to=\"w1\"/>"
                    + "<edge id=\"e3\" from=\"w1\" to=\"agg\"/>"
                    + "<edge id=\"e4\" from=\"agg\" to=\"o\"/>"
                    + "</edges>");

    private static List<Object> runWindow(String strategyAttrs) throws Exception {
        List<Object> out = Collections.synchronizedList(new java.util.ArrayList<>());
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("src", timestampedSource(List.of(1, 2, 3, 4)));
        bindings.put("sumAgg", new io.nop.stream.flow.testing.SumAggregateFunction());
        bindings.put("sink", (SinkFunction<Object>) out::add);
        XNode node = parse(WINDOW_DSL_BODY.formatted(strategyAttrs));
        var compiledModel = (io.nop.stream.flow.model.StreamModel)
                new io.nop.xlang.xdsl.DslModelParser().parseFromNode(node);
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        IrStreamLauncher.launch("fdp4", node, compiledModel, ctx(bindings), env);
        return out;
    }

    @Test
    void fdp4TriggerIdCountTriggerIsConsumedOnTheIrPath() throws Exception {
        List<Object> out = runWindow(" triggerId=\"count:2\"");
        // count:2 fires the 60s window at every 2nd element: sums 1+2=3 and 3+4=7.
        // The path-B pre-fix hard-coded EventTimeTrigger → no fire without watermarks
        // (empty output).
        assertEquals(java.util.List.of(3, 7), out,
                "FDP-4: the declared triggerId drives the window fires on the IR path");
    }

    @Test
    void fdp4EvictorIdIsConsumedOnTheIrPath() throws Exception {
        List<Object> out = runWindow(" triggerId=\"count:3\" evictorId=\"count:1\"");
        // Eviction-at-fire semantics (Flink-aligned, identical on both build paths):
        // count:3 fires at the 3rd element with pane [1,2,3]; evictBefore(count:1)
        // prunes the fired pane to the newest record before aggregation -> sum = 3,
        // not the un-evicted 1+2+3=6 (and not the full-pane 1+2+3+4).
        assertEquals(java.util.List.of(3), out,
                "FDP-4: the declared evictorId prunes the fired pane on the IR path");
    }

    @Test
    void fdp4TriggerSlotMutualExclusionAndUnknownTriggerAreTypedRejects() {
        // WI37 parity: triggerId + emit=UPDATE compete for the same slot
        var ex = assertThrows(StreamException.class, () -> runWindow(" triggerId=\"count:2\" emit=\"UPDATE\""));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("trigger slot"),
                "FDP-4: trigger-slot mutual exclusion is enforced on the IR path");
        var ex2 = assertThrows(Exception.class, () -> runWindow(" triggerId=\"nope:9\""));
        assertTrue(String.valueOf(ex2.getMessage()).contains("nope:9"),
                "FDP-4: an unknown triggerId declaration is a typed reject, never a "
                        + "silent EventTimeTrigger fallback");
    }

    @Test
    void fdp4DeclaredEvictorWithoutLaunchBindingIsTypedReject() {
        // a normalized IR carries the evictorId config; compiling it without the
        // launch-face binding must fail typed, not silently never prune
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("src", boundedSource(List.of(1)));
        bindings.put("sumAgg", new io.nop.stream.flow.testing.SumAggregateFunction());
        bindings.put("sink", (SinkFunction<Object>) v -> {
        });
        bindings.put("0", new io.nop.stream.flow.builder.EvalActionKeySelector(
                io.nop.xlang.api.XLang.newCompileTool().allowUnregisteredScopeVar(true)
                        .compileSimpleExpr(null, "event")));
        XNode node = parse(WINDOW_DSL_BODY.formatted(" evictorId=\"count:1\""));
        GraphIR ir = StreamModelNormalizer.normalize(node);
        var compiler = new IrJobGraphCompiler(ir, ctx(bindings));
        var ex = assertThrows(StreamException.class, () -> compiler.compile("fdp4-unbound"));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("no evictor was bound"),
                "FDP-4: an unbound evictor declaration fails closed at assembly");
    }

    // ==================== FDP-5 ====================

    private static String joinBody(String joinSpecAttrs) {
        return streamBody(
                "<transforms>"
                        + "<source id=\"sl\" bean=\"leftSrc\"/>"
                        + "<source id=\"sr\" bean=\"rightSrc\"/>"
                        + "<join id=\"jn\" joinRef=\"j1\"/>"
                        + "<sink id=\"o\" bean=\"sink\"/>"
                        + "</transforms>"
                        + "<joins><joinSpec joinId=\"j1\" " + joinSpecAttrs + "/></joins>",
                "<edges>"
                        // plan 2648: explicit join side binding (id order el<er
                        // agrees here, but the binding is the contract)
                        + "<edge id=\"el\" from=\"sl\" to=\"jn\" side=\"left\"/>"
                        + "<edge id=\"er\" from=\"sr\" to=\"jn\" side=\"right\"/>"
                        + "<edge id=\"eo\" from=\"jn\" to=\"o\"/>"
                        + "</edges>"
                        + "<windowingStrategies>"
                        + "<strategy strategyId=\"wsj\" windowFnId=\"TUMBLE\" duration=\"60000\"/>"
                        + "</windowingStrategies>");
    }

    private static final Map<String, Object> JOIN_BINDINGS = Map.of(
            "leftSrc", boundedSource(List.of("a")),
            "rightSrc", boundedSource(List.of("a")),
            "sink", (SinkFunction<Object>) v -> {
            });

    @Test
    void fdp5JoinDeclarationValidationAlignsWithPathA() {
        // missing joinType: the old IR face silently defaulted to INNER
        var ex1 = assertThrows(Exception.class,
                () -> compileIr(joinBody("leftKeyExprs=\"event\" rightKeyExprs=\"event\""),
                        new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex1.getMessage().contains("must declare joinType"),
                "FDP-5①: missing joinType is a typed reject");
        // key arity mismatch
        var ex2 = assertThrows(Exception.class,
                () -> compileIr(joinBody("joinType=\"INNER\" leftKeyExprs=\"event,id\" rightKeyExprs=\"event\""),
                        new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex2.getMessage().contains("key count mismatch"),
                "FDP-5④: key arity mismatch is a typed reject");
        // empty keys
        var ex3 = assertThrows(Exception.class,
                () -> compileIr(joinBody("joinType=\"INNER\""),
                        new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex3.getMessage().contains("non-empty leftKeyExprs"),
                "FDP-5④: missing keys never default to whole-record keys");
        // FULL window join (WI13 unevaluated)
        var ex4 = assertThrows(Exception.class,
                () -> compileIr(joinBody("joinType=\"FULL\" leftKeyExprs=\"event\" rightKeyExprs=\"event\" windowStrategyRef=\"wsj\""),
                        new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex4.getMessage().contains("INNER/LEFT only"),
                "FDP-5②: FULL window join is a typed reject on the IR path");
        // timeout without a window
        var ex5 = assertThrows(Exception.class,
                () -> compileIr(joinBody("joinType=\"INNER\" leftKeyExprs=\"event\" rightKeyExprs=\"event\" timeout=\"100\""),
                        new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex5.getMessage().contains("timeouts only apply to window joins"),
                "FDP-5③: timeout without windowStrategyRef is a typed reject (was a "
                        + "silent 0L timeout)");
        // invalid timeout format
        var ex6 = assertThrows(Exception.class,
                () -> compileIr(joinBody("joinType=\"INNER\" leftKeyExprs=\"event\" rightKeyExprs=\"event\" windowStrategyRef=\"wsj\" timeout=\"abc\""),
                        new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex6.getMessage().contains("not a valid duration"),
                "FDP-5③: timeout format errors are typed");
    }

    @Test
    void fdp5WindowAndTimeoutDeclarationValuesAreConsumedTyped() {
        GraphNode node = new GraphNode();
        node.setId("jn");
        node.getParams().put("window", io.nop.core.lang.json.JsonTool.parse(
                "{\"type\":\"TUMBLE\",\"config\":{\"duration\":\"500ms\"}}"));
        node.getParams().put("timeout", "250ms");
        node.getParams().put("leftTimeout", 300);
        assertEquals(500L, FlowKindResolvers.windowDurationMillis(node),
                "FDP-5②: the normalized WindowSpec map's duration text is parsed — the "
                        + "window join no longer silently degrades to unwindowed");
        assertEquals(250L, FlowKindResolvers.timeoutParam(node, "timeout", 0L),
                "FDP-5③: the String timeout declaration is parsed, not silently 0");
        assertEquals(300L, FlowKindResolvers.timeoutParam(node, "leftTimeout", 999L),
                "Number millis pass through");
        // a window declaration whose duration cannot be read fails typed
        GraphNode broken = new GraphNode();
        broken.setId("jn");
        broken.getParams().put("window", io.nop.core.lang.json.JsonTool.parse(
                "{\"type\":\"TUMBLE\",\"config\":{}}"));
        var ex = assertThrows(StreamException.class,
                () -> FlowKindResolvers.windowDurationMillis(broken));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("no readable duration"),
                "FDP-5②: an unreadable window duration fails closed");
        // rewriteJoin: a missing per-side key declaration never defaults to "event"
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("jn", "join", n -> {
            n.getParams().put("joinType", "INNER");
            n.getParams().put("leftKeyExprs", "event");
            // plan 2648: explicit side binding (side keys checked after binding)
            n.getParams().put("leftInput", "el");
            n.getParams().put("rightInput", "er");
        });
        b.source("sl", s -> {
            s.getParams().put("bean", "leftSrc");
            s.getOutputs().add("el");
        });
        b.source("sr", s -> {
            s.getParams().put("bean", "rightSrc");
            s.getOutputs().add("er");
        });
        b.sink("o", s -> {
            s.getParams().put("bean", "sink");
            s.setInput("eo");
        });
        b.stream("el", "sl", "jn", st -> {
        });
        b.stream("er", "sr", "jn", st -> {
        });
        b.stream("eo", "jn", "o", st -> {
        });
        var ex2 = assertThrows(StreamException.class, () -> FlowKindResolvers.rewriteJoin(b.build()));
        assertTrue(String.valueOf(ex2.getParams().get(ARG_DETAIL)).contains("missing rightKeyExprs"),
                "FDP-5④: rewriteJoin never defaults a missing side key to 'event'");
    }

    // ==================== FDP-6 ====================

    @Test
    void fdp6EdgeFlowControlDeclarationIsTypedRejectOnTheIrPath() {
        String xml = streamBody(
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src\"/>"
                        + "<sink id=\"o\" bean=\"sink\"/>"
                        + "</transforms>",
                "<edges><edge id=\"e1\" from=\"s1\" to=\"o\" queueCapacity=\"100\"/></edges>");
        var ex = assertThrows(StreamException.class,
                () -> compileIr(xml, new HashMap<>()));
        assertTrue(ex.getMessage().contains("queueCapacity"),
                "FDP-6: the IR path applies the same WI14 keep-reject as path A");
    }

    // ==================== FDP-8 ====================

    @Test
    void fdp8HashEdgeIntoUnionOrJoinIsTypedRejectOnTheIrPath() {
        String unionXml = streamBody(
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src\"/>"
                        + "<source id=\"s2\" bean=\"src\"/>"
                        + "<union id=\"u1\"/>"
                        + "<sink id=\"o\" bean=\"sink\"/>"
                        + "</transforms>",
                "<edges>"
                        + "<edge id=\"e1\" from=\"s1\" to=\"u1\" partition=\"HASH\" keyExpr=\"event\"/>"
                        + "<edge id=\"e2\" from=\"s2\" to=\"u1\"/>"
                        + "<edge id=\"e3\" from=\"u1\" to=\"o\"/>"
                        + "</edges>");
        var ex = assertThrows(StreamException.class,
                () -> compileIr(unionXml, new HashMap<>()));
        assertTrue(ex.getMessage().contains("HASH"),
                "FDP-8: a HASH edge into a union is a typed reject (path A parity)");
        String joinXml = joinBody("joinType=\"INNER\" leftKeyExprs=\"event\" rightKeyExprs=\"event\"")
                .replace("<edge id=\"el\" from=\"sl\" to=\"jn\" side=\"left\"/>",
                        "<edge id=\"el\" from=\"sl\" to=\"jn\" partition=\"HASH\" keyExpr=\"event\"/>");
        var ex2 = assertThrows(StreamException.class,
                () -> compileIr(joinXml, new HashMap<>(JOIN_BINDINGS)));
        assertTrue(ex2.getMessage().contains("<join"),
                "FDP-8: a HASH edge into a join is a typed reject (the joinSpec owns "
                        + "the join keys; the declared keyExpr would be silently replaced)");
    }

    // ==================== FDP-9 ====================

    @Test
    void fdp9ParticipantDeclarationDeepValidationOnTheIrPath() {
        // unknown participant id: typed reject at normalize
        String unknown = streamBody(
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src\"/>"
                        + "<sink id=\"o\" bean=\"sink\"/>"
                        + "</transforms>"
                        + "<checkpointParticipants><participant value=\"ghost\"/></checkpointParticipants>",
                "<edges><edge id=\"e1\" from=\"s1\" to=\"o\"/></edges>");
        var ex = assertThrows(StreamException.class,
                () -> compileIr(unknown, new HashMap<>()));
        assertTrue(ex.getMessage().contains("ghost"),
                "FDP-9: a participant id without a transform is a typed reject");
        // bean that does not implement CheckpointParticipant: typed reject at launch
        String wrongBean = streamBody(
                "<transforms>"
                        + "<source id=\"s1\" bean=\"src\"/>"
                        + "<map id=\"m1\" bean=\"plainFn\"><source>event</source></map>"
                        + "<sink id=\"o\" bean=\"sink\"/>"
                        + "</transforms>"
                        + "<checkpointParticipants><participant value=\"m1\"/></checkpointParticipants>",
                "<edges><edge id=\"e1\" from=\"s1\" to=\"m1\"/><edge id=\"e2\" from=\"m1\" to=\"o\"/></edges>");
        Map<String, Object> bad = new HashMap<>();
        bad.put("src", boundedSource(List.of("a")));
        bad.put("plainFn", (Function<Object, Object>) v -> v);
        bad.put("sink", (SinkFunction<Object>) v -> {
        });
        var ex2 = assertThrows(StreamException.class, () -> compileModel(wrongBean, bad));
        assertTrue(String.valueOf(ex2.getParams().get(ARG_DETAIL)).contains("CheckpointParticipant"),
                "FDP-9: a bean not implementing CheckpointParticipant is a typed reject "
                        + "on the IR path (the flag alone used to pass)");
    }

    // ==================== FDP-10 ====================

    @Test
    void fdp10ZeroIncomingOperatorIsTypedRejectOnTheIrLaunchFace() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.source("s1", s -> {
            s.getParams().put("bean", "src");
            s.getOutputs().add("e1");
        });
        b.operator("lost", "map", n -> n.getParams().put("bean", "src"));
        b.sink("o", s -> {
            s.getParams().put("bean", "sink");
            s.setInput("e2");
        });
        b.stream("e1", "lost", "o", st -> {
        });
        b.stream("e2", "lost", "o", st -> {
        });
        var ex = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp10", b.build(), ctx(Map.of(
                        "src", boundedSource(List.of("a")),
                        "sink", (SinkFunction<Object>) v -> {
                        }))));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("no incoming stream"),
                "FDP-10: a mistyped edge (zero-incoming operator) fails closed instead "
                        + "of being promoted to a chain head on no input");
    }

    @Test
    void fdp10SideOutputWithoutConsumerAndDisconnectedNodeAreTypedRejects() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.source("s1", s -> {
            s.getParams().put("bean", "src");
            s.getOutputs().add("e1");
        });
        b.operator("tap", "sideOutput", n -> {
            n.getParams().put("tag", "t1");
            n.setInputs(List.of("e1"));
        });
        b.stream("e1", "s1", "tap", st -> {
        });
        b.sink("o", s -> {
            s.getParams().put("bean", "sink");
            s.setInput("e2");
        });
        b.stream("e2", "s1", "o", st -> {
        });
        var ex = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp10", b.build(), ctx(Map.of(
                        "src", boundedSource(List.of("a")),
                        "sink", (SinkFunction<Object>) v -> {
                        }))));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("emit into the void"),
                "FDP-10: a sideOutput tap without a consumer edge is a typed reject");

        // disconnected extra source: never reaches a sink
        GraphIRBuilder b2 = new GraphIRBuilder();
        b2.source("s1", s -> {
            s.getParams().put("bean", "src");
            s.getOutputs().add("e1");
        });
        b2.source("ghost", s -> {
            s.getParams().put("bean", "src");
        });
        b2.operator("m1", "map", n -> {
            n.getParams().put("bean", "src");
            n.setInputs(List.of("e1"));
        });
        b2.stream("e1", "s1", "m1", st -> {
        });
        b2.sink("o", s -> {
            s.getParams().put("bean", "sink");
            s.setInput("e2");
        });
        b2.stream("e2", "m1", "o", st -> {
        });
        var ex2 = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp10", b2.build(), ctx(Map.of(
                        "src", boundedSource(List.of("a")),
                        "sink", (SinkFunction<Object>) v -> {
                        }))));
        assertTrue(String.valueOf(ex2.getParams().get(ARG_DETAIL)).contains("ghost"),
                "FDP-10: dead topology (cannot reach any sink) fails closed");
    }

    // ==================== FDP-7 ====================

    private static void startSqlContainer() {
        if (sqlContainer == null) {
            BeanContainerBuilder builder = new BeanContainerBuilder(null);
            builder.addResource(new io.nop.core.resource.impl.ClassPathResource(
                    "classpath:_vfs/nop/stream/test/test-sql-expansion.beans.xml"));
            sqlContainer = builder.build("fdp-sql-expansion");
            sqlContainer.start();
            BeanContainer.registerInstance(sqlContainer);
        }
    }

    private static String sqlTransformBody(String transformAttrs, String schemas,
                                           String edges) {
        return streamBody(
                "<transforms>"
                        + "<source id=\"src\" bean=\"fakeSrcFn\"/>"
                        + "<sqlTransform id=\"st\"" + transformAttrs + ">" + schemas
                        + "<source>SELECT x FROM t</source></sqlTransform>"
                        + "<sink id=\"out\" bean=\"fakeSinkFn\"/>"
                        + "</transforms>",
                edges);
    }

    @Test
    void fdp7SqlTransformInputEdgeContractIsEnforcedOnTheIrFace() {
        startSqlContainer();
        String hashEdge = sqlTransformBody("", "",
                "<edges>"
                        + "<edge id=\"e0\" from=\"src\" to=\"st\" partition=\"HASH\" keyExpr=\"event\"/>"
                        + "<edge id=\"e1\" from=\"st\" to=\"out\"/>"
                        + "</edges>");
        var ex = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp7", parse(hashEdge), ctx(new HashMap<>())));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("partition=FORWARD"),
                "FDP-7: a HASH input edge would be silently dropped by the splice — "
                        + "typed reject on the IR face");
        String tagEdge = sqlTransformBody("", "",
                "<edges>"
                        + "<edge id=\"e0\" from=\"src\" to=\"st\" outputTag=\"t1\"/>"
                        + "<edge id=\"e1\" from=\"st\" to=\"out\"/>"
                        + "</edges>");
        var ex2 = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp7", parse(tagEdge), ctx(new HashMap<>())));
        assertTrue(String.valueOf(ex2.getParams().get(ARG_DETAIL)).contains("outputTag"),
                "FDP-7: an outputTag input edge is a typed reject on the IR face");
        String noOut = sqlTransformBody("", "",
                "<edges><edge id=\"e0\" from=\"src\" to=\"st\"/></edges>");
        var ex3 = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp7", parse(noOut), ctx(new HashMap<>())));
        assertTrue(String.valueOf(ex3.getParams().get(ARG_DETAIL)).contains("no outgoing edge"),
                "FDP-7: a sqlTransform with no downstream leaves the product unreachable "
                        + "— typed reject on the IR face");
        String badLateness = sqlTransformBody("", "<schemas><field name=\"x\" type=\"int\" lateness=\"oops\"/></schemas>",
                "<edges>"
                        + "<edge id=\"e0\" from=\"src\" to=\"st\"/>"
                        + "<edge id=\"e1\" from=\"st\" to=\"out\"/>"
                        + "</edges>");
        var ex4 = assertThrows(StreamException.class,
                () -> IrStreamLauncher.compile("fdp7", parse(badLateness), ctx(new HashMap<>())));
        assertTrue(String.valueOf(ex4.getParams().get(ARG_DETAIL)).contains("oops"),
                "FDP-7 (DA-F5a): malformed lateness parses typed with the raw value");
    }

    // ==================== FDP-14 ====================

    private static final String ENV_DSL = streamBody(
            "<transforms>"
                    + "<source id=\"s1\" bean=\"src\"/>"
                    + "<sink id=\"o\" bean=\"sink\"/>"
                    + "</transforms>"
                    + "<checkpoint enabled=\"true\" interval=\"5000\"/>",
            "<edges><edge id=\"e1\" from=\"s1\" to=\"o\"/></edges>");

    @Test
    void fdp14EnvLevelDeclarationsAreConsumedByTheIrLaunch() throws Exception {
        List<Object> out = Collections.synchronizedList(new java.util.ArrayList<>());
        Map<String, Object> bindings = new HashMap<>();
        bindings.put("src", boundedSource(List.of("a")));
        bindings.put("sink", (SinkFunction<Object>) out::add);
        XNode raw = parse(ENV_DSL.replace("<stream ", "<stream parallelism=\"3\" watermarkInterval=\"100\" "));
        var compiledModel = (io.nop.stream.flow.model.StreamModel)
                new io.nop.xlang.xdsl.DslModelParser().parseFromNode(raw);
        assertEquals(3, compiledModel.getParallelism(), "model precondition");
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        IrStreamLauncher.launch("fdp14", raw, compiledModel, ctx(bindings), env);
        assertEquals(3, env.getParallelism(),
                "FDP-14: root parallelism declaration reaches the env on the IR launch");
        assertEquals(100L, env.getWatermarkInterval(),
                "FDP-14: root watermarkInterval declaration reaches the env");
        assertEquals(5000L, env.getCheckpointConfig().getCheckpointInterval(),
                "FDP-14: the checkpoint declaration mapping is consumed on the IR launch "
                        + "(previously nobody carried it — silent env defaults)");
        assertTrue(out.contains("a"), "the job still ran end to end");
    }

    @Test
    void fdp14DeclarationsOnlyLaunchWithCheckpointSectionIsTypedReject() {
        var ex = assertThrows(StreamException.class,
                () -> IrStreamLauncher.launch("fdp14", parse(ENV_DSL),
                        ctx(new HashMap<>(Map.of(
                                "src", boundedSource(List.of("a")),
                                "sink", (SinkFunction<Object>) v -> {
                                }))),
                        StreamExecutionEnvironment.createTestEnvironment()));
        assertTrue(String.valueOf(ex.getParams().get(ARG_DETAIL)).contains("declarations-only"),
                "FDP-14: the checkpoint declaration cannot be consumed without the "
                        + "compiled model — explicit failure, never silent defaults");
    }

    // ==================== sanity ====================
}
