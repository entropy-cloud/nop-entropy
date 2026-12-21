package io.nop.stream.core.assembly;

import io.nop.stream.core.common.functions.MapFunction;
import io.nop.stream.core.common.functions.ReduceFunction;
import io.nop.stream.core.common.functions.RichFunction;
import io.nop.stream.core.configuration.Configuration;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.core.model.GraphIRContracts;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 triage batch nop-stream-core-a regression pins: F-nop-stream-core-part1-02
 * (per-stream key selectors + ambiguity guard), F-03 (RichFunction fail-closed on
 * map), F-05 (window duration/config/window-function typed failures), F-part2-04
 * (source/sink id uniqueness), F-part2-05 (builder null id typed failure).
 */
class TestP2MinorAssemblyFixes {

    static class MapResolver implements AssemblyContext.FunctionResolver {
        final Map<String, Object> bindings = new HashMap<>();

        @Override
        public Object resolve(String ref, Class<?> expectedType) {
            Object fn = bindings.get(ref);
            if (fn == null) {
                throw new StreamException("no function bound for ref: " + ref);
            }
            return fn;
        }
    }

    private static void hashEdge(GraphIRBuilder b, String id, String from, String to,
                                 String keyExpr) {
        b.stream(id, from, to, st -> {
            io.nop.stream.core.model.graph.EdgePartitioning part =
                    new io.nop.stream.core.model.graph.EdgePartitioning();
            part.setType("HASH");
            part.setKeyExpr(keyExpr);
            st.setPartitioning(part);
        });
    }

    /** F-part1-02: two distinct keyExpr onto one node without registered partitioners → typed fail. */
    @Test
    void distinctKeyExprOnOneTargetWithoutRegisteredPartitionerFailsTyped() {
        MapResolver resolver = new MapResolver();
        resolver.bindings.put("k1",
                (io.nop.stream.core.common.functions.KeySelector<String, String>) v -> v);
        resolver.bindings.put("k2",
                (io.nop.stream.core.common.functions.KeySelector<String, String>) v -> v + "#");
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("u0", "union", n -> {
        });
        b.operator("u1", "union", n -> {
        });
        hashEdge(b, "s1", "u0", "u1", "k1");
        hashEdge(b, "s2", "u0", "u1", "k2");
        GraphIR ir = b.build();
        StreamException e = assertThrows(StreamException.class,
                () -> new IrJobGraphCompiler(ir, new AssemblyContext(resolver)).compile("j"),
                "ambiguous multi-keyExpr routing must fail closed");
        assertTrue(String.valueOf(e.getMessage()).contains("ambiguous"));
    }

    /** F-part1-02: same keyExpr on both HASH edges compiles; the surviving edge carries the selector. */
    @Test
    void sameKeyExprOnBothHashEdgesCompilesWithPerStreamSelectors() {
        MapResolver resolver = new MapResolver();
        resolver.bindings.put("k1",
                (io.nop.stream.core.common.functions.KeySelector<String, String>) v -> v);
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("u0", "union", n -> {
        });
        b.operator("u1", "union", n -> {
        });
        hashEdge(b, "s1", "u0", "u1", "k1");
        hashEdge(b, "s2", "u0", "u1", "k1");
        JobGraph graph = new IrJobGraphCompiler(b.build(), new AssemblyContext(resolver))
                .compile("j");
        assertEquals(2, graph.getEdges().size(),
                "a multi-input (union) target keeps one JobEdge per declared stream");
        for (io.nop.stream.core.jobgraph.JobEdge edge : graph.getEdges()) {
            assertNotNull(edge.getPartitioner(),
                    "each HASH edge routes by its own resolved key selector (per-stream keying)");
        }
    }

    /** F-part1-03: RichFunction map without declared shared semantics fails typed at assembly. */
    @Test
    void richMapFunctionWithoutSharedSemanticsFailsTyped() {
        MapResolver resolver = new MapResolver();
        class RichMapper implements MapFunction<String, String>, RichFunction {
            @Override
            public String map(String value) {
                return value;
            }

            @Override
            public void open(Configuration parameters) {
            }

            @Override
            public void close() {
            }

            @Override
            public io.nop.stream.core.common.functions.RuntimeContext getRuntimeContext() {
                return null;
            }

            @Override
            public io.nop.stream.core.common.functions.IterationRuntimeContext
                    getIterationRuntimeContext() {
                return null;
            }

            @Override
            public void setRuntimeContext(io.nop.stream.core.common.functions.RuntimeContext t) {
            }
        }
        resolver.bindings.put("rm", new RichMapper());
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("m1", "map", n -> n.getParams().put("source", "rm"));
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(b.build(), new AssemblyContext(resolver)).assemble(),
                "same fail-closed contract as process nodes");
        assertTrue(String.valueOf(e.getMessage()).contains("RichFunction"));
    }

    private static GraphIRBuilder windowBuilder(String function, Object fnBinding,
                                                MapResolver resolver, String windowType,
                                                Map<String, Object> cfg) {
        resolver.bindings.put("keySel",
                (io.nop.stream.core.common.functions.KeySelector<Integer, Integer>) v -> v % 2);
        resolver.bindings.put("winFn", fnBinding);
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("w1", "window", n -> {
            n.getParams().put("source", "winFn");
            n.getParams().put("function", function);
            io.nop.stream.core.model.graph.WindowSpec ws =
                    new io.nop.stream.core.model.graph.WindowSpec();
            ws.setType(windowType);
            if (cfg != null) {
                ws.setConfig(cfg);
            }
            n.setWindow(ws);
            io.nop.stream.core.model.graph.KeyingSpec keying =
                    new io.nop.stream.core.model.graph.KeyingSpec();
            keying.setKeyExpr("keySel");
            n.setKeying(keying);
        });
        return b;
    }

    /** F-part1-05: malformed duration text fails typed instead of NumberFormatException. */
    @Test
    void malformedWindowDurationFailsTyped() {
        MapResolver resolver = new MapResolver();
        Map<String, Object> cfg = new HashMap<>();
        cfg.put("size", "5x");
        GraphIR ir = windowBuilder("reduce", (ReduceFunction<Integer>) Integer::sum,
                resolver, "TUMBLE", cfg).build();
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble());
        assertTrue(String.valueOf(e.getMessage()).contains("invalid window duration"));
    }

    /** F-part1-05: null window config no longer NPEs (GLOBAL needs no config). */
    @Test
    void nullWindowConfigAssemblesAsEmptyMap() {
        MapResolver resolver = new MapResolver();
        GraphIR ir = windowBuilder("reduce", (ReduceFunction<Integer>) Integer::sum,
                resolver, "GLOBAL", null).build();
        new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble();
    }

    /** F-part1-05: window function type mismatch fails typed at ASSEMBLY, not at subtask setup. */
    @Test
    void windowFunctionTypeMismatchFailsTypedAtAssembly() {
        MapResolver resolver = new MapResolver();
        GraphIR ir = windowBuilder("reduce", (MapFunction<Integer, Integer>) v -> v,
                resolver, "TUMBLE", Map.of("size", 100L)).build();
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble(),
                "the bare ClassCastException used to surface only at provider setup");
        assertTrue(String.valueOf(e.getMessage()).contains("does not implement"));
    }

    /** F-part2-04: a source id colliding with an operator id fails typed. */
    @Test
    void sourceIdCollidingWithOperatorIdFailsTyped() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("n1", "map", n -> {
        });
        b.source("n1", s -> {
        });
        StreamException e = assertThrows(StreamException.class,
                () -> GraphIRContracts.validateStateDecls(b.build()));
        assertTrue(String.valueOf(e.getMessage()).contains("duplicates"));
    }

    /** F-part2-05: a null operator id fails with a contextual message instead of NPE. */
    @Test
    void nullOperatorIdFailsWithContextualMessage() {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator(null, "map", n -> {
        });
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                b::build);
        assertTrue(e.getMessage().contains("operator id is required"));
    }
}
