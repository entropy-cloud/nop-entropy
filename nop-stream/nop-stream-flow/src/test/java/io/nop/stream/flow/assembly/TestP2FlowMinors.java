package io.nop.stream.flow.assembly;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.flow.model.StreamModel;
import io.nop.stream.flow.normalize.StreamModelNormalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2-triage regression pins for the nop-stream-flow minor batch (2026-12-21):
 * F-nop-stream-flow-06 (cep without patternRef), -08 (compile must not mutate the
 * caller AssemblyContext), -09 (watermark-supply BFS over edge topology), -12
 * (joinSideTag rejects an illegal side).
 */
class TestP2FlowMinors {

    @org.junit.jupiter.api.BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @org.junit.jupiter.api.AfterAll
    static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private static XNode parse(String xml) {
        return XNodeParser.instance().parseFromText(null, xml);
    }

    // ==================== F-nop-stream-flow-06 ====================

    @Test
    void cepWithoutPatternRefOrPatternChildrenFailsTyped() {
        String xml = """
                <stream name="t" version="0" parallelism="1">
                  <transforms>
                    <source id="src"><source><![CDATA[ctx.emit(1)]]></source></source>
                    <cep id="cep1"/>
                  </transforms>
                  <edges>
                    <edge id="e1" from="src" to="cep1"/>
                  </edges>
                </stream>
                """;
        // before the fix this was a bare NullPointerException on patternRef.equals(...)
        StreamException ex = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parse(xml)));
        assertTrue(String.valueOf(ex.getParam(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL)).contains("declares neither patternRef"),
                "typed message expected, got: " + ex.getMessage());
    }

    // ==================== F-nop-stream-flow-08 ====================

    private static final String LAUNCH_DSL = """
            <stream name="t" version="0" parallelism="1" xmlns:x="/nop/schema/xdsl.xdef" x:schema="/nop/schema/stream/stream.xdef">
              <transforms>
                <source id="s1" bean="p2Source"/>
                <map id="m1"><source>event + "-m"</source></map>
                <sink id="snk1" bean="p2Sink"/>
              </transforms>
              <edges>
                <edge id="e1" from="s1" to="m1"/>
                <edge id="e2" from="m1" to="snk1"/>
              </edges>
            </stream>
            """;

    @Test
    void compileMustNotMutateTheCallerAssemblyContext() {
        XNode streamNode = parse(LAUNCH_DSL);
        StreamModel compiledModel = (StreamModel) new io.nop.xlang.xdsl.DslModelParser()
                .parseFromNode(streamNode);
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            if ("p2Source".equals(ref)) {
                return new io.nop.stream.core.common.functions.source.SourceFunction<String>() {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<String> ctxArg) {
                        for (int i = 0; i < 3; i++) {
                            ctxArg.collect("v" + i);
                        }
                    }

                    @Override
                    public void cancel() {
                    }
                };
            }
            if ("p2Sink".equals(ref)) {
                return (io.nop.stream.core.common.functions.SinkFunction<String>) v -> {
                };
            }
            throw new IllegalArgumentException("no bean binding for " + ref);
        });
        // pure-compile contract: the caller's ctx must stay clean; compiled inline
        // functions bind onto the decorated launch context only
        io.nop.stream.core.jobgraph.JobGraph graph =
                io.nop.stream.flow.assembly.IrStreamLauncher.compile("p2-compile", streamNode, compiledModel, ctx);
        assertNotNull(graph);
        assertNull(ctx.functionById("m1"),
                "compile must not write the compiled map function into the caller ctx");
        assertNull(ctx.functionById("s1"));
        assertNull(ctx.functionById("snk1"));
    }

    // ==================== F-nop-stream-flow-12 ====================

    @Test
    void joinSideTagRejectsIllegalSide() {
        io.nop.stream.core.model.graph.GraphNode node = new io.nop.stream.core.model.graph.GraphNode();
        node.setId("jst1");
        node.getParams().put("side", "Left"); // wrong case — must fail typed, not fall to right
        node.getParams().put("keyExprs", "event.key");
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            throw new IllegalArgumentException("no bean binding for " + ref);
        });
        StreamException ex = assertThrows(StreamException.class,
                () -> FlowKindResolvers.joinSideTag(node, ctx));
        assertTrue(String.valueOf(ex.getParam(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL)).contains("must be \"left\" or \"right\""),
                "typed message expected, got: " + ex.getMessage());

        node.getParams().put("side", "right");
        assertNotNull(FlowKindResolvers.joinSideTag(node, ctx), "legal side must still resolve");
    }
}
