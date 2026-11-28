/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.assembly;

import java.util.HashMap;
import java.util.Map;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.xlang.api.XLang;
import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.IrJobGraphCompiler;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.flow.builder.EvalActionKeySelector;
import io.nop.stream.flow.builder.functions.JoinSideKeySelector;
import io.nop.stream.flow.builder.functions.XplFunctionSupport;
import io.nop.stream.flow.normalize.StreamModelNormalizer;

/**
 * The IR-driven DSL launch (graph-ir roadmap WI6 S-D5, design §3.1): DSL model XML →
 * {@link StreamModelNormalizer#normalize normalize()} → {@link IrJobGraphCompiler}
 * (with the flow kind resolvers registered) → JobGraph →
 * {@code StreamExecutionEnvironment.executeCompiledJobGraph}. The Transformation
 * graph ({@code StreamModelDslBuilder}) is bypassed entirely on this path.
 *
 * <p>Key expressions (IR HASH-stream {@code keyExpr}, the node keying) are compiled
 * here into {@link EvalActionKeySelector}s ({@code event} binding — the same contract
 * as the DSL {@code <keyBy keyExpr>} path). Bean/function refs resolve through the
 * caller-supplied {@link AssemblyContext.FunctionResolver}; the connector catalog and
 * CEP pattern declarations ride the {@link AssemblyContext}.
 *
 * <p>Scope note (WI6 S-D completion): the join graph rewrite (join node → per-edge
 * tap decomposition) is a launch-time rewrite that lands with the join IR surface —
 * a DSL containing a join node fails typed here until then.
 */
public final class IrStreamLauncher {

    private IrStreamLauncher() {
    }

    /**
     * Normalizes the DSL model and compiles it to a JobGraph on the IR path.
     *
     * @param streamNode the xdef-validated stream.xml declaration tree (the same
     *                   input normalize takes)
     * @param ctx        the assembly context (function/bean resolution; connector
     *                   catalog optional)
     * @return the compiled, Provider-held JobGraph — execute via
     *         {@code env.executeCompiledJobGraph(jobName, jobGraph)} or the
     *         checkpointed {@code executeWithCheckpoint(JobGraph, ...)} entry
     */
    public static JobGraph compile(String jobName, XNode streamNode, AssemblyContext ctx) {
        return compile(jobName, streamNode, null, ctx);
    }

    /**
     * Full launch compile: normalizes the DSL and binds the COMPILED user functions
     * from the xdef-parsed {@code StreamModel} under their node ids — semantic parity
     * with the legacy path is guaranteed because both run the same compiled function
     * instances (the raw declaration text in IR params is not recompiled).
     *
     * @param compiledModel the xdef-parsed model ({@code DslModelParser} output);
     *                      null = declarations-only (all functions must come from the
     *                      caller's resolver)
     */
    public static JobGraph compile(String jobName, XNode streamNode,
                                   io.nop.stream.flow.model.StreamModel compiledModel,
                                   AssemblyContext ctx) {
        if (streamNode == null) {
            throw new IllegalArgumentException("IrStreamLauncher: streamNode is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("IrStreamLauncher: ctx is null");
        }
        // WI9: expand the SQL surfaces (<sql> model generator / <sqlTransform>
        // fragments) into ordinary transforms/edges before normalize — the compiler
        // product XNode feeds the IR compiler directly (no XML read-back).
        XNode expanded = SqlIrExpander.expand(streamNode);
        GraphIR ir = StreamModelNormalizer.normalize(expanded);
        // WI6 join decomposition: rewrite join nodes into per-edge tap form before
        // compilation (the tap nodes resolve via the flow joinSideTag resolver).
        ir = FlowKindResolvers.rewriteJoin(ir);
        // WI8 multi-pattern cep expansion: one <cep> with N patterns becomes N
        // per-pattern cep nodes sharing the upstream chain (launch-time rewrite).
        ir = FlowKindResolvers.rewriteCepMultiPattern(ir);
        AssemblyContext launchCtx = decorating(ctx);
        // bind compiled functions onto the DECORATED context (it wraps, not shares,
        // the caller's functionById/patternXml maps)
        if (compiledModel != null) {
            // WI7: adjacent edge schema compatibility on the compiled model's
            // declared edges (same DSL build face as the legacy builder path)
            io.nop.stream.flow.validate.StreamEdgeSchemaValidator.validate(compiledModel);
        }
        if (compiledModel != null && compiledModel.getTransforms() != null) {
            for (io.nop.stream.flow.model.StreamTransformModel t : compiledModel.getTransforms()) {
                // the xpl-function kinds carry their compiled body on getSource()
                // (xdef-fn decode); bind it under the node id for the assembly
                Object compiled = null;
                if (t instanceof io.nop.stream.flow.model.StreamMapModel) {
                    compiled = ((io.nop.stream.flow.model.StreamMapModel) t).getSource();
                } else if (t instanceof io.nop.stream.flow.model.StreamFilterModel) {
                    compiled = ((io.nop.stream.flow.model.StreamFilterModel) t).getSource();
                } else if (t instanceof io.nop.stream.flow.model.StreamFlatMapModel) {
                    compiled = ((io.nop.stream.flow.model.StreamFlatMapModel) t).getSource();
                } else if (t instanceof io.nop.stream.flow.model.StreamReduceModel) {
                    compiled = ((io.nop.stream.flow.model.StreamReduceModel) t).getSource();
                }
                if (compiled instanceof io.nop.core.lang.eval.IEvalFunction) {
                    // adapt to the kind's function interface (the same Xpl* wrappers
                    // the legacy DSL path uses — semantic parity by construction)
                    io.nop.core.lang.eval.IEvalFunction body =
                            (io.nop.core.lang.eval.IEvalFunction) compiled;
                    Object adapted;
                    if (t instanceof io.nop.stream.flow.model.StreamMapModel) {
                        adapted = new io.nop.stream.flow.builder.functions.XplMapFunction<>(body);
                    } else if (t instanceof io.nop.stream.flow.model.StreamFilterModel) {
                        adapted = new io.nop.stream.flow.builder.functions.XplFilterFunction(body);
                    } else if (t instanceof io.nop.stream.flow.model.StreamFlatMapModel) {
                        adapted = new io.nop.stream.flow.builder.functions.XplFlatMapFunction<>(body);
                    } else {
                        adapted = new io.nop.stream.flow.builder.functions.XplReduceFunction(body);
                    }
                    ctx.functionById(t.getId(), adapted);
                    launchCtx.functionById(t.getId(), adapted);
                } else if (t instanceof io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel
                        && ((io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel) t)
                        .getWatermarkStrategyBean() == null) {
                    // WI9: xpl assigner/generator bodies compile into the strategy the
                    // legacy path builds — bound under the node id for the IR assembly
                    io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel ts =
                            (io.nop.stream.flow.model.StreamTimestampsAndWatermarksModel) t;
                    io.nop.stream.core.common.eventtime.WatermarkStrategy<Object> strategy =
                            new io.nop.stream.flow.builder.functions.XplWatermarkStrategy<>(
                                    ts.getTimestampAssigner(), ts.getWatermarkGenerator());
                    ctx.functionById(t.getId(), strategy);
                    launchCtx.functionById(t.getId(), strategy);
                } else if (t instanceof io.nop.stream.flow.model.StreamAggregateModel
                        && ((io.nop.stream.flow.model.StreamAggregateModel) t)
                        .getAggregatorRef() != null) {
                    // expr/aggregatorRef 聚合：A4 顺序（fnId bean →
                    // IAggregatorFunctionResolver）预解析，语义与 legacy
                    // resolveAggregatorRef 一致
                    io.nop.stream.flow.model.StreamAggregateModel agg =
                            (io.nop.stream.flow.model.StreamAggregateModel) t;
                    Object fn = resolveAggregatorRef(agg, compiledModel);
                    if (fn != null) {
                        ctx.functionById(t.getId(), fn);
                        launchCtx.functionById(t.getId(), fn);
                    }
                }
            }
        }
        IrJobGraphCompiler compiler = new IrJobGraphCompiler(ir, launchCtx)
                .registerKindResolver("sideOutput", FlowKindResolvers.flowResolvers().get("sideOutput"))
                .registerKindResolver("joinSideTag", FlowKindResolvers.flowResolvers().get("joinSideTag"))
                .registerKindResolver("join", FlowKindResolvers.flowResolvers().get("join"))
                .registerKindResolver("cep", FlowKindResolvers.flowResolvers().get("cep"));
        if (ir.getStreams() != null) {
            for (io.nop.stream.core.model.graph.GraphStream st : ir.getStreams()) {
                if (st.getPartitioning() != null
                        && "joinSideKey".equals(st.getPartitioning().getKeyExpr())) {
                    compiler.registerEdgePartitioner(st.getId(),
                            new io.nop.stream.core.datastream.DataStreamImpl.KeySelectorPartitioner<>(
                                    JoinSideKeySelector.INSTANCE, 128));
                }
            }
        }
        return compiler.compile(jobName);
    }

    /**
     * Compile-and-execute on the LOCAL runner of the supplied environment.
     */
    public static void launch(String jobName, XNode streamNode, AssemblyContext ctx,
                              StreamExecutionEnvironment env) throws Exception {
        JobGraph jobGraph = compile(jobName, streamNode, ctx);
        env.executeCompiledJobGraph(jobName, jobGraph);
    }

    /** Compiled-model launch: see {@link #compile(String, XNode, StreamModel, AssemblyContext)}. */
    public static void launch(String jobName, XNode streamNode,
                              io.nop.stream.flow.model.StreamModel compiledModel,
                              AssemblyContext ctx, StreamExecutionEnvironment env) throws Exception {
        JobGraph jobGraph = compile(jobName, streamNode, compiledModel, ctx);
        env.executeCompiledJobGraph(jobName, jobGraph);
    }

    /**
     * Decorates the caller resolver with the launch-level key-expression face: a
     * KeySelector request whose ref is not a bean (contains characters impossible in
     * bean names, e.g. spaces/dots beyond package form, or fails bean resolution)
     * compiles as an XPL key expression over the {@code event} binding.
     */
    private static AssemblyContext decorating(AssemblyContext ctx) {
        AssemblyContext.FunctionResolver inner = ctx.getFunctionResolver();
        Map<String, KeySelector<?, ?>> compiled = new HashMap<>();
        return new AssemblyContext(new AssemblyContext.FunctionResolver() {
            @Override
            public Object resolve(String ref, Class<?> expectedType) {
                if (expectedType == KeySelector.class) {
                    if ("joinSideKey".equals(ref)) {
                        return JoinSideKeySelector.INSTANCE;
                    }
                    return compiled.computeIfAbsent(ref, r -> compileKeySelector(r, inner));
                }
                return inner.resolve(ref, expectedType);
            }
        }, ctx.getConnectorCatalog());
    }

    /**
     * WI6 expr 聚合预解析（A4 顺序，与 legacy resolveAggregatorRef 一致）：
     * aggregatorRef → registry fnId → fnId bean → IAggregatorFunctionResolver.resolve。
     * 无 provider 时返回 null（StreamJobBuilder 的 fnId 路径 typed fail 指向该缺口）。
     */
    private static Object resolveAggregatorRef(io.nop.stream.flow.model.StreamAggregateModel agg,
                                               io.nop.stream.flow.model.StreamModel model) {
        io.nop.stream.flow.model.StreamAggregatorModel entry =
                model.getAggregator(agg.getAggregatorRef());
        if (entry == null || entry.getFnId() == null) {
            return null;
        }
        String fnId = entry.getFnId();
        if (io.nop.api.core.ioc.BeanContainer.isInitialized()) {
            io.nop.stream.flow.spi.IAggregatorFunctionResolver resolver =
                    io.nop.api.core.ioc.BeanContainer.instance()
                            .tryGetBeanByType(io.nop.stream.flow.spi.IAggregatorFunctionResolver.class);
            if (resolver != null) {
                java.util.function.Function<String, io.nop.stream.core.common.typeinfo.BasicTypeInfo<?>> columnTypes =
                        column -> null;
                String schemaId = entry.getSchemaId();
                if (schemaId != null && model.getSchemas() != null) {
                    io.nop.stream.flow.builder.StreamSchemaRegistry registry =
                            io.nop.stream.flow.builder.StreamSchemaRegistry.resolveSchemas(model);
                    Map<String, io.nop.stream.core.common.typeinfo.BasicTypeInfo<?>> columns =
                            new HashMap<>();
                    for (io.nop.stream.flow.builder.StreamSchemaRegistry.FieldSpec spec
                            : registry.resolveSchema(schemaId)) {
                        columns.put(spec.getName(), spec.getType());
                    }
                    columnTypes = columns::get;
                }
                return resolver.resolve(fnId, entry.getExpr(), columnTypes);
            }
        }
        return null;
    }

    private static KeySelector<?, ?> compileKeySelector(String keyExpr,
                                                        AssemblyContext.FunctionResolver inner) {
        // bean refs take precedence (registered selectors); raw expressions compile
        try {
            return (KeySelector<?, ?>) inner.resolve(keyExpr, KeySelector.class);
        } catch (Exception ignored) {
            // fall through to XPL compilation
        }
        IEvalAction action = XLang.newCompileTool().allowUnregisteredScopeVar(true)
                .compileSimpleExpr(null, keyExpr);
        return new EvalActionKeySelector(action);
    }
}
