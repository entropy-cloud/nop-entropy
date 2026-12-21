package io.nop.stream.flow.builder;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.flow.model.StreamModel;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F-nop-stream-flow-09: watermark-supply BFS must traverse the declared
 * {@code <edges>} topology, not only named {@code input=} bindings. */
class TestP2UpstreamWatermarkBfs {

    @org.junit.jupiter.api.BeforeAll
    static void init() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @org.junit.jupiter.api.AfterAll
    static void destroy() {
        io.nop.core.initialize.CoreInitialization.destroy();
    }

    private static StreamModel modelWithEdges(String transforms) {
        String xml = """
                <stream name="t" version="0" parallelism="1" xmlns:x="/nop/schema/xdsl.xdef" x:schema="/nop/schema/stream/stream.xdef">
                  <transforms>
                    %s
                  </transforms>
                  <edges>
                    <edge id="e1" from="src" to="taw"/>
                    <edge id="e2" from="taw" to="mid"/>
                    <edge id="e3" from="mid" to="cep1"/>
                  </edges>
                </stream>
                """.formatted(transforms);
        return (StreamModel) new io.nop.xlang.xdsl.DslModelParser()
                .parseFromNode(XNodeParser.instance().parseFromText(null, xml));
    }

    @Test
    void bfsTraversesExplicitEdgeTopology() {
        StreamModel withTaw = modelWithEdges("""
                <source id="src"><source><![CDATA[ctx.emit(1)]]></source></source>
                <timestampsAndWatermarks id="taw"><source><![CDATA[null]]></source></timestampsAndWatermarks>
                <map id="mid"><source>event</source></map>
                <cep id="cep1"/>
                """);
        assertTrue(AdvancedTransforms.upstreamDeclaresWatermarks(withTaw, Set.of("cep1")),
                "edge-topology upstream chain must be traversed (was false before the fix)");

        StreamModel withoutTaw = modelWithEdges("""
                <source id="src"><source><![CDATA[ctx.emit(1)]]></source></source>
                <map id="taw"><source>event</source></map>
                <map id="mid"><source>event</source></map>
                <cep id="cep1"/>
                """);
        assertFalse(AdvancedTransforms.upstreamDeclaresWatermarks(withoutTaw, Set.of("cep1")),
                "no upstream watermark supplier → BFS must report false");
    }
}
