/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import java.util.HashMap;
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
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.operators.StreamUnionOperator;
import io.nop.stream.core.operators.TimestampsAndWatermarksOperator;
import io.nop.stream.core.util.ShareableLeaves;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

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

    /** Pluggable per-kind resolvers (higher layers; run before built-in kinds). */
    private final Map<String, NodeKindResolver> kindResolvers = new HashMap<>();

    public StreamJobBuilder registerKindResolver(String kind, NodeKindResolver resolver) {
        if (kind == null || resolver == null) {
            throw new IllegalArgumentException("registerKindResolver: kind/resolver is null");
        }
        kindResolvers.put(kind, resolver);
        return this;
    }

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
        Object preResolved = preResolvedFunction(node);
        if (preResolved != null) {
            return preResolved;
        }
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

    private Object preResolvedFunction(GraphNode node) {
        Object fn = ctx.functionById(node.getId());
        if (fn != null && expectedFunctionType(node) != null
                && !expectedFunctionType(node).isInstance(fn)) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + node.getId() + "' pre-resolved function "
                            + fn.getClass().getName() + " does not implement "
                            + expectedFunctionType(node).getName());
        }
        return fn;
    }

    /** inline expr source 优先，bean 引用其次（normalize 的参数面同样顺序）。 */
    private static Object fnRef(Map<String, Object> params) {
        Object source = params.get("source");
        return source != null ? source : params.get("bean");
    }

    /**
     * F-nop-stream-core-part1-03: the same fail-closed contract the process branch
     * enforces, applied to map/filter/flatMap/reduce — a RichFunction using
     * RuntimeContext/keyed state shared across parallel subtasks collapses the
     * RuntimeContext to whichever subtask last touched it.
     */
    private void requireNonRichOrShared(GraphNode node, Object fn) {
        if (fn instanceof RichFunction && !ShareableLeaves.declaresSharedSemantics(fn)) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + node.getId() + "': function " + fn.getClass().getName()
                            + " implements RichFunction without declared subtask semantics — "
                            + "annotate it @Shareable (stateless) or provide a per-subtask "
                            + "factory resolver (same fail-closed contract as process nodes)");
        }
    }

    private Class<?> expectedFunctionType(GraphNode node) {
        return switch (node.getKind()) {
            case "map" -> MapFunction.class;
            case "filter" -> FilterFunction.class;
            case "flatMap" -> FlatMapFunction.class;
            case "reduce" -> ReduceFunction.class;
            case "process" -> node.getKeying() != null
                    ? io.nop.stream.core.common.functions.KeyedProcessFunction.class
                    : ProcessFunction.class;
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    private OperatorProvider resolveProvider(GraphNode node) {
        NodeKindResolver external = kindResolvers.get(node.getKind());
        if (external != null) {
            OperatorProvider resolved = external.resolve(node, ctx);
            if (resolved != null) {
                return resolved;
            }
        }
        String kind = node.getKind();
        Map<String, Object> params = node.getParams();
        switch (kind) {
            case "map":
                MapFunction<Object, Object> mapper =
                        (MapFunction<Object, Object>) resolve(fnRef(params), node, MapFunction.class);
                requireNonRichOrShared(node, mapper);
                return freefn -> new io.nop.stream.core.operators.StreamMap<>(mapper);
            case "filter":
                FilterFunction<Object> filter =
                        (FilterFunction<Object>) resolve(fnRef(params), node, FilterFunction.class);
                requireNonRichOrShared(node, filter);
                return freefn -> new io.nop.stream.core.operators.StreamFilter<>(filter);
            case "flatMap":
                FlatMapFunction<Object, Object> flatMapper =
                        (FlatMapFunction<Object, Object>) resolve(fnRef(params), node, FlatMapFunction.class);
                requireNonRichOrShared(node, flatMapper);
                return freefn -> new io.nop.stream.core.operators.StreamFlatMap<>(flatMapper);
            case "reduce":
                // Plan 2599 Gap #1: a <window> → <reduce> collapses the virtual window onto
                // the reduce node (node.getWindow() != null); route it through
                // windowOperatorProvider so it runs as a windowed reduce rather than
                // degrading to a windowless running StreamReduceOperator.
                if (node.getWindow() != null) {
                    return windowOperatorProvider(node);
                }
                ReduceFunction<Object> reducer =
                        (ReduceFunction<Object>) resolve(fnRef(params), node, ReduceFunction.class);
                requireNonRichOrShared(node, reducer);
                return freefn -> new io.nop.stream.core.operators.StreamReduceOperator<>(reducer);
            case "process": {
                // Plan 2599 Gap #3: align keyed process type contract with Path A
                // (AdvancedTransforms.buildProcess): a keyed process node requires
                // KeyedProcessFunction (rejecting plain non-keyed ProcessFunction).
                Class<?> expectedProcessType = node.getKeying() != null
                        ? io.nop.stream.core.common.functions.KeyedProcessFunction.class
                        : ProcessFunction.class;
                Object fn = resolve(params.get("bean"), node, expectedProcessType);
                // WI5 contract parity with ProcessOperator.provider(): per-subtask
                // factory delegates to the operator's own provider (fail-closed for
                // RichFunction UDFs that declare neither @Shareable nor a factory)
                if (fn instanceof io.nop.stream.core.common.functions.PerSubtaskFactory) {
                    io.nop.stream.core.operators.ProcessOperator<Object, Object> op =
                            new io.nop.stream.core.operators.ProcessOperator<>(
                                    (ProcessFunction<Object, Object>) fn);
                    return op.provider();
                }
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
            case "custom": {
                Object fnRef = node.getParams().get("bean");
                if (fnRef == null) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "custom node '" + node.getId() + "' requires its customType bean "
                                    + "(params.bean)");
                }
                io.nop.stream.core.operators.OneInputStreamOperator<Object, Object> operator =
                        (io.nop.stream.core.operators.OneInputStreamOperator<Object, Object>)
                                ctx.getFunctionResolver().resolve(String.valueOf(fnRef),
                                        io.nop.stream.core.operators.OneInputStreamOperator.class);
                if (operator.isShareable()) {
                    return freeCtx -> operator;
                }
                return operator.provider();
            }
            case "window":
            case "aggregate":
                return windowOperatorProvider(node);
            case "timestamps-and-watermarks": {
                // WI9: a launcher-bound compiled strategy (xpl assigner/generator
                // bodies) wins over the bean-ref declaration
                Object bound = ctx.functionById(node.getId());
                WatermarkStrategy<Object> strategy;
                if (bound instanceof WatermarkStrategy) {
                    strategy = (WatermarkStrategy<Object>) bound;
                } else {
                    Object strategyBean = params.get("watermarkStrategyBean");
                    if (strategyBean == null) {
                        throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                                "node '" + node.getId() + "': timestamps-and-watermarks requires "
                                        + "watermarkStrategyBean or a launcher-bound compiled strategy");
                    }
                    strategy = (WatermarkStrategy<Object>)
                            ctx.getFunctionResolver().resolve(String.valueOf(strategyBean), WatermarkStrategy.class);
                }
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
        // Plan 2599 Gap #2: pre-resolved compiled functions (e.g. XplSourceFunction bound
        // under spec.getId() by IrStreamLauncher.compile) take precedence over bean/catalog.
        Object preResolved = ctx.functionById(spec.getId());
        Object bean = spec.getParams().get("bean");
        if (preResolved != null || bean != null) {
            Object resolved = preResolved != null
                    ? preResolved
                    : ctx.getFunctionResolver().resolve(String.valueOf(bean), Object.class);
            // S-E2: the raw API face binds SourceFunction OR Source objects under the
            // bean ref — resolve by the object's actual contract, never a hard cast
            if (resolved instanceof io.nop.stream.core.common.functions.source.SourceFunction) {
                io.nop.stream.core.common.functions.source.SourceFunction<Object> fn =
                        (io.nop.stream.core.common.functions.source.SourceFunction<Object>) resolved;
                checkDeclaredCapability(spec.getId(), "source",
                        spec.getParams().get("consistencyCapability"),
                        fn.getSourceConsistency().name());
                Object tableId = spec.getParams().get("declaredTableId");
                final String declaredTableId = tableId != null ? String.valueOf(tableId) : null;
                // FDP-2 (plan 2026-12-02 post-2597 Phase 3): the bean/xpl-form source's
                // rateLimit declaration is consumed here with the same path-A semantics
                // (token bucket wrap; 0/0 = unwrapped) — the declaration used to die in
                // the IR params on this branch.
                final io.nop.stream.core.common.functions.source.SourceFunction<Object> limitedFn =
                        wrapRateLimitDeclaration(spec, fn);
                // Plan 2648 Phase 1 (F-nop-stream-core-part1-01): the per-subtask
                // SubtaskShardedSourceFunction contract is owned by the operator's own
                // provider() — assembly must not re-create the shared template path.
                return new io.nop.stream.core.operators.StreamSourceOperator<>(limitedFn,
                        declaredTableId).provider();
            }
            if (resolved instanceof io.nop.stream.core.source.Source) {
                io.nop.stream.core.source.Source<Object, ? extends io.nop.stream.core.source.SourceSplit, ?> src =
                        (io.nop.stream.core.source.Source<Object, ? extends io.nop.stream.core.source.SourceSplit, ?>) resolved;
                return fnCtx -> new io.nop.stream.core.operators.SourceReaderOperator<>(src,
                        sourceCoordinatorKey(spec.getId()));
            }
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "source '" + spec.getId() + "' "
                            + (preResolved != null ? "pre-resolved function" : "bean '" + bean + "'")
                            + " resolved to unsupported endpoint type " + resolved.getClass().getName());
        }
        if (spec.getParams().get("source") != null && spec.getConnector() == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "source '" + spec.getId() + "' declares an inline xpl body but no compiled "
                            + "SourceFunction was bound under '" + spec.getId()
                            + "' — use the compiled-model IrStreamLauncher overload");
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
                    (io.nop.stream.core.common.functions.source.SourceFunction) endpoint;
            checkDeclaredCapability(spec.getId(), "source",
                    spec.getParams().get("consistencyCapability"),
                    fn.getSourceConsistency().name());
            // WI6: the connector-function path consumes the declared tableId the same
            // way the bean path does — value-level metadata priority (declared beats
            // absent); a connector that stamps its own tableId keeps the declared value.
            Object tableId = spec.getParams().get("declaredTableId");
            final String declaredTableId = tableId != null ? String.valueOf(tableId) : null;
            // Plan 2648 Phase 1: same delegation as the bean branch — the connector
            // function path must honor forSubtaskIndex for sharded sources.
            return new io.nop.stream.core.operators.StreamSourceOperator<>(fn,
                    declaredTableId).provider();
        }
        if (endpoint instanceof io.nop.stream.core.source.Source) {
            io.nop.stream.core.source.Source<Object, ? extends io.nop.stream.core.source.SourceSplit, ?> src =
                    (io.nop.stream.core.source.Source<Object, ? extends io.nop.stream.core.source.SourceSplit, ?>) endpoint;
            return fnCtx -> new io.nop.stream.core.operators.SourceReaderOperator<>(src, sourceCoordinatorKey(spec.getId()));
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
        // Plan 2599 Gap #2: pre-resolved compiled functions (e.g. XplSinkFunction bound
        // under spec.getId() by IrStreamLauncher.compile) take precedence over bean/catalog.
        Object preResolved = ctx.functionById(spec.getId());
        Object bean = spec.getParams().get("bean");
        io.nop.stream.core.common.functions.SinkFunction<Object> fn;
        if (preResolved != null) {
            if (!(preResolved instanceof io.nop.stream.core.common.functions.SinkFunction)) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "sink '" + spec.getId() + "' pre-resolved function "
                                + preResolved.getClass().getName()
                                + " does not implement SinkFunction");
            }
            fn = (io.nop.stream.core.common.functions.SinkFunction<Object>) preResolved;
        } else if (bean != null) {
            fn = (io.nop.stream.core.common.functions.SinkFunction<Object>)
                    ctx.getFunctionResolver().resolve(String.valueOf(bean),
                            io.nop.stream.core.common.functions.SinkFunction.class);
        } else if (spec.getParams().get("source") != null && spec.getConnector() == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "sink '" + spec.getId() + "' declares an inline xpl body but no compiled "
                            + "SinkFunction was bound under '" + spec.getId()
                            + "' — use the compiled-model IrStreamLauncher overload");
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
        // 2PC contract parity with StreamSinkOperator.provider(): a two-phase-commit
        // sink holds per-subtask mutable state (current-epoch buffer, pendingCommits,
        // in-flight commit guard), so each subtask must get an independent instance
        // carrying the deployment TaskLocation — sharing the template instance across
        // subtasks makes every subtask's saveState(epochId) overwrite the others'
        // batches and dedupe each other's commits (silent exactly-once loss).
        checkDeclaredCapability(spec.getId(), "sink",
                spec.getParams().get("consistencyCapability"),
                fn.getSinkConsistency().name());
        // Single dispatch point: delegate to StreamSinkOperator.providerFor so the
        // 2PC per-subtask contract stays in one place (parity with provider()).
        return io.nop.stream.core.operators.StreamSinkOperator.providerFor(fn);
    }

    /**
     * FDP-2 (plan 2026-12-02 post-2597 Phase 3): consumes the declared
     * {@code rateLimitRowsPerSecond}/{@code rateLimitBytesPerSecond} on the bean/xpl
     * source branch with the path-A semantics (U3, plan 2376): negative declarations
     * typed-reject, 0/0 returns the delegate unwrapped, otherwise the function is
     * wrapped in {@link io.nop.stream.core.source.RateLimitedSourceFunction} (the
     * engine-side token bucket — rate limiting IS backpressure).
     */
    public static io.nop.stream.core.common.functions.source.SourceFunction<Object> wrapRateLimitDeclaration(
            io.nop.stream.core.model.graph.GraphSourceSpec spec,
            io.nop.stream.core.common.functions.source.SourceFunction<Object> fn) {
        long rows = nonNegativeLongParam(spec, "rateLimitRowsPerSecond");
        long bytes = nonNegativeLongParam(spec, "rateLimitBytesPerSecond");
        if (rows == 0 && bytes == 0) {
            return fn;
        }
        return new io.nop.stream.core.source.RateLimitedSourceFunction<>(fn,
                new io.nop.stream.core.source.SourceRateLimiter(rows, bytes));
    }

    private static long nonNegativeLongParam(io.nop.stream.core.model.graph.GraphSourceSpec spec,
                                             String key) {
        Object v = spec.getParams().get(key);
        if (v == null) {
            return 0L;
        }
        long value = v instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(v));
        if (value < 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "source '" + spec.getId() + "' declares " + key + "=" + value
                            + " — rate-limit declarations must not be negative (0 ="
                            + " unlimited; rate limiting IS backpressure)");
        }
        return value;
    }

    /**
     * WI6 声明契约对齐（legacy declared-fidelity check 等价）：endpoint 的 declared
     * consistencyCapability 必须与解析出的函数实际能力一致——引擎按函数能力做
     * connector consistency 校验，偏离的声明是惰性声明（inert declaration）。
     * AT_LEAST_ONCE（xdef 默认值，解析期强制注入）与未声明（程序化通路可选）豁免。
     */
    private static void checkDeclaredCapability(String id, String kind, Object declared,
                                                String actual) {
        if (declared == null || actual == null) {
            return;
        }
        String declaredName = String.valueOf(declared);
        if ("AT_LEAST_ONCE".equals(declaredName) || declaredName.equals(actual)) {
            return;
        }
        throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                kind + " '" + id + "' declares consistencyCapability=" + declaredName
                        + " but the resolved function provides " + actual
                        + "; the engine validates connector consistency against the function,"
                        + " so the declaration would be inert — align the declaration with the"
                        + " function or switch to a function providing the declared capability");
    }

    /**
     * WI6 S-D: declarative window node → {@code WindowOperator} via the core
     * {@code IWindowOperatorFactory} (the same factory the DataStream windowed path
     * uses). The IR WindowSpec (normalized: no refs, no defaults) maps to an assigner
     * instance (TUMBLE/HOP/SESSION × event/processing time from config.duration/slide/
     * gap), the node's keying supplies the KeySelector, and the window function is a
     * bean ref (reduce / aggregate / apply per params.function, default reduce).
     * expr-based aggregation (fnId/expr, SQL surface) resolves at the flow level
     * (WI9-adjacent) and fails typed here.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private OperatorProvider windowOperatorProvider(GraphNode node) {
        io.nop.stream.core.model.graph.WindowSpec spec = node.getWindow();
        if (spec == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + node.getId() + "' kind '" + node.getKind()
                            + "' requires a window declaration");
        }
        if (node.getKeying() == null || node.getKeying().getKeyExpr() == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "window node '" + node.getId() + "' requires keyed input (HASH stream + "
                            + "keying declaration) — non-keyed windows are not a supported shape");
        }
        io.nop.stream.core.common.functions.KeySelector keySelector =
                (io.nop.stream.core.common.functions.KeySelector) ctx.getFunctionResolver()
                        .resolve(node.getKeying().getKeyExpr(),
                                io.nop.stream.core.common.functions.KeySelector.class);

        io.nop.stream.core.windowing.assigners.WindowAssigner assigner =
                assignerFor(spec);
        // FDP-4 (plan 2026-12-02 post-2597 Phase 3): consume the declared window
        // layers instead of hard-coding the EventTimeTrigger. triggerId / emit=UPDATE
        // resolve through the launcher-bound trigger ("trigger@<nodeId>" — the flow
        // launch face pre-resolves the declaration via the shared WindowTriggerCatalog);
        // earlyResultsPeriod maps to ContinuousEventTimeTrigger; lateData routes to the
        // declared tag; evictorId resolves through the launcher-bound evictor. The WI37
        // trigger-slot mutual exclusion is enforced at this single IR-face point.
        java.util.Map<String, Object> winCfg = spec.getConfig();
        String triggerId = textParam(winCfg, "triggerId");
        String evictorId = textParam(winCfg, "evictorId");
        String earlyPeriod = textParam(winCfg, "earlyResultsPeriod");
        String lateData = textParam(winCfg, "lateData");
        boolean emitUpdate = "UPDATE".equals(spec.getEmit());
        int triggerSlotFaces = (triggerId != null ? 1 : 0) + (emitUpdate ? 1 : 0)
                + (earlyPeriod != null ? 1 : 0);
        if (triggerSlotFaces > 1) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "window node '" + node.getId() + "': the trigger slot is owned by ONE"
                            + " of triggerId, emit=\"UPDATE\", earlyResultsPeriod — found "
                            + triggerSlotFaces + " competing declarations");
        }
        io.nop.stream.core.windowing.triggers.Trigger<?, ?> trigger =
                io.nop.stream.core.windowing.triggers.EventTimeTrigger.create();
        if (triggerId != null) {
            Object bound = ctx.functionById("trigger@" + node.getId());
            if (!(bound instanceof io.nop.stream.core.windowing.triggers.Trigger)) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "window node '" + node.getId() + "' declares triggerId='" + triggerId
                                + "' but no trigger was bound under 'trigger@" + node.getId()
                                + "' — the IR launch face must pre-resolve the declared"
                                + " trigger (WindowTriggerCatalog); an unresolved trigger"
                                + " declaration would silently fall back to the default");
            }
            trigger = (io.nop.stream.core.windowing.triggers.Trigger<?, ?>) bound;
        } else if (emitUpdate) {
            // path-A parity (WI37): emit=UPDATE owns the trigger slot with
            // EmitUpdateTrigger — a core class, constructible here without a launcher
            // binding (programmatic-IR compile face has no launch pre-resolution)
            trigger = new io.nop.stream.core.windowing.triggers.EmitUpdateTrigger<>();
        } else if (earlyPeriod != null) {
            long period = durationMillis(earlyPeriod, null);
            if (period <= 0) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "window node '" + node.getId() + "' declares earlyResultsPeriod='"
                                + earlyPeriod + "' — a positive duration is required");
            }
            trigger = io.nop.stream.core.windowing.triggers.ContinuousEventTimeTrigger.of(
                    java.time.Duration.ofMillis(period));
        }
        // Plan 2599 new diff #3: consume declared accumulationMode & maxDelay with
        // Path A parity (AdvancedTransforms.buildWindow): ACCUMULATING_AND_RETRACTING
        // typed-rejects; emit=UPDATE forces ACCUMULATING; otherwise parse declared
        // accumulationMode (default DISCARDING); maxDelay > 0 flows into WindowSpec.
        String accModeText = textParam(winCfg, "accumulationMode");
        io.nop.stream.core.windowing.AccumulationMode accumulationMode =
                io.nop.stream.core.windowing.AccumulationMode.DISCARDING;
        if (accModeText != null) {
            try {
                accumulationMode = io.nop.stream.core.windowing.AccumulationMode.valueOf(accModeText);
            } catch (IllegalArgumentException e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "window node '" + node.getId() + "' declares unknown accumulationMode='"
                                + accModeText + "'");
            }
            if (accumulationMode == io.nop.stream.core.windowing.AccumulationMode.ACCUMULATING_AND_RETRACTING) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "window node '" + node.getId() + "' declares accumulationMode=ACCUMULATING_AND_RETRACTING"
                                + " which is unsupported (spec-only)");
            }
        }
        if (emitUpdate) {
            accumulationMode = io.nop.stream.core.windowing.AccumulationMode.ACCUMULATING;
        }
        long maxDelay = winCfg != null && winCfg.get("maxDelay") != null
                ? durationMillis(winCfg.get("maxDelay"), null) : 0L;
        io.nop.stream.core.operators.WindowSpec windowSpec =
                io.nop.stream.core.operators.WindowSpec.builder(assigner, keySelector, String.class)
                        .trigger(trigger)
                        .elementType(Object.class)
                        .allowedLateness(spec.getAllowedLatenessMs() == null ? 0L : spec.getAllowedLatenessMs())
                        .maxDelay(Math.max(0L, maxDelay))
                        .accumulationMode(accumulationMode)
                        .build();
        if (evictorId != null) {
            Object bound = ctx.functionById("evictor@" + node.getId());
            if (!(bound instanceof io.nop.stream.core.windowing.evictors.Evictor)) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "window node '" + node.getId() + "' declares evictorId='" + evictorId
                                + "' but no evictor was bound under 'evictor@" + node.getId()
                                + "' — the IR launch face must pre-resolve the declared"
                                + " evictor; an unresolved evictor declaration would silently"
                                + " never prune the fired pane");
            }
            windowSpec = io.nop.stream.core.operators.WindowSpec.builder(windowSpec)
                    .evictor((io.nop.stream.core.windowing.evictors.Evictor) bound)
                    .build();
        }
        if (lateData != null) {
            windowSpec = io.nop.stream.core.operators.WindowSpec.builder(windowSpec)
                    .lateDataOutputTag(new io.nop.stream.core.util.OutputTag<>(lateData,
                            io.nop.stream.core.common.typeinfo.UnknownTypeInformation.INSTANCE))
                    .build();
        }

        // pre-resolved compiled function (launcher-bound by node id) wins; otherwise
        // the declaration ref resolves through the bean/expr surface
        Object preResolved = preResolvedFunction(node);
        Object fnRef = preResolved != null ? preResolved
                : node.getParams().containsKey("bean")
                ? node.getParams().get("bean") : node.getParams().containsKey("fnId")
                ? node.getParams().get("fnId") : node.getParams().get("source");
        if (fnRef == null) {
            // WI6 声明契约对齐：aggregate 节点缺函数声明的专用归因（declared fnId/expr
            // 是 SQL 面声明——它们尚未有 core 装配消费面，不得伪装成缺 bean）
            boolean declaredExprAgg = node.getParams().containsKey("fnId")
                    || node.getParams().containsKey("expr");
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    declaredExprAgg
                            ? "aggregate node '" + node.getId()
                                    + "' declares expr-based aggregation (fnId/expr), which has "
                                    + "no core assembly consumer yet (WI9-adjacent SQL surface) — "
                                    + "declare a window function bean (params.bean) instead"
                            : "window node '" + node.getId()
                                    + "' requires a window function bean (params.bean); expr-based "
                                    + "aggregation (fnId/expr) resolves at the flow level (WI9-adjacent)");
        }
        // default window function by kind: <aggregate> beans are AggregateFunctions,
        // plain windowed nodes default to reduce (the WindowedStream API defaults)
        String defaultFunction = "aggregate".equals(node.getKind()) ? "aggregate" : "reduce";
        String function = String.valueOf(node.getParams().getOrDefault("function", defaultFunction));
        io.nop.stream.core.operators.IWindowOperatorFactory factory =
                new io.nop.stream.core.operators.windowing.WindowOperatorFactoryImpl();
        final io.nop.stream.core.operators.WindowSpec ws = windowSpec;
        final Object fn = preResolved != null ? preResolved
                : ctx.getFunctionResolver().resolve(String.valueOf(fnRef), Object.class);
        // F-nop-stream-core-part1-05: type-check the resolved window function at
        // assembly time — the previous bare cast surfaced a ClassCastException only
        // at subtask setup, far from the declaration that caused it.
        Class<?> expectedWindowFnType = switch (function) {
            case "aggregate" -> io.nop.stream.core.common.functions.AggregateFunction.class;
            case "apply" -> io.nop.stream.core.common.functions.WindowFunction.class;
            default -> io.nop.stream.core.common.functions.ReduceFunction.class;
        };
        if (!expectedWindowFnType.isInstance(fn)) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "window node '" + node.getId() + "' function='" + function + "' resolved "
                            + fn.getClass().getName() + " which does not implement "
                            + expectedWindowFnType.getName());
        }
        return freeCtx -> {
            switch (function) {
                case "aggregate":
                    return factory.createAggregateOperator(ws,
                            (io.nop.stream.core.common.functions.AggregateFunction) fn,
                            (Class) java.util.Map.class);
                case "apply":
                    return factory.createApplyOperator(ws,
                            (io.nop.stream.core.common.functions.WindowFunction) fn);
                default:
                    return factory.createReduceOperator(ws,
                            (io.nop.stream.core.common.functions.ReduceFunction) fn);
            }
        };
    }

    /** FDP-4: config map text value (blank = undeclared). */
    private static String textParam(java.util.Map<String, Object> cfg, String key) {
        Object v = cfg == null ? null : cfg.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * Window duration config value → millis: a Number is millis; a String is the
     * DSL duration text ("500", "500ms", "5s", "2m") — the same surface the
     * legacy windowingStrategies declarations carry.
     */
    private static long durationMillis(Object primary, Object fallback) {
        Object v = primary != null ? primary : fallback;
        if (v == null) {
            return 0L;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) {
            return 0L;
        }
        try {
            if (s.endsWith("ms")) {
                return Long.parseLong(s.substring(0, s.length() - 2).trim());
            }
            if (s.endsWith("s")) {
                return Long.parseLong(s.substring(0, s.length() - 1).trim()) * 1000L;
            }
            if (s.endsWith("m")) {
                return Long.parseLong(s.substring(0, s.length() - 1).trim()) * 60_000L;
            }
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            // F-nop-stream-core-part1-05: a malformed duration text surfaces as a
            // typed StreamException, not a bare NumberFormatException.
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "invalid window duration text '" + s + "' — expected a millis number,"
                            + " \"500ms\", \"5s\" or \"2m\"");
        }
    }

    /**
     * Audit 2026-12-30 (model finding 7): numeric coordinator identity derived from the
     * source spec id. {@code Math.abs(hashCode)} returned a NEGATIVE key for ids hashing
     * to {@link Integer#MIN_VALUE} (abs is a total no-op there), and the plain hashCode
     * collides with operator-vertex numeric ids far more often than a mixed hash. The
     * golden-ratio mixing spreads the value into the low-collision region; collisions
     * across source spec ids remain theoretically possible (32-bit space) but are no
     * longer biased. The registry is in-process only, so the value change has no
     * cross-version persistence impact.
     */
    static int sourceCoordinatorKey(String specId) {
        int h = specId.hashCode() * 0x9E3779B9;
        return h == Integer.MIN_VALUE ? 0x7FFFFFFF : Math.abs(h);
    }

    /** IR WindowSpec type/config → event-time assigner instance (declarative mapping). */
    private io.nop.stream.core.windowing.assigners.WindowAssigner assignerFor(
            io.nop.stream.core.model.graph.WindowSpec spec) {
        String type = spec.getType() == null ? "TUMBLE" : spec.getType();
        String upper = type.toUpperCase();
        Map<String, Object> cfg = spec.getConfig() != null ? spec.getConfig() : Map.of();
        long size = durationMillis(cfg.get("size"), cfg.get("duration"));
        long slide = durationMillis(cfg.get("slide"), null);
        // F-nop-stream-core-part1-05: both session faces read the same gap source
        // (gap wins; size is the legacy fallback). The previous split (SESSION=gap,
        // SESSION-EVENT-TIME=size) silently produced gap=0 for size-declared
        // SESSION windows. Audit 2026-12-30: duration is the final fallback so a
        // SESSION + duration declaration resolves like the builder path (duration=gap).
        Object gapSource = cfg.get("gap") != null ? cfg.get("gap")
                : (cfg.get("size") != null ? cfg.get("size") : cfg.get("duration"));
        long gap = durationMillis(gapSource, null);
        // Audit 2026-12-30 (flow finding 1): guard the parameterized faces with the
        // same config requirements the legacy builder path enforces (resolveWindowAssigner)
        // — a missing duration/slide must type-fail here, not build a zero-size window.
        requireWindowConfig(upper, size, slide);
        io.nop.stream.core.windowing.assigners.WindowAssigner assigner;
        switch (upper) {
            case "TUMBLE":
                assigner = io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(size);
                break;
            case "HOP":
                assigner = io.nop.stream.core.windowing.assigners.SlidingEventTimeWindows.of(size, slide);
                break;
            case "SESSION":
                if (gap <= 0) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "window type 'SESSION' requires a positive gap duration (got "
                                    + gap + "ms)");
                }
                assigner = io.nop.stream.core.windowing.assigners.EventTimeSessionWindows.withGap(gap);
                break;
            case "TUMBLING-EVENT-TIME":
                // canonical parameterized windowFnId surface (same semantics as the
                // legacy resolveWindowAssigner mapping — WI26/WI10 names)
                assigner = io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(size);
                break;
            case "TUMBLING-EVENT-TIME-1S":
            case "TUMBLING-EVENT-TIME-5S":
                // legacy frozen whitelist ids — must resolve on BOTH faces (the IR
                // face previously fell into the bean-resolution default and failed
                // typed on a model the builder path accepts)
                if (cfg.get("duration") != null) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "windowFnId '" + type + "' cannot be combined with a duration"
                                    + " declaration (declare windowFnId=\"tumbling-event-time\""
                                    + " + duration instead)");
                }
                assigner = io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows.of(
                        upper.endsWith("1S") ? 1000L : 5000L);
                break;
            case "SLIDING-EVENT-TIME":
                assigner = io.nop.stream.core.windowing.assigners.SlidingEventTimeWindows.of(size, slide);
                break;
            case "SESSION-EVENT-TIME":
                assigner = io.nop.stream.core.windowing.assigners.EventTimeSessionWindows.withGap(size);
                break;
            case "TUMBLING-GLOBAL":
            case "GLOBAL":
                assigner = io.nop.stream.core.windowing.assigners.GlobalWindows.create();
                break;
            case "CUMULATE":
            default:
                // 其余 type 值 = windowFnId bean 引用（如 S1 的 alertWindowAssigner）
                // ——经 FunctionResolver 解析。bean 名区分大小写：用原始 type 值
                assigner = (io.nop.stream.core.windowing.assigners.WindowAssigner)
                        ctx.getFunctionResolver().resolve(type,
                                io.nop.stream.core.windowing.assigners.WindowAssigner.class);
        }
        return assigner;
    }

    /**
     * Audit 2026-12-30 (flow finding 1): the IR face must enforce the same
     * parameterized-window config requirements as the legacy builder path —
     * missing duration (tumble) or slide (hop) previously built a zero-size
     * window silently.
     */
    private static void requireWindowConfig(String upper, long size, long slide) {
        switch (upper) {
            case "TUMBLE":
            case "TUMBLING-EVENT-TIME":
            case "SESSION-EVENT-TIME":
                if (size <= 0) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "window type '" + upper + "' requires a positive duration"
                                    + " declaration (got " + size + "ms)");
                }
                break;
            case "HOP":
            case "SLIDING-EVENT-TIME":
                if (size <= 0 || slide <= 0) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "window type '" + upper + "' requires positive duration (size)"
                                    + " and slide declarations (got size=" + size + "ms, slide="
                                    + slide + "ms)");
                }
                if (slide > size) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "window type '" + upper + "': slide (" + slide
                                    + "ms) must not exceed the window size (" + size + "ms)");
                }
                break;
            default:
                // SESSION's gap source is distinct (gap wins, size fallback) — validated
                // in its own switch branch; legacy whitelist / bean refs validated by
                // their own branches.
        }
    }

    @SuppressWarnings("unchecked")
    private <F> F resolve(Object ref, GraphNode node, Class<F> expectedType) {
        // WI6 launcher: a pre-resolved compiled function (bound by node id from the
        // xdef-parsed model) takes precedence over the raw declaration ref.
        Object preResolved = ctx.functionById(node.getId());
        if (preResolved != null) {
            if (!expectedType.isInstance(preResolved)) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "node '" + node.getId() + "' pre-resolved function "
                                + preResolved.getClass().getName() + " does not implement "
                                + expectedType.getName());
            }
            return (F) preResolved;
        }
        if (ref == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + node.getId() + "' kind '" + node.getKind()
                            + "' requires a function declaration (source/bean) in params");
        }
        return (F) ctx.getFunctionResolver().resolve(String.valueOf(ref), expectedType);
    }
}
