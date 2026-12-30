/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.assembly;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

import io.nop.stream.core.model.graph.GraphIR;
import java.util.Map;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.xlang.xdef.IXDefinition;
import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.assembly.NodeKindResolver;
import io.nop.stream.core.assembly.OperatorProvider;
import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.util.OutputTag;
import io.nop.stream.flow.builder.SideOutputTapOperator;

/**
 * Flow-level kind resolvers for {@code StreamJobBuilder} (graph-ir WI6 S-D): kinds
 * whose operator construction needs XPL expression compilation or flow-local
 * operator classes. Registered by the IR-driven launch path; a resolver returning
 * null defers to the builder's built-in resolution.
 */
public final class FlowKindResolvers {

    private FlowKindResolvers() {
    }

    /**
     * The flow-side resolver set: today the sideOutput tap (tag + XPL condition);
     * join/cep join here as their declarative compilations land (join needs two-input
     * side-tap wiring; cep needs GraphPatternSpec → NFA compilation).
     */
    public static Map<String, NodeKindResolver> flowResolvers() {
        Map<String, NodeKindResolver> resolvers = new HashMap<>();
        resolvers.put("sideOutput", FlowKindResolvers::sideOutput);
        resolvers.put("joinSideTag", FlowKindResolvers::joinSideTag);
        resolvers.put("join", FlowKindResolvers::join);
        resolvers.put("cep", FlowKindResolvers::cep);        return resolvers;
    }

    /**
     * joinSideTag node → {@code JoinSideTagFunction} map provider. params: side
     * ("left"/"right"), keyExprs (comma-separated raw XPL).
     */
    public static OperatorProvider joinSideTag(GraphNode node, AssemblyContext ctx) {
        Object side = node.getParams().get("side");
        Object keyExprsRef = node.getParams().get("keyExprs");
        if (side == null || keyExprsRef == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "joinSideTag node '" + node.getId() + "' requires params.side and "
                            + "params.keyExprs");
        }
        String sideValue = String.valueOf(side);
        boolean left;
        if ("left".equals(sideValue)) {
            left = true;
        } else if ("right".equals(sideValue)) {
            left = false;
        } else {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "joinSideTag node '" + node.getId() + "' params.side must be "
                            + "\"left\" or \"right\", got: " + sideValue);
        }
        List<IEvalAction> actions = new java.util.ArrayList<>();
        io.nop.xlang.api.XLangCompileTool tool = io.nop.xlang.api.XLang.newCompileTool()
                .allowUnregisteredScopeVar(true);
        for (String text : String.valueOf(keyExprsRef).split(",")) {
            String expr = text.trim();
            try {
                actions.add(tool.compileSimpleExpr(null, expr));
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "joinSideTag node '" + node.getId() + "' key expr '" + expr
                                + "' is not a valid expression: " + e.getMessage());
            }
        }
        io.nop.stream.flow.builder.functions.JoinSideTagFunction fn =
                new io.nop.stream.flow.builder.functions.JoinSideTagFunction(left, actions);
        return fnCtx -> new io.nop.stream.core.operators.StreamMap(fn);
    }

    /**
     * cep node → {@code CepOperator} provider (keyed shape): the IR pattern XML
     * (canonical pattern.xdef subtree, carried in AssemblyContext.patternXml) is bound
     * through the production DslModelParser → CepPatternModel → Pattern chain, and the
     * operator constructs exactly as the keyed PatternStreamBuilder path (AR-10: the
     * key class is captured from the first live key at runtime). The select function
     * is a PatternProcessFunction bean; timeout handling engages when it implements
     * {@code TimedOutPartialMatchHandler}.
     */
    public static OperatorProvider cep(GraphNode node, AssemblyContext ctx) {
        Object patternRef = node.getParams().get("patternRef");
        Object selectBean = node.getParams().get("bean");
        if (patternRef == null && ctx.multiPatternChannels(node.getId()) != null) {
            // WI8 multi-pattern cep: the DSL build path expands one <cep> into per-
            // pattern operators; the IR launch path requires the same expansion before
            // assembly — an unexpanded multi-pattern node is a typed failure, never a
            // silent single-pattern fallback.
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' declares multiple patterns (WI8 "
                            + "multi-pattern multi-output); the IR launch path requires the "
                            + "per-pattern expansion to run before assembly");
        }
        if (patternRef == null || selectBean == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' requires params.patternRef and params.bean");
        }
        String xml = ctx.patternXml(String.valueOf(patternRef));
        if (xml == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' references pattern '" + patternRef
                            + "' which the assembly context has no declaration for");
        }
        io.nop.core.lang.xml.XNode patternNode =
                io.nop.core.lang.xml.parse.XNodeParser.instance().parseFromText(null, xml);
        io.nop.xlang.xdsl.DslModelParser parser = new io.nop.xlang.xdsl.DslModelParser();
        Object modelObj;
        try {
            IXDefinition xdef = io.nop.xlang.xmeta.SchemaLoader.loadXDefinition(
                    "/nop/schema/stream/pattern.xdef");
            modelObj = parser.parseWithXDef(xdef, patternNode);
        } catch (Exception e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "cep node '" + node.getId() + "' pattern '" + patternRef
                            + "' failed to bind: " + e.getMessage());
        }
        io.nop.stream.cep.model.CepPatternModel patternModel =
                (io.nop.stream.cep.model.CepPatternModel) modelObj;
        io.nop.stream.cep.pattern.Pattern pattern =
                (io.nop.stream.cep.pattern.Pattern)
                        new io.nop.stream.cep.model.builder.CepPatternBuilder()
                                .buildFromModel(patternModel);
        io.nop.stream.cep.functions.PatternProcessFunction<Object, Object> selectFn =
                (io.nop.stream.cep.functions.PatternProcessFunction<Object, Object>)
                        ctx.getFunctionResolver().resolve(String.valueOf(selectBean),
                                io.nop.stream.cep.functions.PatternProcessFunction.class);
        boolean timeoutHandling = selectFn instanceof io.nop.stream.cep.functions.TimedOutPartialMatchHandler;
        io.nop.stream.cep.nfa.compiler.NFACompiler.NFAFactory<Object> nfaFactory =
                io.nop.stream.cep.nfa.compiler.NFACompiler.compileFactory(pattern, timeoutHandling);
        final io.nop.stream.cep.operator.CepOperator<Object, Object, Object> operator =
                new io.nop.stream.cep.operator.CepOperator<>(null, false, nfaFactory, null,
                        pattern.getAfterMatchSkipStrategy(), selectFn, null);
        if (operator.isShareable()) {
            return fnCtx -> operator;
        }
        return operator.provider();
    }

    /**
     * WI6 join graph rewrite (launch-time, plan 2648 side contract): a join node
     * with two incoming streams is rewritten into the per-edge tap decomposition —
     * a synthetic {@code joinSideTag} node on each incoming edge (side + side key
     * exprs from the join params) and the join's consuming edges marked HASH with
     * the {@code joinSideKey} ref whose partitioner the launcher binds to
     * {@code JoinSideKeySelector.INSTANCE}.
     *
     * <p><strong>Side binding (plan 2648, F-flow-01).</strong> The left/right
     * assignment is the join node's explicit {@code leftInput}/{@code rightInput}
     * params (edge ids — written by the normalizer from the declared
     * {@code side="left|right"} edge attributes, or set programmatically).
     * Declaration order is NOT the contract: IR streams are canonically id-sorted,
     * so ordering by id or by list position silently swaps LEFT join sides. A join
     * without an explicit binding, or whose binding does not resolve to its two
     * incoming edges, fails typed.
     *
     * <p><strong>No input mutation.</strong> The rewrite copies every node/stream
     * it touches (F-flow-03): the caller's IR — including from/partitioning and
     * the upstream's outputs — is never mutated (fingerprint/reuse stay stable).
     *
     * @return the rewritten IR (same instance when no join is present)
     */
    public static GraphIR rewriteJoin(GraphIR ir) {
        boolean hasJoin = ir.getOperators() != null && ir.getOperators().stream()
                .anyMatch(n -> "join".equals(n.getKind()));
        if (!hasJoin) {
            return ir;
        }
        Map<String, GraphNode> byId = new HashMap<>();
        ir.getOperators().forEach(n -> byId.put(n.getId(), n));
        Map<String, List<io.nop.stream.core.model.graph.GraphStream>> incoming = new HashMap<>();
        for (io.nop.stream.core.model.graph.GraphStream st : ir.getStreams()) {
            incoming.computeIfAbsent(st.getToOperator(), k -> new ArrayList<>()).add(st);
        }

        List<GraphNode> newOperators = new ArrayList<>(ir.getOperators());
        List<io.nop.stream.core.model.graph.GraphStream> newStreams =
                new ArrayList<>(ir.getStreams());
        for (GraphNode joinOrig : new ArrayList<>(byId.values())) {
            if (!"join".equals(joinOrig.getKind())) {
                continue;
            }
            // Plan 2648 (F-flow-03): the elements of newOperators/newStreams are
            // shared with the caller's IR — copy before rewriting (same face as
            // rewriteCepMultiPattern's full copy).
            GraphNode join = copyNode(joinOrig);
            replaceInstance(newOperators, joinOrig, join);
            List<io.nop.stream.core.model.graph.GraphStream> ins =
                    incoming.getOrDefault(join.getId(), List.of());
            if (ins.size() != 2) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "join node '" + join.getId() + "' requires exactly two incoming streams");
            }
            Map<String, io.nop.stream.core.model.graph.GraphStream> inById = new HashMap<>();
            ins.forEach(s -> inById.put(s.getId(), s));
            String leftEdgeId = paramText(join, "leftInput");
            String rightEdgeId = paramText(join, "rightInput");
            if (leftEdgeId == null || rightEdgeId == null) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "join node '" + join.getId() + "' has no explicit side binding — declare"
                                + " side=\"left\"/side=\"right\" on its two incoming edges (DSL)"
                                + " or set the leftInput/rightInput params (programmatic IR)");
            }
            io.nop.stream.core.model.graph.GraphStream leftEdge = inById.get(leftEdgeId);
            io.nop.stream.core.model.graph.GraphStream rightEdge = inById.get(rightEdgeId);
            if (leftEdge == null || rightEdge == null) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "join node '" + join.getId() + "' side binding leftInput=" + leftEdgeId
                                + " rightInput=" + rightEdgeId + " does not resolve to its two"
                                + " incoming streams " + inById.keySet());
            }
            rewriteJoinSide(join, newOperators, newStreams, byId, leftEdge, "left", "leftKeyExprs");
            rewriteJoinSide(join, newOperators, newStreams, byId, rightEdge, "right", "rightKeyExprs");
        }
        GraphIR out = new GraphIR();
        out.setVersion(ir.getVersion());
        out.setOperators(newOperators);
        out.setStreams(newStreams);
        out.setSources(ir.getSources());
        out.setSinks(ir.getSinks());
        out.setPatterns(ir.getPatterns());
        out.setStates(ir.getStates());
        // E3 R2 M4 (WI8)：requirements 与 lifecycle 同为声明面——join 重写不得丢弃
        // （2PC 门等运行时消费读这份 canonical 集合）
        out.setRequirements(ir.getRequirements());
        if (ir.getLifecycle() != null) {
            out.setLifecycle(ir.getLifecycle());
        }
        return out;
    }

    private static void replaceRef(List<String> refs, String from, String to) {
        if (refs == null) return;
        for (int i = 0; i < refs.size(); i++) {
            if (from.equals(refs.get(i))) {
                refs.set(i, to);
            }
        }
    }

    /**
     * Plan 2648: rewrites one declared side of a join into the tap decomposition —
     * all mutations land on COPIES (upstream node, consumed stream), so the
     * caller's IR is never mutated (F-flow-03). The join-side dispatch follows the
     * explicit binding resolved by the caller, not stream id order (F-flow-01).
     */
    private static void rewriteJoinSide(GraphNode join, List<GraphNode> newOperators,
            List<io.nop.stream.core.model.graph.GraphStream> newStreams,
            Map<String, GraphNode> byId,
            io.nop.stream.core.model.graph.GraphStream edge, String side, String keyExprParam) {
        String tapId = join.getId() + "-tap-" + side;
        GraphNode tap = new GraphNode();
        tap.setId(tapId);
        tap.setKind("joinSideTag");
        tap.setParallelism(join.getParallelism());
        tap.getParams().put("side", side);
        Object keyExprs = join.getParams().get(keyExprParam);
        if (keyExprs == null || String.valueOf(keyExprs).isBlank()) {
            // FDP-5: a missing per-side key declaration used to default to
            // "event" (whole record as key — join semantics silently changed).
            // The normalizer rejects it earlier; this launch-face guard keeps
            // programmatically-built IR honest.
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "join node '" + join.getId() + "' is missing "
                            + keyExprParam + " — equi-join requires non-empty"
                            + " key expressions on both sides");
        }
        tap.getParams().put("keyExprs", String.valueOf(keyExprs));
        newOperators.add(tap);
        // upstream -> tap (new FORWARD stream; a COPY of the consumed stream is
        // repurposed as tap -> join below — rewire a copy of the upstream's
        // outputs so the upstream vertex keeps its outgoing edge)
        io.nop.stream.core.model.graph.GraphStream feed =
                new io.nop.stream.core.model.graph.GraphStream();
        feed.setId(edge.getId() + "-feed");
        feed.setFromOperator(edge.getFromOperator());
        feed.setToOperator(tapId);
        newStreams.add(feed);
        GraphNode upstreamOrig = byId.get(edge.getFromOperator());
        if (upstreamOrig != null) {
            GraphNode upstream = copyNode(upstreamOrig);
            replaceInstance(newOperators, upstreamOrig, upstream);
            replaceRef(upstream.getOutputs(), edge.getId(), feed.getId());
        }
        // tap -> join (HASH joinSideKey): the copied stream repurposed; the
        // partitioning face may be absent on programmatically-built streams
        io.nop.stream.core.model.graph.GraphStream rewritten = copyStream(edge);
        replaceInstance(newStreams, edge, rewritten);
        rewritten.setFromOperator(tapId);
        if (rewritten.getPartitioning() == null) {
            rewritten.setPartitioning(new io.nop.stream.core.model.graph.EdgePartitioning());
        }
        rewritten.getPartitioning().setType("HASH");
        rewritten.getPartitioning().setKeyExpr("joinSideKey");
    }

    /** Plan 2648 (F-flow-03): defensive copy of a GraphNode for launch-time rewrite. */
    private static GraphNode copyNode(GraphNode n) {
        GraphNode copy = new GraphNode();
        copy.setId(n.getId());
        copy.setKind(n.getKind());
        copy.setParallelism(n.getParallelism());
        copy.setParallelismLocked(n.isParallelismLocked());
        copy.setShardable(n.getShardable());
        copy.setKeying(n.getKeying());
        copy.setWindow(n.getWindow());
        copy.setJoin(n.getJoin());
        copy.setStates(n.getStates() == null ? null : new ArrayList<>(n.getStates()));
        copy.setParticipant(n.isParticipant());
        copy.setInput(n.getInput());
        copy.setInputs(n.getInputs() == null ? null : new ArrayList<>(n.getInputs()));
        copy.setOutputs(n.getOutputs() == null ? null : new ArrayList<>(n.getOutputs()));
        if (n.getParams() != null) {
            copy.getParams().putAll(n.getParams());
        }
        return copy;
    }

    /** Plan 2648 (F-flow-03): defensive copy of a GraphStream for launch-time rewrite. */
    private static io.nop.stream.core.model.graph.GraphStream copyStream(
            io.nop.stream.core.model.graph.GraphStream s) {
        io.nop.stream.core.model.graph.GraphStream copy =
                new io.nop.stream.core.model.graph.GraphStream();
        copy.setId(s.getId());
        copy.setFromOperator(s.getFromOperator());
        copy.setToOperator(s.getToOperator());
        copy.setSchema(s.getSchema());
        copy.setOutputTag(s.getOutputTag());
        copy.setFlowControlPolicy(s.getFlowControlPolicy());
        copy.setQueueCapacity(s.getQueueCapacity());
        copy.setReceiveWindow(s.getReceiveWindow());
        copy.setPacketSize(s.getPacketSize());
        if (s.getPartitioning() != null) {
            io.nop.stream.core.model.graph.EdgePartitioning p =
                    new io.nop.stream.core.model.graph.EdgePartitioning();
            p.setType(s.getPartitioning().getType());
            p.setKeyExpr(s.getPartitioning().getKeyExpr());
            copy.setPartitioning(p);
        }
        return copy;
    }

    private static <T> void replaceInstance(List<T> list, T from, T to) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == from) {
                list.set(i, to);
                return;
            }
        }
    }

    private static String paramText(GraphNode n, String key) {
        Object v = n.getParams().get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * join node → {@code EquiJoinOperator} provider. params: joinType (INNER/LEFT/
     * RIGHT/FULL), window (the normalized WindowSpec map — duration consumed from its
     * config), timeout/leftTimeout/rightTimeout (Number millis or DSL duration text).
     *
     * <p>FDP-5 (plan 2026-12-02 post-2597 Phase 3): the normalized window rides the
     * IR as a canonical JSON map ({@code config.duration}), and the timeout
     * declarations are attribute strings — an {@code instanceof Number} read silently
     * dropped both (window join degraded to an unwindowed join, timeout silently 0).
     * Both faces are now parsed typed; a window declaration without a readable
     * duration fails instead of silently unwindowing.
     */
    public static OperatorProvider join(GraphNode node, AssemblyContext ctx) {
        String joinType = String.valueOf(node.getParams().getOrDefault("joinType", "INNER"));
        Long windowDuration = windowDurationMillis(node);
        long timeout = timeoutParam(node, "timeout", 0L);
        long leftTimeout = timeoutParam(node, "leftTimeout", timeout);
        long rightTimeout = timeoutParam(node, "rightTimeout", timeout);
        io.nop.stream.core.model.JoinType type;
        try {
            type = io.nop.stream.core.model.JoinType.valueOf(joinType);
        } catch (IllegalArgumentException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "join node '" + node.getId() + "' has unknown joinType '" + joinType + "'");
        }
        final io.nop.stream.core.operators.join.EquiJoinOperator op =
                joinOperator(node, type, windowDuration, leftTimeout, rightTimeout);
        return fnCtx -> op.provider().setup(fnCtx);
    }

    /**
     * FDP-5 test/consumption seam: the operator the join resolver builds. Package
     * visible so the launch-face regression pins can assert the parsed window/timeout
     * values directly (the operator carries no getters of its own).
     */
    static io.nop.stream.core.operators.join.EquiJoinOperator joinOperator(GraphNode node,
            io.nop.stream.core.model.JoinType type, Long windowDuration,
            long leftTimeout, long rightTimeout) {
        return new io.nop.stream.core.operators.join.EquiJoinOperator(type, windowDuration,
                leftTimeout, rightTimeout);
    }

    /**
     * FDP-5: window duration from the normalized WindowSpec map (params.window →
     * config.duration, Number millis or DSL duration text). A window declaration
     * whose duration cannot be read is a typed failure — never a silent unwindowed
     * join.
     */
    static Long windowDurationMillis(GraphNode node) {
        Object window = node.getParams().get("window");
        if (window == null) {
            return null;
        }
        if (window instanceof java.util.Map<?, ?> spec) {
            Object config = spec.get("config");
            if (config instanceof java.util.Map<?, ?> cfg) {
                Object duration = cfg.get("duration") != null ? cfg.get("duration")
                        : cfg.get("size");
                if (duration != null) {
                    return parseDurationValue(node, duration);
                }
            }
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "join node '" + node.getId() + "' declares a window but its normalized"
                            + " WindowSpec carries no readable duration — the window join"
                            + " would silently degrade to an unwindowed join");
        }
        if (window instanceof Number n) {
            return n.longValue();
        }
        return parseDurationValue(node, window);
    }

    /** FDP-5: timeout/leftTimeout/rightTimeout — Number millis or DSL duration text. */
    static long timeoutParam(GraphNode node, String key, long dft) {
        Object v = node.getParams().get(key);
        if (v == null) {
            return dft;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        return parseDurationValue(node, v);
    }

    private static long parseDurationValue(GraphNode node, Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        String text = String.valueOf(value).trim();
        try {
            return io.nop.stream.flow.builder.WindowTriggerCatalog.parseDurationMillis(text);
        } catch (Exception e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "join node '" + node.getId() + "' duration value '" + text
                            + "' is not a valid duration (Number millis or DSL text like"
                            + " '500ms'/'5s'/'2m'): " + e.getMessage());
        }
    }

    /**
     * sideOutput node → {@link SideOutputTapOperator} provider: params.tag names the
     * side-output tag; params.condition is the raw XPL expression text (the IR keeps
     * declarations, never compiled objects) compiled here with the same scope
     * discipline as the join-key expressions ({@code event} binding, unregistered
     * scope vars allowed). Null condition = unconditional copy-all tap.
     */
    public static OperatorProvider sideOutput(GraphNode node, AssemblyContext ctx) {
        Object tagRef = node.getParams().get("tag");
        if (tagRef == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "sideOutput node '" + node.getId() + "' requires params.tag");
        }
        OutputTag<?> tag = new OutputTag(String.valueOf(tagRef),
                io.nop.stream.core.common.typeinfo.UnknownTypeInformation.INSTANCE);
        Object condRef = node.getParams().get("condition");
        final IEvalAction condition;
        if (condRef != null) {
            io.nop.xlang.api.XLangCompileTool tool = io.nop.xlang.api.XLang.newCompileTool()
                    .allowUnregisteredScopeVar(true);
            try {
                condition = tool.compileSimpleExpr(null, String.valueOf(condRef));
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "sideOutput node '" + node.getId() + "' condition '"
                                + condRef + "' is not a valid expression: " + e.getMessage());
            }
        } else {
            condition = null;
        }
        return fnCtx -> new SideOutputTapOperator(tag, condition);
    }

    /**
     * WI8 multi-pattern cep launch-time expansion (never mutates the input IR): a cep
     * node carrying N&gt;1 patterns[] entries expands into N per-pattern cep nodes —
     * each copies the original node's single input edge and owns exactly one outgoing
     * stream (to the consumer bound via input=&lt;channel&gt;). The shared upstream chain
     * (source/timestamps/keyBy) is NOT duplicated — design §3.3. Pattern entries'
     * operatorId retarget to the expanded node ids so the resolver reads
     * params.patternRef = the entry id (pattern XML is keyed by spec id).
     *
     * @return the rewritten IR (same instance when no multi-pattern cep is present)
     */
    public static GraphIR rewriteCepMultiPattern(GraphIR ir) {
        if (ir.getPatterns() == null || ir.getPatterns().isEmpty()) {
            return ir;
        }
        // operatorId → pattern entries (declaration order)
        Map<String, java.util.List<io.nop.stream.core.model.graph.GraphPatternSpec>> byOperator =
                new LinkedHashMap<>();
        for (io.nop.stream.core.model.graph.GraphPatternSpec p : ir.getPatterns()) {
            byOperator.computeIfAbsent(p.getOperatorId(), k -> new ArrayList<>()).add(p);
        }
        Map<String, io.nop.stream.core.model.graph.GraphNode> byId = new HashMap<>();
        ir.getOperators().forEach(n -> byId.put(n.getId(), n));
        Map<String, List<io.nop.stream.core.model.graph.GraphStream>> incoming = new HashMap<>();
        Map<String, List<io.nop.stream.core.model.graph.GraphStream>> outgoing = new HashMap<>();
        for (io.nop.stream.core.model.graph.GraphStream st : ir.getStreams()) {
            incoming.computeIfAbsent(st.getToOperator(), k -> new ArrayList<>()).add(st);
            outgoing.computeIfAbsent(st.getFromOperator(), k -> new ArrayList<>()).add(st);
        }

        // E3 R2 m5 (WI8)：重写不原地修改输入 IR——retarget 一律产出新对象
        // （entry/stream 拷贝），原 IR 对 fingerprint/复用调用方保持只读。
        List<io.nop.stream.core.model.graph.GraphNode> newOperators =
                new ArrayList<>(ir.getOperators());
        List<io.nop.stream.core.model.graph.GraphStream> newStreams =
                new ArrayList<>(ir.getStreams());
        List<io.nop.stream.core.model.graph.GraphPatternSpec> newPatterns =
                new ArrayList<>();
        for (io.nop.stream.core.model.graph.GraphPatternSpec p : ir.getPatterns()) {
            io.nop.stream.core.model.graph.GraphPatternSpec copy =
                    new io.nop.stream.core.model.graph.GraphPatternSpec();
            copy.setId(p.getId());
            copy.setOperatorId(p.getOperatorId());
            copy.setOutput(p.getOutput());
            copy.getSpec().putAll(p.getSpec());
            newPatterns.add(copy);
        }
        Map<String, io.nop.stream.core.model.graph.GraphPatternSpec> newPatternById = new LinkedHashMap<>();
        for (io.nop.stream.core.model.graph.GraphPatternSpec p : newPatterns) {
            newPatternById.put(p.getId(), p);
        }
        Map<String, io.nop.stream.core.model.graph.GraphStream> newStreamById = new LinkedHashMap<>();
        for (io.nop.stream.core.model.graph.GraphStream st : newStreams) {
            newStreamById.put(st.getId(), st);
        }
        boolean changed = false;
        // Audit 2026-12-30 (flow finding 9): durable-state decls owned by rewritten
        // cep nodes are retargeted per channel into this list.
        List<io.nop.stream.core.model.graph.GraphStateDecl> rewrittenStateDecls =
                new ArrayList<>();
        java.util.Set<String> rewrittenOwnerIds = new java.util.HashSet<>();
        for (Map.Entry<String, java.util.List<io.nop.stream.core.model.graph.GraphPatternSpec>> en
                : byOperator.entrySet()) {
            java.util.List<io.nop.stream.core.model.graph.GraphPatternSpec> entries = en.getValue();
            if (entries.size() <= 1) {
                continue;
            }
            io.nop.stream.core.model.graph.GraphNode cep = byId.get(en.getKey());
            if (cep == null) {
                continue;
            }
            changed = true;
            rewrittenOwnerIds.add(cep.getId());
            List<io.nop.stream.core.model.graph.GraphStream> ins =
                    incoming.getOrDefault(cep.getId(), List.of());
            if (ins.size() != 1) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "multi-pattern cep node '" + cep.getId() + "' must have exactly one "
                                + "input edge, found " + ins.size());
            }
            io.nop.stream.core.model.graph.GraphStream inEdge = ins.get(0);
            List<io.nop.stream.core.model.graph.GraphStream> outs =
                    outgoing.getOrDefault(cep.getId(), List.of());
            if (outs.isEmpty()) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "multi-pattern cep node '" + cep.getId() + "' has no outgoing "
                                + "stream — each pattern channel needs a consumer");
            }
            // E3 R2 M3 (WI8)：通道 fan-out（channel / channel@consumer 系列边）与
            // node-id 直连消费者（首 pattern 语义）均合法——按通道前缀归组，
            // 未匹配任何通道的出边归首 pattern 展开节点。
            Map<String, List<io.nop.stream.core.model.graph.GraphStream>> outsByChannel =
                    new LinkedHashMap<>();
            List<io.nop.stream.core.model.graph.GraphStream> nodeIdOuts = new ArrayList<>();
            for (io.nop.stream.core.model.graph.GraphStream out : outs) {
                String matched = null;
                for (io.nop.stream.core.model.graph.GraphPatternSpec entry : entries) {
                    String ch = entry.getOutput();
                    if (out.getId().equals(ch) || out.getId().startsWith(ch + "@")) {
                        matched = ch;
                        break;
                    }
                }
                if (matched == null) {
                    nodeIdOuts.add(out);
                } else {
                    outsByChannel.computeIfAbsent(matched, k -> new ArrayList<>()).add(out);
                }
            }
            for (io.nop.stream.core.model.graph.GraphPatternSpec entry : entries) {
                String channel = entry.getOutput();
                List<io.nop.stream.core.model.graph.GraphStream> group =
                        outsByChannel.get(channel);
                if (group == null || group.isEmpty()) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "multi-pattern cep node '" + cep.getId() + "' pattern channel '"
                                    + channel + "' has no outgoing stream");
                }
                String newNodeId = cep.getId() + "@" + channel;
                io.nop.stream.core.model.graph.GraphNode clone = new io.nop.stream.core.model.graph.GraphNode();
                clone.setId(newNodeId);
                clone.setKind(cep.getKind());
                clone.setParallelism(cep.getParallelism());
                clone.getParams().putAll(cep.getParams());
                clone.getParams().put("patternRef", entry.getId());
                // E3 R1 m5 (WI8)：子级 bean 覆盖优先（spec.bean 由 normalize 保留），
                // 缺省回退节点级 bean
                Object childBean = entry.getSpec().get("bean");
                if (childBean != null && !String.valueOf(childBean).isEmpty()) {
                    clone.getParams().put("bean", childBean);
                }
                clone.setInputs(List.of(inEdge.getId()));
                List<String> outIds = new ArrayList<>();
                for (io.nop.stream.core.model.graph.GraphStream out : group) {
                    outIds.add(out.getId());
                }
                clone.setOutputs(outIds);
                // Audit 2026-12-30 (flow finding 9): the clone previously dropped
                // keying/participant/shardable/parallelismLocked AND its durable-state
                // declarations — leaving `cep1-pattern-state` (owner=cep1) pointing at a
                // node that no longer exists (a dangling-owner IR shape the module's own
                // validateStateDecls typed-fails on) while each expanded node carried no
                // state declaration for a stateful kind. Retarget the owned decls per
                // channel and keep the node facets on the clone.
                clone.setKeying(cep.getKeying());
                clone.setParticipant(cep.isParticipant());
                clone.setShardable(cep.getShardable());
                clone.setParallelismLocked(cep.isParallelismLocked());
                List<String> cloneStateRefs = new ArrayList<>();
                if (ir.getStates() != null) {
                    String ownerPrefix = cep.getId() + "-";
                    for (io.nop.stream.core.model.graph.GraphStateDecl decl : ir.getStates()) {
                        if (cep.getId().equals(decl.getOwner())) {
                            String newName = newNodeId
                                    + decl.getName().substring(ownerPrefix.length() - 1);
                            io.nop.stream.core.model.graph.GraphStateDecl retargeted =
                                    new io.nop.stream.core.model.graph.GraphStateDecl();
                            retargeted.setName(newName);
                            retargeted.setKind(decl.getKind());
                            retargeted.setScope(decl.getScope());
                            retargeted.setOwner(newNodeId);
                            retargeted.setKeySchema(decl.getKeySchema());
                            retargeted.setValueSchema(decl.getValueSchema());
                            retargeted.setTtlMs(decl.getTtlMs());
                            if (rewrittenStateDecls != null) {
                                rewrittenStateDecls.add(retargeted);
                            }
                            cloneStateRefs.add(newName);
                        }
                    }
                }
                clone.setStates(cloneStateRefs);
                newOperators.remove(cep);
                newOperators.add(clone);
                // input edge copy（首 entry 保留原 id，后续 channel@ 派生）
                String inEdgeId = newStreamById.containsKey(inEdge.getId())
                        && newStreamById.get(inEdge.getId()).getToOperator().equals(cep.getId())
                        ? inEdge.getId() : inEdge.getId() + "@" + channel;
                io.nop.stream.core.model.graph.GraphStream newIn =
                        new io.nop.stream.core.model.graph.GraphStream();
                newIn.setId(inEdgeId);
                newIn.setFromOperator(inEdge.getFromOperator());
                newIn.setToOperator(newNodeId);
                newIn.setPartitioning(inEdge.getPartitioning());
                io.nop.stream.core.model.graph.GraphStream replaced =
                        newStreamById.put(inEdgeId, newIn);
                if (replaced != null && replaced != newIn) {
                    newStreams.set(indexOf(newStreams, replaced), newIn);
                } else if (replaced == null) {
                    newStreams.add(newIn);
                }
                for (io.nop.stream.core.model.graph.GraphStream out : group) {
                    io.nop.stream.core.model.graph.GraphStream copy =
                            new io.nop.stream.core.model.graph.GraphStream();
                    copy.setId(out.getId());
                    copy.setFromOperator(newNodeId);
                    copy.setToOperator(out.getToOperator());
                    copy.setPartitioning(out.getPartitioning());
                    copy.setOutputTag(out.getOutputTag());
                    newStreams.set(indexOf(newStreams, out), copy);
                    newStreamById.put(out.getId(), copy);
                }
                // pattern entry operatorId retarget（拷贝对象）
                newPatternById.get(entry.getId()).setOperatorId(newNodeId);
            }
            // node-id 直连消费者 → 首 pattern 展开节点（builder 面的既定语义）
            if (!nodeIdOuts.isEmpty()) {
                String firstNodeId = cep.getId() + "@" + entries.get(0).getOutput();
                for (io.nop.stream.core.model.graph.GraphStream out : nodeIdOuts) {
                    io.nop.stream.core.model.graph.GraphStream copy =
                            new io.nop.stream.core.model.graph.GraphStream();
                    copy.setId(out.getId());
                    copy.setFromOperator(firstNodeId);
                    copy.setToOperator(out.getToOperator());
                    copy.setPartitioning(out.getPartitioning());
                    copy.setOutputTag(out.getOutputTag());
                    newStreams.set(indexOf(newStreams, out), copy);
                    newStreamById.put(out.getId(), copy);
                }
            }
            newOperators.remove(cep);
        }
        if (!changed) {
            return ir;
        }
        GraphIR rewritten = new GraphIR();
        rewritten.setVersion(ir.getVersion());
        rewritten.setOperators(newOperators);
        rewritten.setStreams(newStreams);
        rewritten.setSources(ir.getSources());
        rewritten.setSinks(ir.getSinks());
        rewritten.setPatterns(newPatterns);
        // Audit 2026-12-30 (flow finding 9): drop the rewritten cep nodes' owned decls
        // (their owners no longer exist — dangling owner) and install the per-channel
        // retargeted decls, canonical name order.
        List<io.nop.stream.core.model.graph.GraphStateDecl> newStates = new ArrayList<>();
        if (ir.getStates() != null) {
            for (io.nop.stream.core.model.graph.GraphStateDecl decl : ir.getStates()) {
                if (!rewrittenOwnerIds.contains(decl.getOwner())) {
                    newStates.add(decl);
                }
            }
        }
        newStates.addAll(rewrittenStateDecls);
        newStates.sort((a, b) -> a.getName().compareTo(b.getName()));
        rewritten.setStates(newStates);
        rewritten.setRequirements(ir.getRequirements());
        rewritten.setLifecycle(ir.getLifecycle());
        return rewritten;
    }

    private static int indexOf(List<?> list, Object target) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == target)
                return i;
        }
        return -1;
    }
}
