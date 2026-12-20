package io.nop.stream.flow.assembly;

import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphStream;
import io.nop.stream.flow.normalize.StreamModelNormalizer;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2648 Phase 4 (F-nop-stream-flow-01/03): the join side contract is the
 * explicit {@code side="left|right"} edge declaration — NOT declaration order and
 * NOT stream id order (IR streams are canonically id-sorted). A LEFT join whose
 * incoming edge ids sort opposite to the declaration previously had
 * leftKeyExprs/leftTimeout applied to the RIGHT stream (silent semantic swap).
 *
 * <p>Also pins F-flow-03: rewriteJoin copies the IR it rewrites — the caller's
 * IR (stream from/partitioning, upstream outputs) is never mutated.
 */
class TestIrJoinSideBinding {

    private static final String XDEF =
            "x:schema=\"/nop/schema/stream/stream.xdef\" xmlns:x=\"/nop/schema/xdsl.xdef\"";

    private static XNode parse(String xml) {
        return XNodeParser.instance().parseFromText(null, xml);
    }

    /** LEFT join; edge ids sort OPPOSITE to the declared sides (eB=left, eA=right). */
    private static final String REVERSED_ID_LEFT_JOIN_DSL =
            "<stream " + XDEF + " name=\"reversed-id-left-join\" version=\"1\" parallelism=\"1\">"
                    + "<joins><joinSpec joinId=\"j1\" joinType=\"LEFT\""
                    + " leftKeyExprs=\"event.lk\" rightKeyExprs=\"event.rk\""
                    + " windowStrategyRef=\"ws\"/></joins>"
                    + "<windowingStrategies><strategy strategyId=\"ws\""
                    + " windowFnId=\"TUMBLE\" duration=\"60000\"/></windowingStrategies>"
                    + "<transforms>"
                    + "<source id=\"sl\" bean=\"leftSrc\"/>"
                    + "<source id=\"sr\" bean=\"rightSrc\"/>"
                    + "<join id=\"jn\" joinRef=\"j1\"/>"
                    + "<sink id=\"o\" bean=\"sink\"/>"
                    + "</transforms>"
                    + "<edges>"
                    + "<edge id=\"eB\" from=\"sl\" to=\"jn\" side=\"left\"/>"
                    + "<edge id=\"eA\" from=\"sr\" to=\"jn\" side=\"right\"/>"
                    + "<edge id=\"eO\" from=\"jn\" to=\"o\"/>"
                    + "</edges>"
                    + "</stream>";

    private static final String NO_SIDE_DSL = REVERSED_ID_LEFT_JOIN_DSL
            .replace(" side=\"left\"", "")
            .replace(" side=\"right\"", "");

    @Test
    void leftJoinSidesFollowExplicitSideDeclarationEvenWhenIdOrderIsReversed() {
        GraphIR ir = StreamModelNormalizer.normalize(parse(REVERSED_ID_LEFT_JOIN_DSL));

        GraphNode join = ir.getOperators().stream()
                .filter(n -> "join".equals(n.getKind())).findFirst().orElseThrow();
        assertEquals("eB", join.getParams().get("leftInput"),
                "normalizer must write the declared left side into the IR join params");
        assertEquals("eA", join.getParams().get("rightInput"),
                "normalizer must write the declared right side into the IR join params");

        GraphIR rewritten = FlowKindResolvers.rewriteJoin(ir);
        GraphNode leftTap = rewritten.getOperators().stream()
                .filter(n -> "jn-tap-left".equals(n.getId())).findFirst().orElse(null);
        GraphNode rightTap = rewritten.getOperators().stream()
                .filter(n -> "jn-tap-right".equals(n.getId())).findFirst().orElse(null);
        assertNotNull(leftTap, "left tap node must exist");
        assertNotNull(rightTap, "right tap node must exist");
        assertEquals("left", leftTap.getParams().get("side"));
        assertEquals("event.lk", leftTap.getParams().get("keyExprs"),
                "leftKeyExprs must ride the DECLARED left edge, not the id-sorted first edge");
        assertEquals("right", rightTap.getParams().get("side"));
        assertEquals("event.rk", rightTap.getParams().get("keyExprs"));

        // the declared left edge (eB) is the one rewired through the left tap
        GraphStream rewiredLeft = rewritten.getStreams().stream()
                .filter(s -> "eB".equals(s.getId())).findFirst().orElseThrow();
        assertEquals("jn-tap-left", rewiredLeft.getFromOperator(),
                "DECLARED left edge must hang off the left tap (id order eA<eB must not win)");
        GraphStream rewiredRight = rewritten.getStreams().stream()
                .filter(s -> "eA".equals(s.getId())).findFirst().orElseThrow();
        assertEquals("jn-tap-right", rewiredRight.getFromOperator());
    }

    @Test
    void rewriteJoinDoesNotMutateTheCallerIr() {
        GraphIR ir = StreamModelNormalizer.normalize(parse(REVERSED_ID_LEFT_JOIN_DSL));
        Map<String, String> fromBefore = new HashMap<>();
        ir.getStreams().forEach(s -> fromBefore.put(s.getId(), s.getFromOperator()));
        Map<String, String> outputsBefore = new HashMap<>();
        ir.getOperators().forEach(n -> outputsBefore.put(n.getId(),
                String.valueOf(n.getOutputs())));

        FlowKindResolvers.rewriteJoin(ir);

        ir.getStreams().forEach(s -> assertEquals(fromBefore.get(s.getId()), s.getFromOperator(),
                "F-flow-03: rewriteJoin must not mutate the caller's stream from-operators"));
        ir.getOperators().forEach(n -> assertEquals(outputsBefore.get(n.getId()),
                        String.valueOf(n.getOutputs()),
                        "F-flow-03: rewriteJoin must not mutate the caller's node outputs"));
    }

    @Test
    void joinWithoutSideDeclarationFailsTyped() {
        StreamException ex = assertThrows(StreamException.class,
                () -> StreamModelNormalizer.normalize(parse(NO_SIDE_DSL)));
        String detail = String.valueOf(ex.getParams().get("detail"));
        assertTrue(detail.contains("side=\"left|right\""),
                () -> "typed side-binding failure expected, got: " + detail);
    }
}
