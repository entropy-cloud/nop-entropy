/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import java.util.Map;

import io.nop.stream.core.common.eventtime.WatermarkStrategy;
import io.nop.stream.core.common.functions.FilterFunction;
import io.nop.stream.core.common.functions.FlatMapFunction;
import io.nop.stream.core.common.functions.MapFunction;
import io.nop.stream.core.common.functions.ProcessFunction;
import io.nop.stream.core.common.functions.ReduceFunction;
import io.nop.stream.core.common.functions.RichFunction;
import io.nop.stream.core.common.functions.source.ParallelismCheckable;
import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.operators.StreamUnionOperator;
import io.nop.stream.core.operators.TimestampsAndWatermarksOperator;
import io.nop.stream.core.util.ShareableLeaves;

/**
 * The sole assembly point (graph-ir design §3.5): consumes a {@link GraphIR} plus an
 * {@link AssemblyContext} and produces the {@link JobAssembly} — the Provider wiring
 * graph. The builder NEVER instantiates an operator: every node yields an
 * {@link OperatorProvider} whose {@code setup(SubtaskCtx)} runs later, per subtask,
 * dereferencing bean/xpl declarations through the context's {@code FunctionResolver}.
 *
 * <p>Kind resolution surface (WI5): the core-resolvable kinds — map / filter /
 * flatMap / reduce (expression source), process (bean), union, timestamps-and-watermarks
 * (watermarkStrategyBean) — are resolved here. Declarative kinds whose operator
 * construction needs the flow-level registries (window / aggregate / join / cep /
 * sideOutput / custom / sqlTransform) fail typed at assembly until the IR-driven
 * execution path (WI6) wires their resolvers — no silent skip (No-Silent-No-Op).
 *
 * <p>Declarative shardability: a node's {@code shardable} declaration (DSL explicit)
 * wins; undeclared nodes are probed by bean type ({@code ParallelismCheckable} on the
 * resolved function's class, no instantiation) and the probe result is written back to
 * the spec. Setup-time mismatch between declaration and actual function capability
 * fails closed inside the provider contract.
 */
public class StreamJobBuilder {

    private final GraphIR ir;
    private final AssemblyContext ctx;

    public StreamJobBuilder(GraphIR ir, AssemblyContext ctx) {
        if (ir == null) {
            throw new IllegalArgumentException("StreamJobBuilder: ir is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("StreamJobBuilder: ctx is null");
        }
        this.ir = ir;
        this.ctx = ctx;
    }

    public JobAssembly assemble() {
        JobAssembly assembly = new JobAssembly();
        if (ir.getOperators() != null) {
            for (GraphNode node : ir.getOperators()) {
                assembly.add(assembleNode(node));
            }
        }
        return assembly;
    }

    private JobAssembly.NodeAssembly assembleNode(GraphNode node) {
        OperatorProvider provider = resolveProvider(node);
        Boolean shardable = resolveShardable(node);
        return new JobAssembly.NodeAssembly(node, provider, shardable);
    }

    /**
     * Declaration wins; undeclared nodes are probed from the resolved function's
     * class (no instantiation). A {@code FALSE} declaration with a function that
     * actually implements {@code ParallelismCheckable} is a spec/actual mismatch —
     * fail closed (design §3.5).
     */
    private Boolean resolveShardable(GraphNode node) {
        Boolean declared = node.getShardable();
        Object fn = resolvedFunctionOrNull(node);
        if (fn != null && fn.getClass() != null
                && ParallelismCheckable.class.isAssignableFrom(fn.getClass())) {
            // The endpoint declares per-subtask sharding semantics; it validated the
            // effective parallelism through its own contract at deployment.
            if (Boolean.FALSE.equals(declared)) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "node '" + node.getId() + "' is declared shardable=false but its function "
                                + fn.getClass().getName() + " implements ParallelismCheckable — "
                                + "declaration/actual capability mismatch (fail-closed)");
            }
            return Boolean.TRUE;
        }
        return declared;
    }

    private Object resolvedFunctionOrNull(GraphNode node) {
        String ref = functionRefOrNull(node);
        if (ref == null) {
            return null;
        }
        Class<?> expected = expectedFunctionType(node);
        if (expected == null) {
            return null;
        }
        return ctx.getFunctionResolver().resolve(ref, expected);
    }

    private String functionRefOrNull(GraphNode node) {
        Object source = node.getParams().get("source");
        if (source != null) {
            return String.valueOf(source);
        }
        Object bean = node.getParams().get("bean");
        return bean != null ? String.valueOf(bean) : null;
    }

    private Class<?> expectedFunctionType(GraphNode node) {
        return switch (node.getKind()) {
            case "map" -> MapFunction.class;
            case "filter" -> FilterFunction.class;
            case "flatMap" -> FlatMapFunction.class;
            case "reduce" -> ReduceFunction.class;
            case "process" -> ProcessFunction.class;
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    private OperatorProvider resolveProvider(GraphNode node) {
        String kind = node.getKind();
        Map<String, Object> params = node.getParams();
        switch (kind) {
            case "map":
                MapFunction<Object, Object> mapper =
                        (MapFunction<Object, Object>) resolve(params.get("source"), node, MapFunction.class);
                return freefn -> new io.nop.stream.core.operators.StreamMap<>(mapper);
            case "filter":
                FilterFunction<Object> filter =
                        (FilterFunction<Object>) resolve(params.get("source"), node, FilterFunction.class);
                return freefn -> new io.nop.stream.core.operators.StreamFilter<>(filter);
            case "flatMap":
                FlatMapFunction<Object, Object> flatMapper =
                        (FlatMapFunction<Object, Object>) resolve(params.get("source"), node, FlatMapFunction.class);
                return freefn -> new io.nop.stream.core.operators.StreamFlatMap<>(flatMapper);
            case "reduce":
                ReduceFunction<Object> reducer =
                        (ReduceFunction<Object>) resolve(params.get("source"), node, ReduceFunction.class);
                return freefn -> new io.nop.stream.core.operators.StreamReduceOperator<>(reducer);
            case "process": {
                Object fn = resolve(params.get("bean"), node, ProcessFunction.class);
                if (fn instanceof RichFunction
                        && !ShareableLeaves.declaresSharedSemantics(fn)) {
                    // Same fail-closed contract as ProcessOperator.provider(): a shared
                    // RichFunction instance collapses parallel subtasks' RuntimeContext.
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "node '" + node.getId() + "': ProcessFunction bean "
                                    + fn.getClass().getName() + " implements RichFunction without declared "
                                    + "subtask semantics — annotate it @Shareable (stateless) or provide a "
                                    + "per-subtask factory resolver");
                }
                ProcessFunction<Object, Object> processFn = (ProcessFunction<Object, Object>) fn;
                return freefn -> new io.nop.stream.core.operators.ProcessOperator<>(processFn);
            }
            case "union":
                return freefn -> new StreamUnionOperator<>();
            case "timestamps-and-watermarks": {
                Object strategyBean = params.get("watermarkStrategyBean");
                if (strategyBean == null) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "node '" + node.getId() + "': timestamps-and-watermarks requires "
                                    + "watermarkStrategyBean");
                }
                WatermarkStrategy<Object> strategy = (WatermarkStrategy<Object>)
                        ctx.getFunctionResolver().resolve(String.valueOf(strategyBean), WatermarkStrategy.class);
                long interval = params.get("watermarkInterval") instanceof Number n
                        ? n.longValue() : 200L;
                return freefn -> new TimestampsAndWatermarksOperator<>(strategy, interval);
            }
            default:
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "node '" + node.getId() + "' kind '" + kind + "' is not resolvable by the core "
                                + "assembly layer — window/aggregate/join/cep/sideOutput/custom/sqlTransform "
                                + "kinds are resolved by the flow-level resolution layer wired with the "
                                + "IR-driven execution path (graph-ir roadmap WI6)");
        }
    }

    /**
     * WI6: source spec → operator provider. A bean declaration resolves through the
     * FunctionResolver (custom SourceFunction beans); a connector name resolves through
     * the connector catalog (function factories → StreamSourceOperator, split factories
     * → SourceReaderOperator). The spec's shardable declaration flows into the
     * vertex declaration.
     */
    @SuppressWarnings("unchecked")
    public OperatorProvider sourceProvider(io.nop.stream.core.model.graph.GraphSourceSpec spec) {
        Object bean = spec.getParams().get("bean");
        if (bean != null) {
            io.nop.stream.core.common.functions.source.SourceFunction<Object> fn =
                    (io.nop.stream.core.common.functions.source.SourceFunction<Object>)
                            ctx.getFunctionResolver().resolve(String.valueOf(bean),
                                    io.nop.stream.core.common.functions.source.SourceFunction.class);
            return fnCtx -> new io.nop.stream.core.operators.StreamSourceOperator<>(fn, null);
        }
        io.nop.stream.core.connector.registry.StreamConnectorCatalog catalog = ctx.getConnectorCatalog();
        if (catalog == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "source '" + spec.getId() + "' connector '" + spec.getConnector()
                            + "' requires a connector catalog in the AssemblyContext");
        }
        io.nop.stream.core.connector.registry.StreamConnectorRegistry registry = catalog.getRegistry();
        io.nop.stream.core.connector.registry.IStreamConnectorFactory factory =
                registry.resolveSourceFactory(spec.getConnector());
        Object endpoint;
        if (factory instanceof io.nop.stream.core.connector.registry.IStreamSourceFunctionFactory functionFactory) {
            endpoint = functionFactory.createSourceFunction(
                    new io.nop.stream.core.connector.registry.StreamConnectorConfig(
                            spec.getConnector(), spec.getParams()));
        } else if (factory instanceof io.nop.stream.core.connector.registry.IStreamSplitSourceFactory splitFactory) {
            endpoint = splitFactory.createSource(
                    new io.nop.stream.core.connector.registry.StreamConnectorConfig(
                            spec.getConnector(), spec.getParams()));
        } else {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "source '" + spec.getId() + "' connector '" + spec.getConnector()
                            + "' factory implements no known source contract");
        }
        if (endpoint instanceof io.nop.stream.core.common.functions.source.SourceFunction) {
            io.nop.stream.core.common.functions.source.SourceFunction<Object> fn =
                    (io.nop.stream.core.common.functions.source.SourceFunction<Object>) endpoint;
            return fnCtx -> new io.nop.stream.core.operators.StreamSourceOperator<>(fn, null);
        }
        if (endpoint instanceof io.nop.stream.core.source.Source) {
            io.nop.stream.core.source.Source<Object, ? extends io.nop.stream.core.source.SourceSplit, ?> src =
                    (io.nop.stream.core.source.Source<Object, ? extends io.nop.stream.core.source.SourceSplit, ?>) endpoint;
            return fnCtx -> new io.nop.stream.core.operators.SourceReaderOperator<>(src, Math.abs(spec.getId().hashCode()));
        }
        throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                "source '" + spec.getId() + "' connector '" + spec.getConnector()
                        + "' resolved to unsupported endpoint type " + endpoint.getClass().getName());
    }

    /**
     * WI6: sink spec → operator provider (bean ref or connector factory). The sink
     * operator provider shares the resolved function per the StreamSinkOperator
     * contract (2PC functions instantiate per subtask inside setup).
     */
    @SuppressWarnings("unchecked")
    public OperatorProvider sinkProvider(io.nop.stream.core.model.graph.GraphSinkSpec spec) {
        Object bean = spec.getParams().get("bean");
        io.nop.stream.core.common.functions.SinkFunction<Object> fn;
        if (bean != null) {
            fn = (io.nop.stream.core.common.functions.SinkFunction<Object>)
                    ctx.getFunctionResolver().resolve(String.valueOf(bean),
                            io.nop.stream.core.common.functions.SinkFunction.class);
        } else {
            io.nop.stream.core.connector.registry.StreamConnectorCatalog catalog = ctx.getConnectorCatalog();
            if (catalog == null) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "sink '" + spec.getId() + "' connector '" + spec.getConnector()
                                + "' requires a connector catalog in the AssemblyContext");
            }
            fn = (io.nop.stream.core.common.functions.SinkFunction<Object>) catalog.getRegistry()
                    .resolveSinkFactory(spec.getConnector())
                    .createSink(new io.nop.stream.core.connector.registry.StreamConnectorConfig(
                            spec.getConnector(), spec.getParams()));
        }
        return fnCtx -> new io.nop.stream.core.operators.StreamSinkOperator<>(fn);
    }

    @SuppressWarnings("unchecked")
    private <F> F resolve(Object ref, GraphNode node, Class<F> expectedType) {
        if (ref == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + node.getId() + "' kind '" + node.getKind()
                            + "' requires a function declaration (source/bean) in params");
        }
        return (F) ctx.getFunctionResolver().resolve(String.valueOf(ref), expectedType);
    }
}
