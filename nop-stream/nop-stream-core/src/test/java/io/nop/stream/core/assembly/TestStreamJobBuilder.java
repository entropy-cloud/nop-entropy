package io.nop.stream.core.assembly;

import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.operators.StreamFilter;
import io.nop.stream.core.operators.StreamMap;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI5 (graph-ir design §3.5): {@link StreamJobBuilder} is the sole assembly point —
 * it consumes GraphIR plus an {@link AssemblyContext} and yields the Provider wiring
 * graph ({@link JobAssembly}). The assembly holds no live operator: every node
 * yields an {@link OperatorProvider} whose {@code setup(SubtaskCtx)} constructs the
 * per-subtask instance. Fail-closed surfaces pinned: unknown kind, missing function
 * declaration, RichFunction without declared subtask semantics, shardable
 * declaration/actual-capability mismatch.
 */
class TestStreamJobBuilder {

    /** Minimal resolver: the ref IS the semantic key; a lookup table maps it to a function. */
    static class MapResolver implements AssemblyContext.FunctionResolver {
        final Map<String, Object> bindings = new HashMap<>();

        @Override
        public Object resolve(String ref, Class<?> expectedType) {
            Object fn = bindings.get(ref);
            if (fn == null) {
                throw new StreamException("no function bound for ref: " + ref);
            }
            if (!expectedType.isInstance(fn)) {
                throw new StreamException("ref '" + ref + "' resolves to " + fn.getClass().getName()
                        + " which does not implement " + expectedType.getName());
            }
            return fn;
        }
    }

    private static SubtaskCtx ctx(int idx) {
        return new SubtaskCtx(new TaskLocation("job", "pipeline-0", "vertex", idx));
    }

    private static GraphIR ir(String kind, String id, String ref, Class<?> fnType, MapResolver resolver) {
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator(id, kind, n -> n.getParams().put("source", ref));
        resolver.bindings.put(ref, fn(fnType));
        return b.build();
    }

    static Object fn(Class<?> type) {
        if (type == io.nop.stream.core.common.functions.MapFunction.class) {
            return (io.nop.stream.core.common.functions.MapFunction<String, String>) v -> v + "!";
        }
        if (type == io.nop.stream.core.common.functions.FilterFunction.class) {
            return (io.nop.stream.core.common.functions.FilterFunction<String>) v -> true;
        }
        throw new IllegalArgumentException(String.valueOf(type));
    }

    @Test
    void mapNodeProducesProviderYieldingFreshOperatorsPerSubtask() {
        MapResolver resolver = new MapResolver();
        GraphIR ir = ir("map", "m1", "upper", io.nop.stream.core.common.functions.MapFunction.class, resolver);
        JobAssembly assembly = new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble();

        JobAssembly.NodeAssembly node = assembly.node("m1");
        assertNotNull(node, "the map node must be assembled");
        StreamMap<?, ?> op0 = (StreamMap<?, ?>) node.getProvider().setup(ctx(0));
        StreamMap<?, ?> op1 = (StreamMap<?, ?>) node.getProvider().setup(ctx(1));
        assertNotSame(op0, op1, "each subtask gets a fresh operator instance");
        assertSame(op0.getUserFunction(), op1.getUserFunction(),
                "the resolved function is shared (stateless declaration)");
    }

    @Test
    void filterNodeAssemblesThroughTheSameContract() {
        MapResolver resolver = new MapResolver();
        GraphIR ir = ir("filter", "f1", "keep", io.nop.stream.core.common.functions.FilterFunction.class, resolver);
        JobAssembly assembly = new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble();
        JobAssembly.NodeAssembly node = assembly.node("f1");
        assertNotNull(node);
        assertTrue(node.getProvider().setup(ctx(0)) instanceof StreamFilter);
    }

    @Test
    void unknownKindFailsTypedWithoutSilentSkip() {
        MapResolver resolver = new MapResolver();
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("j1", "join", n -> {
        });
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(b.build(), new AssemblyContext(resolver)).assemble(),
                "join kind requires the flow-level resolution layer (WI6) — fail typed, no silent skip");
        assertTrue(String.valueOf(e.getMessage()).contains("not resolvable by the core"));
    }

    @Test
    void missingFunctionDeclarationFailsTyped() {
        MapResolver resolver = new MapResolver();
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("m2", "map", n -> {
            // no source/bean declaration
        });
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(b.build(), new AssemblyContext(resolver)).assemble(),
                "a function kind without a source/bean declaration fails typed");
        assertTrue(String.valueOf(e.getMessage()).contains("requires a function declaration"));
    }

    @Test
    void typeMismatchBetweenDeclarationAndResolutionFailsTyped() {
        MapResolver resolver = new MapResolver();
        // declared as map (MapFunction) but bound object is a FilterFunction
        GraphIR ir = ir("map", "bad", "wrongType", io.nop.stream.core.common.functions.FilterFunction.class,
                resolver);
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble(),
                "a resolved function that does not implement the kind's interface fails typed");
        assertTrue(String.valueOf(e.getMessage()).contains("does not implement"));
    }

    @Test
    void declaredCapabilityMismatchFailsTyped() {
        // WI6 声明契约对齐（legacy declared-fidelity check 等价）：declared
        // consistencyCapability 与函数实际能力不一致 = 惰性声明，typed fail。
        MapResolver resolver = new MapResolver();
        class OnceSink implements io.nop.stream.core.common.functions.SinkFunction<String> {
            @Override
            public void consume(String value) {
            }

            @Override
            public io.nop.stream.core.common.functions.sink.SinkConsistencyCapability getSinkConsistency() {
                return io.nop.stream.core.common.functions.sink.SinkConsistencyCapability.IDEMPOTENT;
            }
        }
        resolver.bindings.put("onceSink", new OnceSink());
        GraphIRBuilder b = new GraphIRBuilder();
        b.source("src1", s -> {
            s.getParams().put("bean", "srcFn");
            s.setParallelism(1);
            s.getOutputs().add("raw");
        });
        b.sink("snk1", s -> {
            s.getParams().put("bean", "onceSink");
            s.getParams().put("consistencyCapability", "TWO_PHASE_COMMIT");
            s.setInput("raw");
        });
        resolver.bindings.put("srcFn", new io.nop.stream.core.common.functions.source.SourceFunction<String>() {
            @Override
            public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<String> ctx) {
            }

            @Override
            public void cancel() {
            }
        });
        b.stream("raw", "src1", "snk1", st -> {
        });
        GraphIR ir = b.build();
        StreamJobBuilder jobBuilder = new StreamJobBuilder(ir, new AssemblyContext(resolver));
        // source/sink providers are compiled by IrJobGraphCompiler, not assemble() —
        // invoke the sink provider seam directly
        StreamException e = assertThrows(StreamException.class,
                () -> jobBuilder.sinkProvider(ir.getSinks().get(0)),
                "declared TWO_PHASE_COMMIT sink with an IDEMPOTENT function must fail typed");
        assertTrue(String.valueOf(e.getParams().get("detail")).contains("would be inert"),
                () -> "typed detail: " + e.getParams().get("detail"));
    }

    @Test
    void declaredCapabilityMatchAndDefaultExemptionPass() {
        MapResolver resolver = new MapResolver();
        class TpcSink implements io.nop.stream.core.common.functions.SinkFunction<String> {
            @Override
            public void consume(String value) {
            }

            @Override
            public io.nop.stream.core.common.functions.sink.SinkConsistencyCapability getSinkConsistency() {
                return io.nop.stream.core.common.functions.sink.SinkConsistencyCapability.TWO_PHASE_COMMIT;
            }
        }
        resolver.bindings.put("tpcSink", new TpcSink());
        GraphIRBuilder b = new GraphIRBuilder();
        b.source("src1", s -> {
            s.getParams().put("bean", "srcFn");
            s.setParallelism(1);
            s.getOutputs().add("raw");
        });
        b.sink("snk1", s -> {
            s.getParams().put("bean", "tpcSink");
            s.getParams().put("consistencyCapability", "TWO_PHASE_COMMIT");
            s.setInput("raw");
        });
        resolver.bindings.put("srcFn", new io.nop.stream.core.common.functions.source.SourceFunction<String>() {
            @Override
            public void run(io.nop.stream.core.common.functions.source.SourceFunction.SourceContext<String> ctx) {
            }

            @Override
            public void cancel() {
            }
        });
        b.stream("raw", "src1", "snk1", st -> {
        });
        // declared == actual → passes (Java API derives the declaration from the
        // function, so this is its steady-state shape)
        GraphIR ir = b.build();
        StreamJobBuilder jobBuilder = new StreamJobBuilder(ir, new AssemblyContext(resolver));
        assertDoesNotThrow(() -> jobBuilder.sinkProvider(ir.getSinks().get(0)));
    }

    @Test
    void undeclaredPlainUdfCarriesNoShardableDeclaration() {
        MapResolver resolver = new MapResolver();
        GraphIR ir = ir("filter", "f2", "plainFilter",
                io.nop.stream.core.common.functions.FilterFunction.class, resolver);
        JobAssembly assembly = new StreamJobBuilder(ir, new AssemblyContext(resolver)).assemble();
        assertNull(assembly.node("f2").getShardable(),
                "a plain (non-ParallelismCheckable) UDF carries no shardable declaration");
    }

    @Test
    void shardableDeclarationMismatchesFailClosed() {
        // Explicit pin: declaration says FALSE, the function's class implements
        // ParallelismCheckable — assembly fails closed (declaration/actual mismatch).
        MapResolver resolver = new MapResolver();
        class ShardedFilter implements io.nop.stream.core.common.functions.FilterFunction<String>,
                io.nop.stream.core.common.functions.source.ParallelismCheckable {
            @Override
            public boolean filter(String value) {
                return true;
            }

            @Override
            public void validateParallelism(int parallelism) {
            }
        }
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("s2", "filter", n -> {
            n.getParams().put("source", "sharded2");
            n.setShardable(Boolean.FALSE);
        });
        resolver.bindings.put("sharded2", new ShardedFilter());
        StreamException e = assertThrows(StreamException.class,
                () -> new StreamJobBuilder(b.build(), new AssemblyContext(resolver)).assemble(),
                "shardable=false with a ParallelismCheckable function must fail closed");
        assertTrue(String.valueOf(e.getMessage()).contains("mismatch"));
    }

    @Test
    void dslExplicitDeclarationWinsOverProbe() {
        MapResolver resolver = new MapResolver();
        class ShardedFilter implements io.nop.stream.core.common.functions.FilterFunction<String>,
                io.nop.stream.core.common.functions.source.ParallelismCheckable {
            @Override
            public boolean filter(String value) {
                return true;
            }

            @Override
            public void validateParallelism(int parallelism) {
            }
        }
        GraphIRBuilder b = new GraphIRBuilder();
        b.operator("s3", "filter", n -> {
            n.getParams().put("source", "sharded3");
            n.setShardable(Boolean.TRUE);
        });
        resolver.bindings.put("sharded3", new ShardedFilter());
        JobAssembly assembly = new StreamJobBuilder(b.build(), new AssemblyContext(resolver)).assemble();
        assertEquals(Boolean.TRUE, assembly.node("s3").getShardable(),
                "the DSL explicit declaration is preserved");
    }
}
