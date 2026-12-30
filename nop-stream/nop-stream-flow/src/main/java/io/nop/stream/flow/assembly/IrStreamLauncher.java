/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.assembly;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
        return compileInternal(jobName, streamNode, compiledModel, ctx, 1);
    }

    private static JobGraph compileInternal(String jobName, XNode streamNode,
                                            io.nop.stream.flow.model.StreamModel compiledModel,
                                            AssemblyContext ctx, int defaultParallelism) {
        if (streamNode == null) {
            throw new IllegalArgumentException("IrStreamLauncher: streamNode is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("IrStreamLauncher: ctx is null");
        }
        // WI9: expand the SQL surfaces (<sql> model generator / <sqlTransform>
        // fragments) into ordinary transforms/edges before normalize — clone first so
        // callers' XNode is never mutated in place. When SQL expansion actually runs
        // on a compiled-model launch, re-parse the expanded tree so expanded transforms'
        // XPL bodies get bound under their node ids (matching Path A's build() contract).
        XNode workingNode = streamNode.cloneInstance();
        boolean hadSqlSurface = hasSqlSurface(workingNode);
        XNode expanded = SqlIrExpander.expand(workingNode);
        io.nop.stream.flow.model.StreamModel effectiveModel = compiledModel;
        if (hadSqlSurface && compiledModel != null) {
            effectiveModel = (io.nop.stream.flow.model.StreamModel)
                    new io.nop.xlang.xdsl.DslModelParser().parseFromNode(expanded);
        }
        GraphIR ir = StreamModelNormalizer.normalize(expanded);
        // Plan 2599 Gap #4: when invoked via launch() with root/env parallelism > 1,
        // propagate it to every IR source/operator/sink whose XML transform element
        // did not declare an explicit parallelism attribute — before join/cep rewrites
        // so derived synthetic nodes inherit the effective parallelism.
        applyDefaultParallelism(ir, expanded, defaultParallelism);
        // WI6 join decomposition: rewrite join nodes into per-edge tap form before
        // compilation (the tap nodes resolve via the flow joinSideTag resolver).
        ir = FlowKindResolvers.rewriteJoin(ir);
        // WI8 multi-pattern cep expansion: one <cep> with N patterns becomes N
        // per-pattern cep nodes sharing the upstream chain (launch-time rewrite).
        ir = FlowKindResolvers.rewriteCepMultiPattern(ir);
        // FDP-10 (plan 2026-12-02 post-2597 Phase 3): topology-integrity guards on the
        // launch face — the same rejects the legacy builder enforces in validateDag
        // (validateSinkReachability / sideOutput tag pairing). Enforced here (not in the
        // shared compiler) because the API face builds its IR incrementally and models
        // channel consumers outside the stream list.
        validateTopology(ir);
        AssemblyContext launchCtx = decorating(ctx);
        // FDP-3 (plan 2026-12-02 post-2597 Phase 3): a declared <sideInputs> section
        // is materialized on the launch face (validate → Supplier.get → frozen
        // snapshot), mirroring the legacy validateSideInputs/materializeSideInputs
        // semantics. A declarations-only compile cannot materialize (no compiled xpl
        // bodies) — explicit failure, never a silent uninjected declaration.
        if (effectiveModel == null && expanded.childByTag("sideInputs") != null) {
            throw new io.nop.stream.core.exceptions.StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                    .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                            "the model declares <sideInputs> but this is a declarations-only"
                                    + " compile (no compiled model) — side-input snapshots are"
                                    + " materialized by the compiled-model launch overload;"
                                    + " a declarations-only launch would silently never inject"
                                    + " the snapshot");
        }
        java.util.Map<String, java.util.Map<String, Object>> sideInputScopes =
                effectiveModel == null ? java.util.Map.of()
                        : materializeSideInputs(effectiveModel, launchCtx);
        // bind compiled functions onto the DECORATED context (it wraps, not shares,
        // the caller's functionById/patternXml maps)
        if (effectiveModel != null) {
            // WI7: adjacent edge schema compatibility on the compiled model's
            // declared edges (same DSL build face as the legacy builder path)
            io.nop.stream.flow.validate.StreamEdgeSchemaValidator.validate(effectiveModel);
            // FDP-9: checkpointParticipants deep validation on the launch face (bean
            // instanceof contract) — the same declared-vs-actual check the legacy
            // builder runs; the IR path previously only carried the flag.
            validateCheckpointParticipants(effectiveModel, launchCtx);
        }
        // FDP-4: the declared window layers (triggerId/evictorId) resolve through the
        // shared WindowTriggerCatalog on the launch face and bind under
        // "trigger@<nodeId>"/"evictor@<nodeId>" for the core window assembly to
        // consume; the core assembly typed-rejects a declaration with no bound object.
        bindWindowDeclarations(ir, launchCtx);
        if (effectiveModel != null && effectiveModel.getTransforms() != null) {
            for (io.nop.stream.flow.model.StreamTransformModel t : effectiveModel.getTransforms()) {
                // Plan 2599 Gap #2: bind compiled inline XPL source/sink functions
                // (XplSourceFunction / XplSinkFunction) under their node ids so
                // StreamJobBuilder.sourceProvider/sinkProvider consume them with full
                // Path A parity (both <source> and DSL v2 <script> body spellings).
                if (t instanceof io.nop.stream.flow.model.StreamSourceModel srcModel
                        && srcModel.getBean() == null) {
                    io.nop.core.lang.eval.IEvalFunction body = srcModel.getSource() != null
                            ? srcModel.getSource() : srcModel.getScript();
                    if (body != null) {
                        Object adapted = new io.nop.stream.flow.builder.functions.XplSourceFunction<>(body);
                        launchCtx.functionById(t.getId(), adapted);
                    }
                    continue;
                }
                if (t instanceof io.nop.stream.flow.model.StreamSinkModel sinkModel
                        && sinkModel.getBean() == null) {
                    io.nop.core.lang.eval.IEvalFunction body = sinkModel.getSource();
                    if (body != null) {
                        Object adapted = new io.nop.stream.flow.builder.functions.XplSinkFunction<>(body);
                        launchCtx.functionById(t.getId(), adapted);
                    }
                    continue;
                }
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
                    java.util.Map<String, Object> sideBinding =
                            sideInputScopes.isEmpty() ? null : sideInputScopes.get(t.getId());
                    if (t instanceof io.nop.stream.flow.model.StreamMapModel) {
                        adapted = new io.nop.stream.flow.builder.functions.XplMapFunction<>(body,
                                sideBinding);
                    } else if (t instanceof io.nop.stream.flow.model.StreamFilterModel) {
                        adapted = new io.nop.stream.flow.builder.functions.XplFilterFunction(body,
                                sideBinding);
                    } else if (t instanceof io.nop.stream.flow.model.StreamFlatMapModel) {
                        adapted = new io.nop.stream.flow.builder.functions.XplFlatMapFunction<>(body,
                                sideBinding);
                    } else {
                        adapted = new io.nop.stream.flow.builder.functions.XplReduceFunction(body);
                    }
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
                    launchCtx.functionById(t.getId(), strategy);
                } else if (t instanceof io.nop.stream.flow.model.StreamAggregateModel
                        && ((io.nop.stream.flow.model.StreamAggregateModel) t)
                        .getAggregatorRef() != null) {
                    // expr/aggregatorRef 聚合：A4 顺序（fnId bean →
                    // IAggregatorFunctionResolver）预解析，语义与 legacy
                    // resolveAggregatorRef 一致
                    io.nop.stream.flow.model.StreamAggregateModel agg =
                            (io.nop.stream.flow.model.StreamAggregateModel) t;
                    Object fn = resolveAggregatorRef(agg, effectiveModel);
                    if (fn != null) {
                        launchCtx.functionById(t.getId(), fn);
                    }
                }
            }
        }
        IrJobGraphCompiler compiler = buildCompiler(ir, launchCtx);
        return compiler.compile(jobName);
    }

    private static boolean hasSqlSurface(XNode streamNode) {
        if (streamNode.childByTag("sql") != null) {
            return true;
        }
        if (streamNode.getChildren() != null) {
            for (XNode c : streamNode.getChildren()) {
                if ("sqlTransform".equals(c.getTagName())) {
                    return true;
                }
                if ("transforms".equals(c.getTagName()) && c.getChildren() != null) {
                    for (XNode t : c.getChildren()) {
                        if ("sqlTransform".equals(t.getTagName())) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * Plan 2599 Gap #4: propagates the launch environment's default parallelism to IR
     * sources/operators/sinks whose XML transform element omitted an explicit
     * {@code parallelism} attribute (keeping {@code StreamModelNormalizer.normalize}
     * pure and preserving explicit per-transform overrides).
     */
    private static void applyDefaultParallelism(GraphIR ir, XNode expanded, int defaultParallelism) {
        if (defaultParallelism <= 1) {
            return;
        }
        java.util.Set<String> explicit = new java.util.HashSet<>();
        XNode transforms = expanded.childByTag("transforms");
        if (transforms != null && transforms.getChildren() != null) {
            for (XNode t : transforms.getChildren()) {
                String p = t.attrText("parallelism");
                String id = t.attrText("id");
                if (id != null && p != null && !p.isBlank()) {
                    explicit.add(id);
                }
            }
        }
        if (ir.getSources() != null) {
            for (io.nop.stream.core.model.graph.GraphSourceSpec s : ir.getSources()) {
                if (!explicit.contains(s.getId())) {
                    s.setParallelism(defaultParallelism);
                }
            }
        }
        if (ir.getOperators() != null) {
            for (io.nop.stream.core.model.graph.GraphNode n : ir.getOperators()) {
                if (!explicit.contains(n.getId())) {
                    n.setParallelism(defaultParallelism);
                }
            }
        }
        if (ir.getSinks() != null) {
            for (io.nop.stream.core.model.graph.GraphSinkSpec s : ir.getSinks()) {
                if (!explicit.contains(s.getId())) {
                    s.setParallelism(defaultParallelism);
                }
            }
        }
    }

    /**
     * Compile a caller-built {@link GraphIR} on the launch face — the same topology
     * guards, window-declaration bindings and flow kind resolvers as the DSL compile
     * (programmatically-built IR entry).
     */
    public static JobGraph compile(String jobName, GraphIR ir, AssemblyContext ctx) {
        if (ir == null) {
            throw new IllegalArgumentException("IrStreamLauncher: ir is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("IrStreamLauncher: ctx is null");
        }
        validateTopology(ir);
        AssemblyContext launchCtx = decorating(ctx);
        bindWindowDeclarations(ir, launchCtx);
        return buildCompiler(ir, launchCtx).compile(jobName);
    }

    private static IrJobGraphCompiler buildCompiler(GraphIR ir, AssemblyContext launchCtx) {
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
        return compiler;
    }

    /**
     * Compile-and-execute on the LOCAL runner of the supplied environment. The
     * model-level env declarations (parallelism/watermarkInterval/checkpoint) are
     * consumed here (FDP-14) — the pure {@link #compile} entry carries no
     * environment and documents this boundary.
     */
    public static void launch(String jobName, XNode streamNode, AssemblyContext ctx,
                              StreamExecutionEnvironment env) throws Exception {
        if (streamNode == null) {
            throw new IllegalArgumentException("IrStreamLauncher: streamNode is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("IrStreamLauncher: ctx is null");
        }
        if (env == null) {
            throw new IllegalArgumentException("IrStreamLauncher: env is null");
        }
        // Plan 2599 Gap #4: apply env-level declarations BEFORE compiling so root
        // parallelism propagates to undeclared IR nodes and compiled JobGraph vertices.
        applyModelEnvironment(streamNode, null, env);
        JobGraph jobGraph = compileInternal(jobName, streamNode, null, ctx, env.getParallelism());
        env.executeCompiledJobGraph(jobName, jobGraph);
    }

    /** Compiled-model launch: see {@link #compile(String, XNode, StreamModel, AssemblyContext)}. */
    public static void launch(String jobName, XNode streamNode,
                              io.nop.stream.flow.model.StreamModel compiledModel,
                              AssemblyContext ctx, StreamExecutionEnvironment env) throws Exception {
        if (streamNode == null) {
            throw new IllegalArgumentException("IrStreamLauncher: streamNode is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("IrStreamLauncher: ctx is null");
        }
        if (env == null) {
            throw new IllegalArgumentException("IrStreamLauncher: env is null");
        }
        // Plan 2599 Gap #4: apply env-level declarations BEFORE compiling so root
        // parallelism propagates to undeclared IR nodes and compiled JobGraph vertices.
        applyModelEnvironment(streamNode, compiledModel, env);
        JobGraph jobGraph = compileInternal(jobName, streamNode, compiledModel, ctx, env.getParallelism());
        env.executeCompiledJobGraph(jobName, jobGraph);
    }

    /**
     * FDP-10 (plan 2026-12-02 post-2597 Phase 3): fail-closed topology integrity on
     * the IR launch face. Three checks the legacy builder enforces in validateDag:
     * <ol>
     *   <li>every operator node carries at least one incoming stream (a mistyped edge
     *       id would silently promote it to a chain head running on no input),</li>
     *   <li>a sideOutput tap carries at least one consumer edge (the tag channel would
     *       otherwise emit into the void),</li>
     *   <li>every source/operator reaches at least one sink (dead topology would run
     *       silently).</li>
     * </ol>
     */
    private static void validateTopology(GraphIR ir) {
        if (ir.getStreams() == null) {
            return;
        }
        Map<String, java.util.List<String>> feeders = new LinkedHashMap<>();
        Map<String, java.util.List<String>> feeding = new LinkedHashMap<>();
        Map<String, String> streamSource = new LinkedHashMap<>();
        for (io.nop.stream.core.model.graph.GraphStream st : ir.getStreams()) {
            feeders.computeIfAbsent(st.getToOperator(), k -> new ArrayList<>()).add(st.getId());
            feeding.computeIfAbsent(st.getFromOperator(), k -> new ArrayList<>()).add(st.getId());
            streamSource.put(st.getId(), st.getFromOperator());
        }
        if (ir.getOperators() != null) {
            for (io.nop.stream.core.model.graph.GraphNode n : ir.getOperators()) {
                if (feeders.getOrDefault(n.getId(), List.of()).isEmpty()) {
                    throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                            .param(ARG_DETAIL, "node '" + n.getId() + "' has no incoming stream"
                                    + " — a mistyped edge id would silently promote it to a"
                                    + " chain head running on no input (fail-closed topology"
                                    + " guard)");
                }
                if ("sideOutput".equals(n.getKind())
                        && feeding.getOrDefault(n.getId(), List.of()).isEmpty()) {
                    throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                            .param(ARG_DETAIL, "sideOutput tap '" + n.getId()
                                    + "' has no consumer edge — the tag channel would emit"
                                    + " into the void (fail-closed topology guard)");
                }
            }
        }
        java.util.Set<String> sinkIds = new java.util.HashSet<>();
        if (ir.getSinks() != null) {
            for (io.nop.stream.core.model.graph.GraphSinkSpec spec : ir.getSinks()) {
                sinkIds.add(spec.getId());
            }
        }
        java.util.Set<String> reachesSink = new java.util.HashSet<>();
        java.util.Deque<String> pending = new java.util.ArrayDeque<>();
        for (io.nop.stream.core.model.graph.GraphStream st : ir.getStreams()) {
            if (sinkIds.contains(st.getToOperator())) {
                String src = streamSource.get(st.getId());
                if (src != null && reachesSink.add(src)) {
                    pending.add(src);
                }
            }
        }
        java.util.Set<String> visited = new java.util.HashSet<>(pending);
        while (!pending.isEmpty()) {
            String nodeId = pending.poll();
            for (String inEdge : feeders.getOrDefault(nodeId, List.of())) {
                String src = streamSource.get(inEdge);
                if (src != null && visited.add(src) && reachesSink.add(src)) {
                    pending.add(src);
                }
            }
        }
        List<String> disconnected = new ArrayList<>();
        if (ir.getSources() != null) {
            for (io.nop.stream.core.model.graph.GraphSourceSpec s : ir.getSources()) {
                if (!reachesSink.contains(s.getId())) {
                    disconnected.add(s.getId());
                }
            }
        }
        if (ir.getOperators() != null) {
            for (io.nop.stream.core.model.graph.GraphNode n : ir.getOperators()) {
                if (!reachesSink.contains(n.getId())) {
                    disconnected.add(n.getId());
                }
            }
        }
        if (!disconnected.isEmpty()) {
            throw new StreamException(io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                    .param(ARG_DETAIL, "transforms cannot reach any sink: " + disconnected
                            + " — they would run as dead topology on the IR launch path"
                            + " (fail-closed sink-reachability guard)");
        }
    }

    /**
     * FDP-14 (plan 2026-12-02 post-2597 Phase 3): consume the root-level env
     * declarations on the launch face — the same consumption the DSL build face does
     * before buildTransforms. The normalizer declares "env config stays out of the
     * IR" (its scope note); without this consumption nobody carried the declaration
     * on the IR path and the job silently ran at env defaults.
     */
    private static void applyModelEnvironment(XNode streamNode,
                                              io.nop.stream.flow.model.StreamModel compiledModel,
                                              StreamExecutionEnvironment env) {
        if (compiledModel != null) {
            if (compiledModel.getParallelism() > 0) {
                env.setParallelism(compiledModel.getParallelism());
            }
            if (compiledModel.getWatermarkInterval() >= 0) {
                env.setWatermarkInterval(compiledModel.getWatermarkInterval());
            }
            io.nop.stream.flow.builder.StreamModelDslBuilder.applyCheckpointConfig(
                    compiledModel, env);
            return;
        }
        String parallelism = streamNode.attrText("parallelism");
        if (parallelism != null && !parallelism.isEmpty()) {
            env.setParallelism(Integer.parseInt(parallelism.trim()));
        }
        String watermarkInterval = streamNode.attrText("watermarkInterval");
        if (watermarkInterval != null && !watermarkInterval.isEmpty()) {
            env.setWatermarkInterval(Long.parseLong(watermarkInterval.trim()));
        }
        if (streamNode.childByTag("checkpoint") != null) {
            throw new io.nop.stream.core.exceptions.StreamException(
                    io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                    .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                            "the model declares a <checkpoint> section but this is a"
                                    + " declarations-only launch (no compiled model) — the"
                                    + " checkpoint declaration mapping requires the"
                                    + " compiled-model launch overload; a declarations-only"
                                    + " launch would silently run without checkpointing");
        }
    }

    /**
     * FDP-4: resolve the declared window trigger/evictor layers through the shared
     * {@link io.nop.stream.flow.builder.WindowTriggerCatalog} and bind them under
     * {@code trigger@<nodeId>}/{@code evictor@<nodeId>} for the core window assembly
     * to consume. Bean refs resolve through the (decorated) resolver; unknown
     * declarations fail typed here. The WI37 trigger-slot mutual exclusion is enforced
     * at the assembly consumption point (single enforcement).
     */
    private static void bindWindowDeclarations(GraphIR ir, AssemblyContext ctx) {
        if (ir.getOperators() == null) {
            return;
        }
        for (io.nop.stream.core.model.graph.GraphNode node : ir.getOperators()) {
            io.nop.stream.core.model.graph.WindowSpec win = node.getWindow();
            if (win == null) {
                continue;
            }
            String triggerId = textParam(win.getConfig(), "triggerId");
            String evictorId = textParam(win.getConfig(), "evictorId");
            if (triggerId != null) {
                Object trigger = io.nop.stream.flow.builder.WindowTriggerCatalog.resolveTrigger(
                        triggerId, ref -> resolveOrNull(ctx, ref,
                                io.nop.stream.core.windowing.triggers.Trigger.class), 0);
                ctx.functionById("trigger@" + node.getId(), trigger);
            }
            if (evictorId != null) {
                Object evictor = io.nop.stream.flow.builder.WindowTriggerCatalog.resolveEvictor(
                        evictorId, ref -> resolveOrNull(ctx, ref,
                                io.nop.stream.core.windowing.evictors.Evictor.class));
                ctx.functionById("evictor@" + node.getId(), evictor);
            }
        }
    }

    private static Object resolveOrNull(AssemblyContext ctx, String ref, Class<?> expected) {
        try {
            return ctx.getFunctionResolver().resolve(ref, expected);
        } catch (Exception e) {
            // Bean-shadow probe semantics (audit 2026-12-30 regression fix): the
            // FunctionResolver interface has no `contains` primitive — "not found"
            // is ONLY signaled by throwing, and resolver implementations differ in
            // the exception TYPE they use for it (production BeanContainer throws
            // NopException; AssemblyContext lambdas may throw IllegalArgumentException).
            // WindowTriggerCatalog resolves BEAN-FIRST precisely to let directory
            // grammar ids ("count:2") fail the bean probe and fall through to the
            // catalog, so ANY probe failure must fold to null here — the catalog
            // then renders its own typed unknown-declaration failure for genuinely
            // unknown ids (no silent fallback exists downstream). The e11c9387ed
            // "rethrow unexpected failures" shape broke exactly this probe: a raw
            // IllegalArgumentException from a lambda resolver exploded before the
            // catalog ever saw the id (4 fdp4 tests + MinimalJobE2E red).
            return null;
        }
    }

    private static String textParam(java.util.Map<String, Object> cfg, String key) {
        Object v = cfg == null ? null : cfg.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * FDP-3: launch-face side-input materialization — the same validate →
     * Supplier.get → frozen-snapshot pipeline as the legacy builder (WI11), reusing
     * {@link io.nop.stream.flow.builder.StreamModelDslBuilder#freezeSnapshot} so the
     * read-only contract has one implementation.
     */
    private static java.util.Map<String, java.util.Map<String, Object>> materializeSideInputs(
            io.nop.stream.flow.model.StreamModel compiledModel, AssemblyContext ctx) {
        java.util.List<io.nop.stream.flow.model.StreamSideInputModel> sideInputs =
                compiledModel.getSideInputs();
        if (sideInputs == null || sideInputs.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<String, io.nop.stream.flow.model.StreamTransformModel> byId =
                new HashMap<>();
        for (io.nop.stream.flow.model.StreamTransformModel t : compiledModel.getTransforms()) {
            byId.put(t.getId(), t);
        }
        java.util.Map<String, java.util.Map<String, Object>> snapshotsByTarget = new LinkedHashMap<>();
        for (io.nop.stream.flow.model.StreamSideInputModel si : sideInputs) {
            if (!si.isBroadcast()) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "sideInput '" + si.getId() + "' declares broadcast=false —"
                                        + " only broadcast=true snapshot injection is supported");
            }
            io.nop.stream.flow.model.StreamTransformModel target = byId.get(si.getTo());
            if (target == null) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REF_UNKNOWN)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "sideInput '" + si.getId() + "' targets transform '"
                                        + si.getTo() + "' which does not exist");
            }
            if (!(target instanceof io.nop.stream.flow.model.StreamMapModel
                    || target instanceof io.nop.stream.flow.model.StreamFilterModel
                    || target instanceof io.nop.stream.flow.model.StreamFlatMapModel)) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "sideInput '" + si.getId() + "' targets transform '"
                                        + si.getTo() + "' of type "
                                        + target.getClass().getSimpleName()
                                        + "; a side-input snapshot can only be injected into"
                                        + " the xpl-fn body of a map/filter/flatMap transform");
            }
            if (target.getBean() != null) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "sideInput '" + si.getId() + "' targets the bean-form"
                                        + " transform '" + si.getTo() + "' — a bean-form"
                                        + " function can never see the side-input binding");
            }
            @SuppressWarnings("unchecked")
            java.util.function.Supplier<java.util.Map<String, Object>> supplier =
                    (java.util.function.Supplier<java.util.Map<String, Object>>)
                            ctx.getFunctionResolver().resolve(si.getFrom(),
                                    java.util.function.Supplier.class);
            java.util.Map<String, Object> snapshot = supplier.get();
            if (snapshot == null) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "sideInput '" + si.getId() + "': the Supplier bean '"
                                        + si.getFrom() + "' returned null — declare an empty"
                                        + " map explicitly if the table is genuinely empty");
            }
            snapshotsByTarget.computeIfAbsent(si.getTo(), k -> new LinkedHashMap<>())
                    .put(si.getId(),
                            io.nop.stream.flow.builder.StreamModelDslBuilder.freezeSnapshot(snapshot));
        }
        java.util.Map<String, java.util.Map<String, Object>> scopes = new LinkedHashMap<>();
        for (java.util.Map.Entry<String, java.util.Map<String, Object>> entry
                : snapshotsByTarget.entrySet()) {
            scopes.put(entry.getKey(),
                    java.util.Collections.singletonMap("sideInputs",
                            java.util.Collections.unmodifiableMap(entry.getValue())));
        }
        return scopes;
    }

    /**
     * FDP-9: launch-face checkpointParticipants deep validation — id existence is
     * already enforced by the normalizer; here the declared bean must resolve to an
     * instance implementing {@code CheckpointParticipant} (the same declared-vs-actual
     * contract the legacy builder enforces; xpl-form targets are rejected because the
     * generated wrappers never implement the interface).
     */
    private static void validateCheckpointParticipants(
            io.nop.stream.flow.model.StreamModel compiledModel, AssemblyContext ctx) {
        java.util.List<io.nop.stream.flow.model.CheckpointParticipantRefModel> participants =
                compiledModel.getCheckpointParticipants();
        if (participants == null || participants.isEmpty()) {
            return;
        }
        java.util.Map<String, io.nop.stream.flow.model.StreamTransformModel> byId = new HashMap<>();
        for (io.nop.stream.flow.model.StreamTransformModel t : compiledModel.getTransforms()) {
            byId.put(t.getId(), t);
        }
        for (io.nop.stream.flow.model.CheckpointParticipantRefModel p : participants) {
            String id = p.getValue();
            io.nop.stream.flow.model.StreamTransformModel target = byId.get(id);
            if (target == null) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_REF_UNKNOWN)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "checkpointParticipant '" + id
                                        + "' does not reference an existing transform");
            }
            if (!io.nop.stream.flow.builder.StreamModelDslBuilder.isParticipantCapable(target)) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "checkpointParticipant '" + id + "' targets transform of type "
                                        + target.getClass().getSimpleName()
                                        + " which carries no function the runtime could ask");
            }
            if (target.getBean() == null) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "checkpointParticipant '" + id + "' targets an xpl-fn"
                                        + " transform; the generated wrappers never implement"
                                        + " CheckpointParticipant — use a bean-form function");
            }
            Object bean = ctx.getFunctionResolver().resolve(target.getBean(), Object.class);
            if (bean == null) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "checkpointParticipant '" + id + "': bean '" + target.getBean()
                                        + "' resolved to null — the resolver returned no"
                                        + " instance (resolver contract: never null)");
            }
            if (!(bean instanceof io.nop.stream.core.checkpoint.participant.CheckpointParticipant)) {
                throw new io.nop.stream.core.exceptions.StreamException(
                        io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG)
                        .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                                "checkpointParticipant '" + id + "': bean '" + target.getBean()
                                        + "' (" + bean.getClass().getName()
                                        + ") does not implement CheckpointParticipant — the"
                                        + " runtime asks the function instance, not the"
                                        + " declaration");
            }
        }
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
