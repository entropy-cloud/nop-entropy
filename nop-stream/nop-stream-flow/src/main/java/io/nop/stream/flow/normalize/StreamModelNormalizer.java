/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:   https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.normalize;

import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.model.graph.EdgePartitioning;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphPatternSpec;
import io.nop.stream.core.model.graph.GraphSinkSpec;
import io.nop.stream.core.model.graph.GraphSourceSpec;
import io.nop.stream.core.model.graph.GraphStateDecl;
import io.nop.stream.core.model.graph.GraphStream;
import io.nop.stream.core.model.graph.KeyingSpec;
import io.nop.stream.core.model.graph.WindowSpec;
import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 规范化编译器（graph-ir roadmap WI3；design §3.2 归一化规则表）。
 *
 * <p><b>输入是持久化形态</b>：stream.xml 解析出的 {@link XNode}（xdef 校验后的声明树），
 * 而非 xdef 生成的 {@code StreamModel} bean——xpl-fn 在 bean 层已编译为
 * {@code IEvalFunction}，声明文本不可逆丢失（deep-analysis E-B1）。本类是纯函数：
 * 相同输入永远产出相同 GraphIR，无任何副作用或全局状态读取。
 *
 * <p>归一化规则：
 * <ul>
 *   <li>{@code <keyBy>} 顶点摊平：并入上游边 {@code partitioning=HASH keyExpr}，
 *       下游节点获得 {@code keying}；keyBy 不再是节点。</li>
 *   <li>{@code <window strategyRef>} + 子元素覆盖 → {@code WindowSpec} 全量内联，
 *       注册表引用解引后仅保留声明值。</li>
 *   <li>{@code <aggregators>/<joins>} 注册表在使用点内联展开。</li>
 *   <li>sink 提交协议改显式声明：{@code consistencyCapability} →
 *       {@code commitProtocol}；{@code checkpointParticipants} → {@code participant}
 *       标志（对 sink 与普通算子均生效）。</li>
 *   <li>xdef 默认值显式写全（parallelism=1、partition=FORWARD、checkpoint
 *       enabled=true 等）；bean 名 / xpl 源码原样保留为字符串。</li>
 *   <li>所有列表按 id 排序（canonical form——同一语义的等价写法逐字节相同）。</li>
 * </ul>
 *
 * <p>范围边界：checkpoint/env 配置、coders、requirements 属部署/运行时配置，
 * 不属于图语义，由 DSL 模型继续承载（design §3.2：IR 是图语义的事实源）；
 * env 级 parallelism/watermarkInterval/checkpoint 声明由 {@code IrStreamLauncher.launch}
 * 入口显式消费（FDP-14，plan 2026-12-02 post-2597 Phase 3）——compile() 纯编译入口
 * 不承载 env 配置，属已声明边界。
 * 顶层 {@code <sql>} 与 {@code <sqlTransform>} 需要 SQL → IR 直出（WI9），
 * 当前显式 fail-fast，不做静默跳过。
 */
public final class StreamModelNormalizer {

    private StreamModelNormalizer() {
    }

    private static final Set<String> TRANSFORM_KINDS = new LinkedHashSet<>(List.of(
            "source", "sink", "keyBy", "map", "flatMap", "filter", "window",
            "aggregate", "join", "reduce", "process", "cep", "timestampsAndWatermarks",
            "union", "sideOutput", "custom", "sqlTransform"));

    /** transform 元素名 → IR kind（keyBy 摊平，永不成为节点）。 */
    private static String irKind(String tagName) {
        return switch (tagName) {
            case "timestampsAndWatermarks" -> "timestamps-and-watermarks";
            default -> tagName;
        };
    }

    /**
     * @param streamNode xdef 校验后的 stream.xml 声明树（根 tag 为 stream）
     */
    public static GraphIR normalize(XNode streamNode) {
        if (streamNode == null)
            throw invalidArg("normalize: stream node is null");

        if (streamNode.childByTag("sql") != null)
            throw unsupported(
                    "normalize: top-level <sql> is a model generator whose compilation "
                            + "produces a stream model, not IR entries — SQL-to-IR direct "
                            + "compilation arrives with WI9; not silently skipped");

        NormalizeCtx ctx = new NormalizeCtx(streamNode);
        collectTransforms(ctx);
        collectEdges(ctx);
        collapseKeyBy(ctx);
        collapseVirtualWindow(ctx);
        buildStreams(ctx);
        rejectHashIntoMultiInput(ctx);
        buildOperators(ctx);
        buildSources(ctx);
        buildSinks(ctx);
        buildPatterns(ctx);
        buildLifecycle(ctx);

        GraphIR ir = new GraphIR();
        ir.setOperators(sorted(ctx.operators, GraphNode::getId));
        ir.setStreams(sorted(ctx.streams, GraphStream::getId));
        ir.setSources(sorted(ctx.sources, GraphSourceSpec::getId));
        ir.setSinks(sorted(ctx.sinks, GraphSinkSpec::getId));
        ir.setPatterns(sorted(ctx.patterns, GraphPatternSpec::getId));
        ir.setStates(sorted(ctx.states, GraphStateDecl::getName));
        if (!ctx.lifecycle.isEmpty())
            ir.setLifecycle(ctx.lifecycle);
        // WI3 重开契约：框架自有 durable state 与运行需求从声明特征确定性派生
        // （单一实现，与程序化通路共用 GraphIRRuntimeFace）；派生结果必须过 typed
        // 合同校验（缺声明/悬空引用/组合 typed fail 的编译面形态）
        // E3 R2 m7 (WI8)：patterns[] id 唯一性——重复 spec id 会让
        // AssemblyContext.patternXml last-write-wins 静默绑错 pattern XML
        java.util.Set<String> patternIds = new java.util.HashSet<>();
        for (io.nop.stream.core.model.graph.GraphPatternSpec p : ctx.patterns) {
            if (!patternIds.add(p.getId()))
                throw invalidArg("normalize: duplicate pattern spec id "
                        + p.getId() + " — single-pattern patternRef and the multi-pattern"
                        + " expansion share one id space, which must be globally unique");
        }
        io.nop.stream.core.model.graph.GraphIRRuntimeFace.derive(ir);
        io.nop.stream.core.model.GraphIRContracts.validateStateDecls(ir);
        io.nop.stream.core.model.GraphIRContracts.validateRequirements(ir.getRequirements());
        return ir;
    }

    // ==================== 内部上下文 ====================

    private static final class NormalizeCtx {
        final XNode root;
        /** transform id → transform XNode（keyBy 也登记，摊平阶段剔除）。 */
        final Map<String, XNode> transforms = new LinkedHashMap<>();
        /** transform id → 其 tag 名（map/filter/…）。 */
        final Map<String, String> transformTags = new LinkedHashMap<>();
        /** edge id → edge XNode。 */
        final Map<String, XNode> edges = new LinkedHashMap<>();
        /** checkpointParticipants 声明的算子 id 集合。 */
        final Set<String> participants = new LinkedHashSet<>();

        final List<GraphNode> operators = new ArrayList<>();
        final List<GraphStream> streams = new ArrayList<>();
        final List<GraphSourceSpec> sources = new ArrayList<>();
        final List<GraphSinkSpec> sinks = new ArrayList<>();
        final List<GraphPatternSpec> patterns = new ArrayList<>();
        final List<GraphStateDecl> states = new ArrayList<>();
        final Map<String, Object> lifecycle = new TreeMap<>();

        /** keyBy id → keyExpr（摊平用）。 */
        final Map<String, String> keyByExprs = new LinkedHashMap<>();
        /** 摊平后的边（id → [from, to]），keyBy 中间跳已消除。 */
        final Map<String, String[]> resolvedEdges = new LinkedHashMap<>();
        /** 摊平边 id → HASH keyExpr（仅 keyBy 摊平产生的边有值）。 */
        final Map<String, String> resolvedKeyExprs = new LinkedHashMap<>();
        /** Plan 2648: 摊平边 id → join side 声明（left/right，仅声明在指向 join 的边上有值）。 */
        final Map<String, String> resolvedJoinSides = new LinkedHashMap<>();
        /** 摊平边 id → 承载其边级元数据的声明边 XNode（WI6 canonical：派生边继承
         * X→keyBy 物理边的元数据）。 */
        final Map<String, XNode> resolvedEdgeMeta = new LinkedHashMap<>();
        /** 虚拟 <window> 构建点：消费 transform id → 内联 WindowSpec（window 不成为节点）。 */
        final Map<String, io.nop.stream.core.model.graph.WindowSpec> virtualWindowSpecs =
                new LinkedHashMap<>();

        NormalizeCtx(XNode root) {
            this.root = root;
        }

        /** @return 流出本节点的边 id 列表（按 edge id 排序，canonical 序）。 */
        List<String> outgoing(String transformId) {
            List<String> out = new ArrayList<>();
            resolvedEdges.forEach((id, ft) -> {
                if (ft[0].equals(transformId))
                    out.add(id);
            });
            out.sort(Comparator.naturalOrder());
            return out;
        }

        List<String> incoming(String transformId) {
            List<String> in = new ArrayList<>();
            resolvedEdges.forEach((id, ft) -> {
                if (ft[1].equals(transformId))
                    in.add(id);
            });
            in.sort(Comparator.naturalOrder());
            return in;
        }
    }

    // ==================== 收集阶段 ====================

    private static void collectEdges(NormalizeCtx ctx) {
        XNode edges = ctx.root.childByTag("edges");
        if (edges != null) {
            for (XNode e : edges.getChildren()) {
                String id = e.attrText("id");
                if (ctx.edges.putIfAbsent(id, e) != null)
                    throw invalidArg("normalize: duplicate edge id " + id);
                // FDP-6（WI14 keep-reject 对齐）：边 flow-control 四属性在路径 A 是
                // typed reject（无执行载体），IR 面同样拒绝——绝不静默接受后 canonical
                // 化死数据
                for (String attr : new String[]{"flowControlPolicy", "queueCapacity",
                        "receiveWindow", "packetSize"}) {
                    if (e.attrText(attr) != null)
                        throw invalidArg("normalize: edge " + id
                                + " declares flow-control attribute '" + attr
                                + "' — the declarative wiring has no execution carrier on"
                                + " either build path (WI14 adjudicated keep-reject)");
                }
            }
        }
        resolveNamedBindings(ctx);
    }

    /**
     * WI8 DSL v2 命名流绑定（stream-dsl-design §2/§3.1）：{@code as} 声明节点的输出
     * 命名流（数据通道身份），{@code input} 绑定输入命名流。解析为合成边注入
     * {@code ctx.edges}——边 id = 通道名（首个消费者），后续消费者按
     * {@code channel@consumer} 派生（与 keyBy 摊平同一惯例），位置性边序不受影响。
     * 冲突全部 typed fail-fast：重复通道生产者、无生产者的 input、同时声明显式入边
     * 与 input 绑定、绑定指向 keyBy 中间节点。
     */
    private static void resolveNamedBindings(NormalizeCtx ctx) {
        // 通道 → 生产者节点（as 声明）
        Map<String, String> channelProducer = new LinkedHashMap<>();
        for (Map.Entry<String, XNode> en : ctx.transforms.entrySet()) {
            String as = en.getValue().attrText("as");
            if (as == null || as.isEmpty())
                continue;
            String prodTag = ctx.transformTags.get(en.getKey());
            if ("keyBy".equals(prodTag))
                throw invalidArg("normalize: keyBy " + en.getKey()
                        + " cannot declare as= — keyBy flattens into edge partitioning");
            // E3 R1 m2 (WI8)：sink 无输出流，as= 无语义
            if ("sink".equals(prodTag))
                throw invalidArg("normalize: sink " + en.getKey()
                        + " cannot declare as= — a sink has no output stream");
            // E3 R1 m3 (WI8)：通道名不得别名 transform id
            if (ctx.transforms.containsKey(as))
                throw invalidArg("normalize: named stream channel '" + as
                        + "' collides with a transform id — channel identity must not "
                        + "alias a node identity");
            String prev = channelProducer.putIfAbsent(as, en.getKey());
            if (prev != null)
                throw invalidArg("normalize: named stream channel '" + as
                        + "' has duplicate producers (" + prev + ", " + en.getKey() + ")");
        }
        // WI8 multi-pattern cep：每个 <pattern as=...> 子声明是 cep 节点的输出通道
        for (Map.Entry<String, XNode> en : ctx.transforms.entrySet()) {
            if (!"cep".equals(ctx.transformTags.get(en.getKey())))
                continue;
            XNode children = en.getValue().childByTag("patterns");
            if (children == null)
                continue;
            for (XNode child : children.getChildren()) {
                String as = child.attrText("as");
                if (as == null || as.isEmpty())
                    continue;
                // E3 R2 M1 (WI8)：子级通道别名 transform id 立即拒绝
                if (ctx.transforms.containsKey(as))
                    throw invalidArg("normalize: named stream channel '"
                            + as + "' collides with a transform id — channel identity "
                            + "must not alias a node identity");
                String prev = channelProducer.putIfAbsent(as, en.getKey());
                if (prev != null)
                    throw invalidArg("normalize: named stream channel '" + as
                            + "' has duplicate producers (" + prev + ", " + en.getKey() + ")");
            }
        }
        for (Map.Entry<String, XNode> en : ctx.transforms.entrySet()) {
            String nodeId = en.getKey();
            String input = en.getValue().attrText("input");
            if (input == null || input.isEmpty())
                continue;
            String tag = ctx.transformTags.get(nodeId);
            if ("keyBy".equals(tag))
                throw invalidArg("normalize: keyBy " + nodeId
                        + " cannot declare input= — keyBy flattens into edge partitioning");
            // E3 R1 m1 (WI8)：source 是拓扑根——入边（含 input= 绑定派生的合成边）
            // 是文法错误，builder 面同样拒绝
            if ("source".equals(tag))
                throw invalidArg("normalize: source " + nodeId
                        + " cannot declare input= — a source has no upstream");
            String producer = channelProducer.get(input);
            if (producer == null)
                throw invalidArg("normalize: <" + tag + " id=" + nodeId
                        + "> binds input='" + input + "' but no producer declares as='"
                        + input + "'");
            // 显式入边与 input 绑定并存 = 歧义绑定
            boolean hasExplicitIncoming = ctx.edges.values().stream()
                    .anyMatch(e -> nodeId.equals(e.attrText("to")));
            if (hasExplicitIncoming)
                throw invalidArg("normalize: <" + tag + " id=" + nodeId
                        + "> declares both an explicit incoming edge and input='" + input
                        + "' — use one binding style");
            // 合成边：首个消费者用通道名，后续按 channel@consumer 派生
            String edgeId = ctx.edges.containsKey(input) ? input + "@" + nodeId : input;
            if (ctx.edges.containsKey(edgeId))
                throw invalidArg("normalize: derived named-binding edge id "
                        + edgeId + " collides with an existing edge");
            io.nop.core.lang.xml.XNode synthetic = io.nop.core.lang.xml.XNode.make("edge");
            synthetic.setAttr("id", edgeId);
            synthetic.setAttr("from", producer);
            synthetic.setAttr("to", nodeId);
            ctx.edges.put(edgeId, synthetic);
        }
    }


    // ==================== typed failure helpers (plan 2648, F-flow-04) ====================

    /**
     * Plan 2648 (F-flow-04): boundary (declared-input) validation failures throw the
     * module-level typed exception with the detail param — never a bare JDK
     * {@link IllegalArgumentException}. Internal programming invariants keep JDK
     * exceptions. All messages are English.
     */
    private static StreamException invalidArg(String detail) {
        StreamException ex = new StreamException(ERR_STREAM_INVALID_ARG);
        ex.param(NopStreamErrors.ARG_DETAIL, detail);
        return ex;
    }

    /** Plan 2648 (F-flow-04): typed reject for unsupported declared SQL surfaces. */
    private static StreamException unsupported(String detail) {
        StreamException ex = new StreamException(ERR_STREAM_INVALID_ARG);
        ex.param(NopStreamErrors.ARG_DETAIL, detail);
        return ex;
    }

    private static void collectTransforms(NormalizeCtx ctx) {
        XNode transforms = ctx.root.childByTag("transforms");
        if (transforms == null)
            return;
        for (XNode t : transforms.getChildren()) {
            String id = t.attrText("id");
            String tag = t.getTagName();
            if (!TRANSFORM_KINDS.contains(tag))
                throw invalidArg(
                        "normalize: unknown transform kind <" + tag + "> (id=" + id + ")");
            if (ctx.transforms.putIfAbsent(id, t) != null)
                throw invalidArg("normalize: duplicate transform id " + id);
            ctx.transformTags.put(id, tag);
            if ("keyBy".equals(tag)) {
                String keyExpr = t.attrText("keyExpr");
                if (keyExpr == null || keyExpr.isEmpty())
                    throw invalidArg(
                            "normalize: <keyBy id=" + id + "> missing keyExpr");
                ctx.keyByExprs.put(id, keyExpr);
            }
        }
        XNode participants = ctx.root.childByTag("checkpointParticipants");
        if (participants != null)
            for (XNode p : participants.getChildren()) {
                String value = p.attrText("value");
                // FDP-9（Phase 3 裁定，normalize 面第一道）：participant id 必须引用
                // 存在的 transform——拼错的 id 在路径 A 是 typed reject，IR 面不得静默
                // 通过（bean instanceof 深校验在 launcher 面有 compiledModel 时补齐）
                if (!ctx.transforms.containsKey(value))
                    throw invalidArg("normalize: checkpointParticipant '"
                            + value + "' does not reference an existing transform");
                ctx.participants.add(value);
            }
    }

    // ==================== keyBy 摊平 ====================

    /**
     * edge(X→K) + edge(K→Y)（K 为 keyBy）⇒ edge(X→Y)，partitioning=HASH K.keyExpr；
     * Y 获得关键 spec（buildOperators 阶段读取）。
     *
     * <p>K 可扇出到多个 transform（如 S1 的 kb-enriched → 两条 CEP 分支）：上游边
     * 按 K 的出边（edge 文档序，去重）逐一展开为 HASH 摊平边；首个展开边保留原边
     * id（单下游 canonical 形态不变），后续展开边 id = 原边id + "@" + 下游 id
     * （确定性派生；与既有边 id 冲突 fail-fast）。展开后所有下游各自持有 keying，
     * 分区语义无分裂。
     */
    private static void collapseKeyBy(NormalizeCtx ctx) {
        // keyBy id → 下游 transform 集合（TreeSet：WI6 canonical 契约——扇出按
        // downstream 节点 id 确定性排序展开，声明边序重排不改变 canonical JSON）
        Map<String, java.util.TreeSet<String>> keyByDownstream = new LinkedHashMap<>();
        ctx.edges.forEach((id, e) -> {
            String from = e.attrText("from");
            String to = e.attrText("to");
            if (ctx.keyByExprs.containsKey(from)) {
                keyByDownstream.computeIfAbsent(from, k -> new java.util.TreeSet<>()).add(to);
            }
        });

        // Audit 2026-12-30 (flow finding 2): a keyBy with NO incoming edge used to have
        // its outgoing edges silently dropped in keyByConsumerEdgeIds without ever being
        // expanded — the downstream lost its input entirely and the failure surfaced
        // later as the unrelated "stream endpoint not mapped to a vertex". Typed-reject
        // the malformed shape here (Path A cannot construct it either).
        for (String keyById : ctx.keyByExprs.keySet()) {
            boolean hasIncoming = false;
            for (XNode e : ctx.edges.values()) {
                if (keyById.equals(e.attrText("to"))) {
                    hasIncoming = true;
                    break;
                }
            }
            if (!hasIncoming) {
                throw invalidArg("normalize: keyBy " + keyById
                        + " has no incoming edge — a keyBy declares the partitioning of its"
                        + " upstream data and must be fed by an edge (chain tails are legal,"
                        + " root keyBy nodes are not)");
            }
        }

        // 边分类（审计 2026-12-30，flow finding 2：keyBy 链传递摊平）：
        //   physical-fanout：to 是 keyBy 且 from 不是 keyBy —— 唯一的物理数据边，
        //     跨 keyBy 链传递展开到全部末端非 keyBy 消费者（deep-most keyExpr 胜出，
        //     与 Path A 的 re-keyBy 语义一致）；
        //   chain-intermediate / keyBy-consumer：from 是 keyBy —— 声明边，丢弃
        //     （保留分区/元数据 typed 检查）；
        //   plain：与 keyBy 无关，原样保留。
        List<String> physicalFanOutEdgeIds = new ArrayList<>();
        List<String> plainEdgeIds = new ArrayList<>();
        List<String> keyByConsumerEdgeIds = new ArrayList<>();
        ctx.edges.forEach((id, e) -> {
            String to = e.attrText("to");
            String from = e.attrText("from");
            boolean toIsKeyBy = ctx.keyByExprs.containsKey(to);
            boolean fromIsKeyBy = ctx.keyByExprs.containsKey(from);
            if (toIsKeyBy && !fromIsKeyBy) {
                physicalFanOutEdgeIds.add(id);
            } else if (fromIsKeyBy) {
                keyByConsumerEdgeIds.add(id);
            } else {
                plainEdgeIds.add(id);
            }
        });
        java.util.Collections.sort(physicalFanOutEdgeIds);

        for (String id : physicalFanOutEdgeIds) {
            XNode e = ctx.edges.get(id);
            String from = e.attrText("from");
            String to = e.attrText("to");
            // X→keyBy：跨 keyBy 链展开到全部末端消费者（downstream id 序确定性，
            // 首边保留原 id，派生 id 冲突 fail-fast）。链上最深 keyBy 的 keyExpr
            // 胜出——re-keyBy 覆盖上游 keying，与 Path A 的 KeyedStream.rekeyBy 语义一致
            List<String[]> terminals = new ArrayList<>(); // [terminalId, keyExpr]
            resolveKeyByTerminals(ctx, keyByDownstream, to, to, ctx.keyByExprs.get(to),
                    new java.util.LinkedHashSet<>(), terminals);
            if (terminals.isEmpty()) {
                throw invalidArg("normalize: keyBy " + to
                        + " has no outgoing edge");
            }
            java.util.Set<String> seenTerminals = new java.util.HashSet<>();
            for (String[] terminal : terminals) {
                if (!seenTerminals.add(terminal[0])) {
                    throw invalidArg("normalize: keyBy " + to
                            + " reaches terminal consumer " + terminal[0]
                            + " through multiple keyBy chain paths with diverging key"
                            + " expressions — the derived HASH edge would be ambiguous;"
                            + " restructure the declaration so each consumer has one chain path");
                }
            }
            int i = 0;
            for (String[] terminal : terminals) {
                String down = terminal[0];
                String keyExpr = terminal[1];
                String edgeId = i == 0 ? id : id + "@" + down;
                if (i > 0 && ctx.edges.containsKey(edgeId))
                    throw invalidArg("normalize: derived edge id "
                            + edgeId + " collides with an existing edge");
                ctx.resolvedEdges.put(edgeId, new String[]{from, down});
                ctx.resolvedKeyExprs.put(edgeId, keyExpr);
                // WI6 canonical 契约：边级元数据完整保留——派生边继承 X→keyBy
                // 物理边的元数据声明（该边才是真实数据边）
                ctx.resolvedEdgeMeta.put(edgeId, e);
                i++;
            }
        }
        for (String id : keyByConsumerEdgeIds) {
            XNode e = ctx.edges.get(id);
            String from = e.attrText("from");
            String to = e.attrText("to");
            // keyBy→Y（含 keyBy→keyBy 链中间边）边本身丢弃（并入上游展开边）。
            // E3 R2 M2 (WI8)：该边上声明的非 FORWARD 分区会被静默丢弃——typed reject，
            // 绝不静默降级
            String declared = e.attrText("partition", "FORWARD");
            if (!"FORWARD".equalsIgnoreCase(declared)) {
                throw invalidArg("normalize: edge " + id
                        + " (" + from + " -> " + to + ") declares partition=" + declared
                        + " on a keyBy-to-consumer edge — keyBy flattening enforces HASH+keyExpr;"
                        + " silently dropping a declared partitioning is a grammar error");
            }
            // WI6 canonical 契约：keyBy→consumer 边上的边级元数据在扇出中无法唯一
            // 归属（N 条派生边共享同一声明即歧义）——typed reject，不静默丢弃
            for (String meta : new String[]{"outputTag", "flowControlPolicy",
                    "queueCapacity", "receiveWindow", "packetSize"}) {
                if (e.attrText(meta) != null) {
                    throw invalidArg("normalize: edge " + id
                            + " (" + from + " -> " + to + ") declares " + meta
                            + " on a keyBy-to-consumer edge — fan-out expands to N derived HASH edges"
                            + " where per-edge metadata cannot be uniquely attributed; declare it on the X-to-keyBy physical edge instead");
                }
            }
        }
        for (String id : plainEdgeIds) {
            XNode e = ctx.edges.get(id);
            ctx.resolvedEdges.put(id, new String[]{e.attrText("from"), e.attrText("to")});
            ctx.resolvedEdgeMeta.put(id, e);
        }
    }

    /**
     * Audit 2026-12-30 (flow finding 2): resolves the terminal non-keyBy consumers
     * reachable from a keyBy node across chained keyBy declarations
     * ({@code X → K1 → K2 → Y}). Chained keyBy previously produced an IR referencing
     * the intermediate keyBy id as a stream endpoint — an invalid graph the compiler
     * only reported later as "stream endpoint not mapped to a vertex" (Path A accepts
     * re-keyBy, so the dual-path contract was broken). Each terminal carries the
     * deepest keyBy's keyExpr on its path (re-keyBy overrides the upstream keying).
     * A keyBy cycle is a typed grammar error, never a silent drop.
     */
    private static void resolveKeyByTerminals(NormalizeCtx ctx,
                                              Map<String, java.util.TreeSet<String>> keyByDownstream,
                                              String originKeyBy, String current, String pathKeyExpr,
                                              java.util.Set<String> visited,
                                              List<String[]> terminals) {
        if (!visited.add(current)) {
            throw invalidArg("normalize: keyBy chain reaches " + current
                    + " twice (cycle through keyBy nodes starting at " + originKeyBy
                    + ") — keyBy chains must be acyclic");
        }
        java.util.TreeSet<String> downs = keyByDownstream.get(current);
        if (downs == null || downs.isEmpty()) {
            // chain tail with no consumer: the origin keyBy expands to nothing —
            // the caller typed-rejects an empty terminal set
            return;
        }
        String deepestKeyExpr = ctx.keyByExprs.containsKey(current)
                ? ctx.keyByExprs.get(current) : pathKeyExpr;
        for (String down : downs) {
            if (ctx.keyByExprs.containsKey(down)) {
                resolveKeyByTerminals(ctx, keyByDownstream, originKeyBy, down,
                        deepestKeyExpr, visited, terminals);
            } else {
                terminals.add(new String[]{down, deepestKeyExpr});
            }
        }
    }

    // ==================== 虚拟 window 构建点 ====================

    /**
     * {@code <window>} 是虚拟构建点（legacy buildWindow 同语义：产出 WindowedStream、
     * 无自有顶点——窗口算子属于其后的 {@code <aggregate>}/{@code <reduce>} 消费者）。
     * 归一化：window 节点消除，其内联 WindowSpec 绑定到唯一下游消费者；入边（含
     * keyBy 摊平 HASH 边）改写为直连消费者，出边丢弃。多下游/无下游/消费者类型不符
     * 一律 typed fail-fast（不静默跳过）。
     */
    private static void collapseVirtualWindow(NormalizeCtx ctx) {
        for (Map.Entry<String, String> en : new LinkedHashMap<>(ctx.transformTags).entrySet()) {
            if (!"window".equals(en.getValue()))
                continue;
            String winId = en.getKey();
            XNode winNode = ctx.transforms.get(winId);
            List<String> outs = ctx.outgoing(winId);
            if (outs.size() != 1)
                throw invalidArg("normalize: window " + winId
                        + " must feed exactly one aggregate/reduce consumer, found "
                        + outs.size());
            String consumer = ctx.resolvedEdges.get(outs.get(0))[1];
            String consumerTag = ctx.transformTags.get(consumer);
            if (!"aggregate".equals(consumerTag) && !"reduce".equals(consumerTag))
                throw invalidArg("normalize: window " + winId
                        + " must feed an <aggregate>/<reduce> consumer, found <"
                        + consumerTag + " id=" + consumer + ">");
            List<String> ins = ctx.incoming(winId);
            if (ins.size() != 1)
                throw invalidArg("normalize: window " + winId
                        + " must have exactly one input, found " + ins.size());
            // WindowSpec 内联绑定到消费者（audit 2026-12-30, flow finding 3：两个
            // <window> 各自合法（恰一入边/恰一 aggregate 消费者），但指向同一
            // aggregate 时 put 的 last-wins 曾静默以第二个窗口语义覆盖第一个——
            // Path A 对双上游 aggregate 是 typed reject，IR 面必须同样响亮）
            io.nop.stream.core.model.graph.WindowSpec inlined =
                    inlineWindow(ctx, winNode.attrText("strategyRef"), winNode);
            io.nop.stream.core.model.graph.WindowSpec prior =
                    ctx.virtualWindowSpecs.putIfAbsent(consumer, inlined);
            if (prior != null) {
                throw invalidArg("normalize: aggregate/reduce consumer " + consumer
                        + " is fed by two <window> declarations (" + prior.getType()
                        + " and " + inlined.getType()
                        + ") — one windowed consumer must bind exactly one window spec;"
                        + " declare a single <window> or split the consumers");
            }
            // 入边改写为直连消费者（保留边 id 与其 HASH keyExpr 关联）
            String inEdgeId = ins.get(0);
            String[] inEdge = ctx.resolvedEdges.get(inEdgeId);
            ctx.resolvedEdges.put(inEdgeId, new String[]{inEdge[0], consumer});
            // 出边（win→consumer）丢弃
            ctx.resolvedEdges.remove(outs.get(0));
        }
    }

    // ==================== 构建阶段 ====================

    private static void buildStreams(NormalizeCtx ctx) {
        ctx.resolvedEdges.forEach((id, ft) -> {
            XNode e = ctx.resolvedEdgeMeta.get(id);
            if (e == null)
                e = ctx.edges.get(id);
            GraphStream s = new GraphStream();
            s.setId(id);
            s.setFromOperator(ft[0]);
            s.setToOperator(ft[1]);
            EdgePartitioning p = new EdgePartitioning();
            s.setPartitioning(p);
            // keyBy 摊平产生的合并边 = HASH + keyExpr；普通边取显式 partition 属性（缺省 FORWARD）
            String keyExpr = ctx.resolvedKeyExprs.get(id);
            if (keyExpr != null) {
                p.setType("HASH");
                p.setKeyExpr(keyExpr);
            } else {
                p.setType(e.attrText("partition", "FORWARD"));
                p.setKeyExpr(e.attrText("keyExpr"));
            }
            // WI6 canonical 契约：边级元数据在所有边（含 keyBy 摊平派生边）上
            // 完整保留——派生边继承 X→keyBy 物理边（resolvedEdgeMeta）的声明
            s.setOutputTag(e.attrText("outputTag"));
            s.setFlowControlPolicy(e.attrText("flowControlPolicy"));
            s.setQueueCapacity(attrIntOrNull(e, "queueCapacity"));
            s.setReceiveWindow(attrIntOrNull(e, "receiveWindow"));
            s.setPacketSize(attrIntOrNull(e, "packetSize"));
            // Plan 2648 (F-flow-01): explicit join side binding — the declared
            // edge side (left/right) is the join side contract; IR streams are
            // canonically id-sorted, so declaration order cannot carry it.
            String joinSide = e.attrText("side");
            if (joinSide != null) {
                String normalizedSide = joinSide.trim().toLowerCase(java.util.Locale.ROOT);
                if (!"left".equals(normalizedSide) && !"right".equals(normalizedSide)) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG)
                            .param(NopStreamErrors.ARG_DETAIL,
                                    "normalize: edge " + id + " (" + e.attrText("from") + " -> "
                                            + e.attrText("to") + ") declares side='" + joinSide
                                            + "' — only 'left'/'right' are valid join sides");
                }
                ctx.resolvedJoinSides.put(id, normalizedSide);
            }
            ctx.streams.add(s);
        });
    }

    /**
     * FDP-8（Phase 3 裁定，与路径 A 同语义）：显式 HASH+keyExpr 边指向 union/join
     * 一律 typed reject——路径 A 构建失败（ERR_STREAM_EDGE_HASH_REDUNDANT 同型错误），
     * IR 面不得静默接受（union 不携带 keyBy、join 的 key 以 joinSpec 为准，声明的
     * keyExpr 必被静默替换/丢弃）。join 的 joinSideKey 重写发生在 launch 期，不在本
     * 校验视野内。
     */
    private static void rejectHashIntoMultiInput(NormalizeCtx ctx) {
        for (GraphStream s : ctx.streams) {
            if (!"HASH".equals(s.getPartitioning().getType())
                    || s.getPartitioning().getKeyExpr() == null)
                continue;
            String toTag = ctx.transformTags.get(s.getToOperator());
            if ("union".equals(toTag) || "join".equals(toTag))
                throw invalidArg("normalize: stream " + s.getId()
                        + " declares HASH partitioning into <" + toTag + " id="
                        + s.getToOperator() + "> — a HASH edge into a multi-input node is"
                        + " redundant: union carries no keyBy and a join's keys are owned"
                        + " by its joinSpec (declared keyExpr would be silently replaced)");
        }
    }

    private static void buildOperators(NormalizeCtx ctx) {
        ctx.transforms.forEach((id, t) -> {
            String tag = ctx.transformTags.get(id);
            if ("source".equals(tag) || "sink".equals(tag) || "keyBy".equals(tag)
                    || "window".equals(tag))
                return; // source/sink 进独立数组；keyBy 已摊平；window 是虚拟构建点
            if ("sqlTransform".equals(tag))
                throw unsupported(
                        "normalize: <sqlTransform id=" + id + "> requires SQL-to-IR "
                                + "direct compilation (WI9); not silently skipped");

            GraphNode n = new GraphNode();
            n.setId(id);
            n.setKind(irKind(tag));
            n.setParallelism(attrInt(t, "parallelism", 1));
            n.setParticipant(ctx.participants.contains(id));

            Map<String, Object> params = n.getParams();
            switch (tag) {
                case "map", "flatMap", "filter", "reduce" -> {
                    params.put("source", childText(t, "source"));
                    putIfNotNull(params, "bean", t.attrText("bean"));
                }
                case "custom" -> {
                    // FDP-13: <params> on <custom> has no execution consumer (Path A
                    // AdvancedTransforms typed-rejects; Path B must not silently drop).
                    if (hasDeclaredParams(t)) {
                        throw invalidArg("normalize: <custom id=" + id
                                + "> declares <params> — <params> has no execution consumer; "
                                + "configure the custom operator bean instead");
                    }
                    // R5-AR-02: <custom> 的执行面是 customType bean；<source> 体
                    // 无执行消费者，不得入 IR（canonical form：无死数据）。
                    putIfNotNull(params, "bean", t.attrText("customType"));
                }
                case "timestampsAndWatermarks" -> {
                    putIfNotNull(params, "watermarkStrategyBean", t.attrText("watermarkStrategyBean"));
                    putIfNotNull(params, "timestampAssigner", childText(t, "timestampAssigner"));
                    putIfNotNull(params, "watermarkGenerator", childText(t, "watermarkGenerator"));
                    params.put("watermarkInterval", parseLongAttr(t, "watermarkInterval",
                            t.attrText("watermarkInterval", "200")));
                }
                case "window" -> throw new IllegalStateException(
                        "normalize: window " + id + " should have been collapsed as a virtual "
                                + "build point by collapseVirtualWindow");
                case "aggregate" -> inlineAggregate(ctx, t, params);
                case "join" -> inlineJoin(ctx, t, params);
                case "cep" -> {
                    params.put("patternRef", t.attrText("patternRef"));
                    putIfNotNull(params, "bean", t.attrText("bean"));
                }
                case "sideOutput" -> {
                    params.put("tag", t.attrText("tag"));
                    putIfNotNull(params, "condition", t.attrText("condition"));
                }
                case "process" -> putIfNotNull(params, "bean", t.attrText("bean"));
                default -> { /* union：无参数 */ }
            }

            // 虚拟 <window> 构建点的 WindowSpec 绑定到消费者节点（window 不成为节点）
            io.nop.stream.core.model.graph.WindowSpec virtual = ctx.virtualWindowSpecs.get(id);
            if (virtual != null) {
                if (n.getWindow() != null)
                    throw invalidArg("normalize: node " + id
                            + " inherits a virtual window but already carries an inline window");
                n.setWindow(virtual);
            }

            // sideInputs 注入：绑定到消费 transform
            XNode sideInputs = ctx.root.childByTag("sideInputs");
            if (sideInputs != null) {
                List<Map<String, Object>> injected = new ArrayList<>();
                for (XNode si : sideInputs.getChildren()) {
                    if (id.equals(si.attrText("to"))) {
                        if (!"true".equals(si.attrText("broadcast", "false")))
                            throw invalidArg("normalize: sideInput "
                                    + si.attrText("id") + " broadcast=false is not supported "
                                    + "(snapshot injection is broadcast-only)");
                        Map<String, Object> one = new TreeMap<>();
                        one.put("id", si.attrText("id"));
                        one.put("from", si.attrText("from"));
                        injected.add(one);
                    }
                }
                if (!injected.isEmpty()) {
                    injected.sort(Comparator.comparing(m -> (String) m.get("id")));
                    params.put("sideInputs", injected);
                }
            }

            attachBindings(ctx, n);
            ctx.operators.add(n);
        });
    }

    private static void buildSources(NormalizeCtx ctx) {
        ctx.transforms.forEach((id, t) -> {
            if (!"source".equals(ctx.transformTags.get(id)))
                return;
            GraphSourceSpec s = new GraphSourceSpec();
            s.setId(id);
            putIfNotNull(s.getParams(), "bean", t.attrText("bean"));
            // WI8 DSL v2：连接器体 <script> 与旧 <source> 同一 xpl 语义，互斥
            // （同时声明 normalize typed fail）——归一到同一 "source" 引用面
            String sourceBody = childText(t, "source");
            String scriptBody = childText(t, "script");
            if (sourceBody != null && scriptBody != null && !sourceBody.isBlank() && !scriptBody.isBlank()) {
                throw invalidArg("normalize: <source id=" + id
                        + "> declares both <source> and <script> connector bodies — "
                        + "DSL v2 renames the body to <script>; declare exactly one");
            }
            putIfNotNull(s.getParams(), "source", sourceBody != null ? sourceBody : scriptBody);
            // WI6 声明契约对齐（legacy failFastOnUnsupportedSourceConfig 等价）：
            // outputType 无 IR 消费面——声明即 typed fail，不静默忽略
            String outputType = genericTypeText(t, "outputType");
            if (outputType != null) {
                throw invalidArg("normalize: <source id=" + id
                        + "> declares outputType — it has no IR execution consumer "
                        + "(declaration would be silently dropped)");
            }
            // FDP-13 (Phase 5): <params> on <source> has no execution consumer in
            // bean/xpl form (Path A StreamModelDslBuilder.failFastOnUnsupportedSourceConfig
            // typed-rejects; Path B previously copied dead data into IR params).
            if (hasDeclaredParams(t)) {
                throw invalidArg("normalize: <source id=" + id
                        + "> declares <params> — <params> has no execution consumer; "
                        + "configure the source bean constructor/xpl body instead");
            }
            s.getParams().put("consistencyCapability",
                    t.attrText("consistencyCapability", "AT_LEAST_ONCE"));
            long rateLimitRows = parseLongAttr(t, "rateLimitRowsPerSecond",
                    t.attrText("rateLimitRowsPerSecond", "0"));
            long rateLimitBytes = parseLongAttr(t, "rateLimitBytesPerSecond",
                    t.attrText("rateLimitBytesPerSecond", "0"));
            // WI6 声明契约对齐：负 rateLimit 与 legacy builder 同为 typed fail
            if (rateLimitRows < 0 || rateLimitBytes < 0) {
                throw invalidArg("normalize: <source id=" + id
                        + "> declares a negative rateLimit (rows=" + rateLimitRows
                        + ", bytes=" + rateLimitBytes + ") — rate limits must be >= 0");
            }
            s.getParams().put("rateLimitRowsPerSecond", rateLimitRows);
            s.getParams().put("rateLimitBytesPerSecond", rateLimitBytes);
            // WI3 重开契约：空值与缺省归一一致（空串不占位），非空值原样保留。
            // FDP-1（plan 2026-12-02 post-2597 Phase 3）：param key 与消费侧统一——
            // StreamJobBuilder.sourceProvider 的 bean/connector-function 两条路径只认
            // "declaredTableId"（路径 A 同 key），写 "tableId" 会让声明静默丢失。
            String tableId = t.attrText("tableId");
            if (tableId != null && !tableId.isEmpty())
                putIfNotNull(s.getParams(), "declaredTableId", tableId);
            s.getParams().put("maxParallelism", endpointMaxParallelism(id, t));
            s.setParallelism(attrInt(t, "parallelism", 1));
            s.setShardable(false); // DSL v1 无 shardable 声明（WI5 引入）
            s.setOutputs(ctx.outgoing(id));
            ctx.sources.add(s);
        });
    }

    private static void buildSinks(NormalizeCtx ctx) {
        ctx.transforms.forEach((id, t) -> {
            if (!"sink".equals(ctx.transformTags.get(id)))
                return;
            GraphSinkSpec s = new GraphSinkSpec();
            s.setId(id);
            putIfNotNull(s.getParams(), "bean", t.attrText("bean"));
            putIfNotNull(s.getParams(), "source", childText(t, "source"));
            // WI6 声明契约对齐（legacy failFastOnUnsupportedSinkConfig 等价）：
            // inputType 无 IR 消费面——声明即 typed fail，不静默忽略
            String inputType = genericTypeText(t, "inputType");
            if (inputType != null) {
                throw invalidArg("normalize: <sink id=" + id
                        + "> declares inputType — it has no IR execution consumer "
                        + "(declaration would be silently dropped)");
            }
            // FDP-13 (Phase 5): <params> on <sink> has no execution consumer in
            // bean/xpl form (Path A StreamModelDslBuilder.failFastOnUnsupportedSinkConfig
            // typed-rejects; Path B previously copied dead data into IR params).
            if (hasDeclaredParams(t)) {
                throw invalidArg("normalize: <sink id=" + id
                        + "> declares <params> — <params> has no execution consumer; "
                        + "configure the sink bean constructor/xpl body instead");
            }
            String capability = t.attrText("consistencyCapability", "AT_LEAST_ONCE");
            s.getParams().put("consistencyCapability", capability);
            s.getParams().put("maxParallelism", endpointMaxParallelism(id, t));
            s.setParallelism(attrInt(t, "parallelism", 1));
            s.setParticipant(ctx.participants.contains(id));
            s.setCommitProtocol(commitProtocol(capability));
            List<String> in = ctx.incoming(id);
            if (in.size() != 1)
                throw invalidArg("normalize: sink " + id
                        + " must have exactly one incoming edge, got " + in.size());
            // Audit 2026-12-30 (flow finding 5): a tag edge into a sink used to pass
            // normalize and silently deliver ONLY tag-matched records to the sink (the
            // compiler stamps outputTagId on the JobEdge) — the main stream never
            // reached it. Path A typed-rejects tag edges into sinks; the IR face must
            // answer the same. Sink-side side-output consumption belongs to the Java
            // API getSideOutput(tag) view.
            XNode inEdgeMeta = ctx.resolvedEdgeMeta.get(in.get(0));
            if (inEdgeMeta != null && inEdgeMeta.attrText("outputTag") != null) {
                throw invalidArg("normalize: sink " + id
                        + " is fed by an outputTag edge (tag=" + inEdgeMeta.attrText("outputTag")
                        + ") — a tag channel can only feed a single-input transform"
                        + " (map/filter/flatMap/process/custom); consume side outputs in a"
                        + " sink via the Java API getSideOutput(tag) view instead");
            }
            s.setInput(in.get(0));
            ctx.sinks.add(s);
        });
    }

    private static void buildPatterns(NormalizeCtx ctx) {
        // cep 节点的 patternRef → patterns[] 一等条目
        ctx.transforms.forEach((id, t) -> {
            if (!"cep".equals(ctx.transformTags.get(id)))
                return;
            // WI8 DSL v2 多 pattern 多输出：每个 <pattern> 子声明展开为独立
            // patterns[] 条目（operatorId=cep 节点，output=as 通道）
            XNode patternChildren = t.childByTag("patterns");
            if (patternChildren != null && !patternChildren.getChildren().isEmpty()) {
                String patternRef = t.attrText("patternRef");
                if (patternRef != null && !patternRef.isEmpty())
                    throw invalidArg("normalize: cep " + id
                            + " declares both patternRef and <pattern> children — "
                            + "mutually exclusive shapes");
                for (XNode child : patternChildren.getChildren()) {
                    String name = child.attrText("name");
                    XNode patterns = ctx.root.childByTag("patterns");
                    XNode patternNode = null;
                    if (patterns != null)
                        for (XNode p : patterns.getChildren())
                            if (name.equals(p.attrText("name")))
                                patternNode = p;
                    if (patternNode == null)
                        throw invalidArg("normalize: cep " + id
                                + " references unknown pattern " + name);
                    GraphPatternSpec spec = new GraphPatternSpec();
                    spec.setId(id + "@" + name);
                    spec.setOperatorId(id);
                    spec.getSpec().put("xml", patternNode.xml());
                    spec.setOutput(child.attrText("as"));
                    // E3 R1 m5 (WI8)：子级 bean 覆盖随声明保留（IR launch 展开面消费；
                    // 缺省回退节点级 bean）
                    String childBean = child.attrText("bean");
                    if (childBean != null && !childBean.isEmpty())
                        spec.getSpec().put("bean", childBean);
                    ctx.patterns.add(spec);
                }
                return;
            }
            String patternRef = t.attrText("patternRef");
            if (patternRef == null || patternRef.isEmpty())
                throw invalidArg("normalize: cep " + id
                        + " declares neither patternRef nor <pattern> children — "
                        + "one of the two shapes is required");
            XNode patterns = ctx.root.childByTag("patterns");
            XNode patternNode = null;
            if (patterns != null)
                for (XNode p : patterns.getChildren())
                    if (patternRef.equals(p.attrText("name")))
                        patternNode = p;
            if (patternNode == null)
                throw invalidArg("normalize: cep " + id
                        + " references unknown pattern " + patternRef);
            GraphPatternSpec spec = new GraphPatternSpec();
            spec.setId(patternRef);
            spec.setOperatorId(id);
            // pattern.xdef 子树以 canonical XML 文本保留（纯数据，WI9/后续结构化展开）
            spec.getSpec().put("xml", patternNode.xml());
            List<String> outs = ctx.outgoing(id);
            if (!outs.isEmpty())
                spec.setOutput(outs.get(0));
            ctx.patterns.add(spec);
        });
    }

    private static void buildLifecycle(NormalizeCtx ctx) {
        for (String tag : List.of("onStart", "onEnd", "onError")) {
            XNode n = ctx.root.childByTag(tag);
            if (n != null)
                ctx.lifecycle.put(tag, n.text());
        }
    }

    // ==================== 注册表内联 ====================

    /**
     * strategyRef 解引 + 子元素覆盖 → 全量 WindowSpec（无引用、无缺省语义隐藏）。
     * 保留注册表声明值（duration/slide/maxDelay 等为字符串——duration 语法的
     * canonical 形态即声明文本本身）。
     */
    private static WindowSpec inlineWindow(NormalizeCtx ctx, String strategyRef, XNode windowNode) {
        XNode strategies = ctx.root.childByTag("windowingStrategies");
        XNode strategy = null;
        if (strategies != null)
            for (XNode s : strategies.getChildren())
                if (strategyRef.equals(s.attrText("strategyId")))
                    strategy = s;
        if (strategy == null)
            throw invalidArg("normalize: window " + windowNode.attrText("id")
                    + " references unknown strategy " + strategyRef);

        WindowSpec w = new WindowSpec();
        w.setType(strategy.attrText("windowFnId"));
        putIfNotNull(w.getConfig(), "duration", strategy.attrText("duration"));
        putIfNotNull(w.getConfig(), "slide", strategy.attrText("slide"));
        putIfNotNull(w.getConfig(), "maxDelay", strategy.attrText("maxDelay"));
        putIfNotNull(w.getConfig(), "triggerId", strategy.attrText("triggerId"));
        putIfNotNull(w.getConfig(), "evictorId", strategy.attrText("evictorId"));
        putIfNotNull(w.getConfig(), "earlyResultsPeriod", strategy.attrText("earlyResultsPeriod"));
        w.setAllowedLatenessMs(parseLongAttr(strategy, "allowedLateness",
                strategy.attrText("allowedLateness", "0")));
        w.setEmit(strategy.attrText("emit", "CLOSE"));
        w.getConfig().put("accumulationMode", strategy.attrText("accumulationMode", "DISCARDING"));

        // 子元素覆盖（声明值优先级高于注册表）
        putIfNotNull(w.getConfig(), "triggerId", childText(windowNode, "triggerId"));
        putIfNotNull(w.getConfig(), "evictorId", childText(windowNode, "evictorId"));
        putIfNotNull(w.getConfig(), "earlyResultsPeriod", childText(windowNode, "earlyResultsPeriod"));
        XNode latenessOverride = windowNode.childByTag("allowedLateness");
        if (latenessOverride != null)
            w.setAllowedLatenessMs(parseLongAttr(windowNode, "allowedLateness",
                    latenessOverride.text()));

        // lateData 侧输出通道：进 config（有声明才存在）
        putIfNotNull(w.getConfig(), "lateData", windowNode.attrText("lateData"));
        return w;
    }

    private static void inlineAggregate(NormalizeCtx ctx, XNode t, Map<String, Object> params) {
        String aggregatorRef = t.attrText("aggregatorRef");
        if (aggregatorRef != null && !aggregatorRef.isEmpty()) {
            XNode aggregators = ctx.root.childByTag("aggregators");
            XNode agg = null;
            if (aggregators != null)
                for (XNode a : aggregators.getChildren())
                    if (aggregatorRef.equals(a.attrText("aggregatorId")))
                        agg = a;
            if (agg == null)
                throw invalidArg("normalize: aggregate " + t.attrText("id")
                        + " references unknown aggregator " + aggregatorRef);
            putIfNotNull(params, "fnId", agg.attrText("fnId"));
            putIfNotNull(params, "expr", agg.attrText("expr"));
            putIfNotNull(params, "schemaId", agg.attrText("schemaId"));
        }
        // bean 与 aggregatorRef 恰一约束由 builder/normalize 后置校验；bean 声明保留
        putIfNotNull(params, "bean", t.attrText("bean"));
    }

    private static void inlineJoin(NormalizeCtx ctx, XNode t, Map<String, Object> params) {
        String joinRef = t.attrText("joinRef");
        XNode joins = ctx.root.childByTag("joins");
        XNode join = null;
        if (joins != null)
            for (XNode j : joins.getChildren())
                if (joinRef.equals(j.attrText("joinId")))
                    join = j;
        if (join == null)
            throw invalidArg("normalize: join " + t.attrText("id")
                    + " references unknown joinSpec " + joinRef);
        // FDP-5（Phase 3 裁定）：join 声明校验对齐路径 A validateJoinDeclarations——
        // joinType 必填、key 非空 + arity 相等、window join 仅 INNER/LEFT、timeout 须
        // 携带 window、对称/非对称 timeout 互斥、timeout 时长格式 typed 解析。缺省
        // joinType 不得静默 INNER，key 缺省不得静默按整记录当 key。
        String joinType = join.attrText("joinType");
        if (joinType == null || joinType.isEmpty())
            throw invalidArg("normalize: join spec '" + joinRef
                    + "' must declare joinType (INNER/LEFT/RIGHT/FULL)");
        int leftKeys = countKeyExprs(join.attrText("leftKeyExprs"));
        int rightKeys = countKeyExprs(join.attrText("rightKeyExprs"));
        if (leftKeys == 0 || rightKeys == 0)
            throw invalidArg("normalize: join spec '" + joinRef
                    + "' requires non-empty leftKeyExprs and rightKeyExprs (equi-join)");
        if (leftKeys != rightKeys)
            throw invalidArg("normalize: join spec '" + joinRef
                    + "' key count mismatch: leftKeyExprs has " + leftKeys
                    + ", rightKeyExprs has " + rightKeys
                    + " (equi-join requires equal arity)");
        String wsRef = join.attrText("windowStrategyRef");
        boolean windowed = wsRef != null && !wsRef.isEmpty();
        if (windowed && !"INNER".equals(joinType) && !"LEFT".equals(joinType))
            throw invalidArg("normalize: window join '" + joinRef
                    + "' supports joinType INNER/LEFT only; " + joinType
                    + " window completion is a WI13 evaluation item");
        boolean symmetric = join.attrText("timeout") != null;
        boolean asymmetric = join.attrText("leftTimeout") != null
                || join.attrText("rightTimeout") != null;
        if (windowed && symmetric && asymmetric)
            throw invalidArg("normalize: join spec '" + joinRef
                    + "' declares timeout together with leftTimeout/rightTimeout; use the"
                    + " symmetric timeout or the per-side pair, not both");
        if (!windowed && (symmetric || asymmetric))
            throw invalidArg("normalize: join spec '" + joinRef
                    + "' declares a timeout but no windowStrategyRef; timeouts only apply"
                    + " to window joins");
        if (symmetric)
            parseJoinDuration(joinRef, "timeout", join.attrText("timeout"));
        if (join.attrText("leftTimeout") != null)
            parseJoinDuration(joinRef, "leftTimeout", join.attrText("leftTimeout"));
        if (join.attrText("rightTimeout") != null)
            parseJoinDuration(joinRef, "rightTimeout", join.attrText("rightTimeout"));
        params.put("joinType", joinType);
        putIfNotNull(params, "leftKeyExprs", join.attrText("leftKeyExprs"));
        putIfNotNull(params, "rightKeyExprs", join.attrText("rightKeyExprs"));
        // Plan 2648 (F-flow-01): the join side contract is the explicit edge side
        // declaration, NOT declaration order — IR streams are canonically id-sorted
        // and launch-face order-based dispatch silently swaps LEFT join sides when
        // id order disagrees with declaration order. Both incoming edges must
        // declare exactly one left and one right side.
        String nodeId = t.attrText("id");
        List<String> inEdges = ctx.incoming(nodeId);
        if (inEdges.size() != 2)
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(NopStreamErrors.ARG_DETAIL,
                    "normalize: join " + nodeId + " requires exactly two incoming edges, found "
                            + inEdges.size());
        String leftEdge = null;
        String rightEdge = null;
        for (String edgeId : inEdges) {
            String side = ctx.resolvedJoinSides.get(edgeId);
            if (side == null)
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(NopStreamErrors.ARG_DETAIL,
                        "normalize: join " + nodeId + " edge " + edgeId + " does not declare"
                                + " side=\"left|right\" — the join side contract is the explicit"
                                + " edge side binding (declaration order is not preserved in the"
                                + " canonically id-sorted IR)");
            if ("left".equals(side)) {
                if (leftEdge != null)
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(NopStreamErrors.ARG_DETAIL,
                            "normalize: join " + nodeId + " declares side='left' on both edges "
                                    + leftEdge + " and " + edgeId);
                leftEdge = edgeId;
            } else {
                if (rightEdge != null)
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(NopStreamErrors.ARG_DETAIL,
                            "normalize: join " + nodeId + " declares side='right' on both edges "
                                    + rightEdge + " and " + edgeId);
                rightEdge = edgeId;
            }
        }
        params.put("leftInput", leftEdge);
        params.put("rightInput", rightEdge);
        putIfNotNull(params, "timeout", join.attrText("timeout"));
        putIfNotNull(params, "leftTimeout", join.attrText("leftTimeout"));
        putIfNotNull(params, "rightTimeout", join.attrText("rightTimeout"));
        if (windowed) {
            // 窗口策略内联为 join 参数面（无引用残留）
            XNode fakeWindow = XNode.make("window");
            fakeWindow.setAttr("id", t.attrText("id"));
            WindowSpec w = inlineWindow(ctx, wsRef, fakeWindow);
            params.put("window", JsonTool.parse(JsonTool.serialize(w, false)));
        }
    }

    /** FDP-5：join 时长声明的 typed 解析（与路径 A parseDurationMillis 同语义）。 */
    private static long parseJoinDuration(String joinId, String attr, String raw) {
        try {
            return io.nop.stream.flow.builder.WindowTriggerCatalog.parseDurationMillis(raw);
        } catch (RuntimeException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG, e).param(NopStreamErrors.ARG_DETAIL,
                    "normalize: join spec '" + joinId
                    + "' attribute " + attr + "='" + raw + "' is not a valid duration");
        }
    }

    private static int countKeyExprs(String exprs) {
        if (exprs == null || exprs.trim().isEmpty())
            return 0;
        return exprs.split(",").length;
    }

    // ==================== 绑定与工具 ====================

    /** 节点 input/inputs/outputs/keying 绑定（摊平后的边是唯一事实源）。 */
    private static void attachBindings(NormalizeCtx ctx, GraphNode n) {
        List<String> in = ctx.incoming(n.getId());
        List<String> out = ctx.outgoing(n.getId());
        n.setOutputs(out);
        n.setInputs(in);
        n.setInput(in.size() == 1 ? in.get(0) : null);
        // 本节点吃 HASH+keyExpr 入边（keyBy 摊平边或显式 partition 声明）→ keying。
        // 分区与键语义是同一事实的两面（design §3.2：分区是边的属性，keyBy 不存在），
        // 因此任一 HASH+keyExpr 入边都等价于下游 keyed——两种 DSL 写法归一到同一 IR。
        for (GraphStream s : ctx.streams) {
            if (!in.contains(s.getId()))
                continue;
            if ("HASH".equals(s.getPartitioning().getType())
                    && s.getPartitioning().getKeyExpr() != null) {
                KeyingSpec k = new KeyingSpec();
                k.setKeyExpr(s.getPartitioning().getKeyExpr());
                n.setKeying(k);
                break;
            }
        }
    }

    private static String commitProtocol(String consistencyCapability) {
        // 显式声明：协议名 = 能力枚举名的 canonical 连字符形态（单一事实源——
        // 枚举即声明，不做第二张映射表）
        return consistencyCapability.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    private static boolean hasDeclaredParams(XNode t) {
        XNode params = t.childByTag("params");
        return params != null && !params.getChildren().isEmpty();
    }

    private static String childText(XNode node, String tag) {
        XNode c = node.childByTag(tag);
        return c == null ? null : c.text();
    }

    private static String genericTypeText(XNode node, String tag) {
        XNode c = node.childByTag(tag);
        return c == null ? null : c.text();
    }

    private static Integer attrIntOrNull(XNode node, String attr) {
        String v = node.attrText(attr);
        return (v == null || v.isEmpty()) ? null : parseIntAttr(node, attr, v);
    }

    // DA-F5a (plan 2026-11-29-3): numeric attribute parsing fails typed with the
    // attribute name, raw value and source location — never a bare
    // NumberFormatException without an anchor.
    private static long parseLongAttr(XNode node, String attr, String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG, e).param(NopStreamErrors.ARG_DETAIL,
                    "normalize: attribute " + attr + "='" + raw
                    + "' of <" + node.getTagName() + "> at " + node.getLocation()
                    + " is not a valid long");
        }
    }

    private static int parseIntAttr(XNode node, String attr, String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new StreamException(ERR_STREAM_INVALID_ARG, e).param(NopStreamErrors.ARG_DETAIL,
                    "normalize: attribute " + attr + "='" + raw
                    + "' of <" + node.getTagName() + "> at " + node.getLocation()
                    + " is not a valid int");
        }
    }

    /**
     * WI6 声明契约对齐（legacy failFastOnUnsupportedSourceConfig/SinkConfig 等价）：
     * source/sink 的 maxParallelism 无 IR 执行消费面——声明非默认值即 typed fail，
     * 不静默忽略。
     */
    private static int endpointMaxParallelism(String id, XNode t) {
        int maxParallelism = parseIntAttr(t, "maxParallelism", t.attrText("maxParallelism", "0"));
        if (maxParallelism > 0) {
            throw invalidArg("normalize: endpoint id=" + id
                    + " declares maxParallelism=" + maxParallelism
                    + " — endpoint maxParallelism has no IR execution consumer "
                    + "(declaration would be silently dropped)");
        }
        return maxParallelism;
    }

    private static int attrInt(XNode node, String attr, int dft) {
        return parseIntAttr(node, attr, node.attrText(attr, String.valueOf(dft)));
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value == null)
            return;
        if (value instanceof String s && s.isEmpty())
            return;
        map.put(key, value);
    }

    private static <T> List<T> sorted(List<T> list, java.util.function.Function<T, String> key) {
        List<T> out = new ArrayList<>(list);
        out.sort(Comparator.comparing(key));
        return out;
    }
}
