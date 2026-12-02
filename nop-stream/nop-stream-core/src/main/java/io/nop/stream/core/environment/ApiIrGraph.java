package io.nop.stream.core.environment;

import io.nop.stream.core.assembly.AssemblyContext;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.sink.SinkConsistencyCapability;
import io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction;
import io.nop.stream.core.common.functions.source.SourceConsistencyCapability;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.model.graph.EdgePartitioning;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphSinkSpec;
import io.nop.stream.core.model.graph.GraphSourceSpec;
import io.nop.stream.core.model.graph.GraphStream;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * WI6 S-E2 (graph-ir roadmap): the raw DataStream API's IR accumulator — the
 * execution face is IR-driven, so every API method emits its IR node/spec into
 * this graph and binds its function/operator object under the node id (resolved
 * by the assembly layer through {@link AssemblyContext.FunctionResolver}).
 *
 * <p>Node ids mirror the legacy stable identity scheme (operator name +
 * occurrence index) so checkpoint identities remain deterministic for identical
 * user code. The legacy Transformation objects remain as client-side validation
 * metadata only — they never reach the execution compile chain.
 */
public final class ApiIrGraph {

    private final GraphIR ir = new GraphIR();

    /** node/ref id → function/operator object (assembly resolves through here). */
    private final Map<String, Object> functions = new LinkedHashMap<>();

    /** WI4：已占用节点/引用 id 集——血缘派生的唯一性判据（canonical 身份来源）。 */
    private final java.util.Set<String> usedIds = new java.util.LinkedHashSet<>();

    private final Set<StreamRequirement_> requirements = new LinkedHashSet<>();

    private final List<SourceConsistencyCapability> sourceCapabilities = new ArrayList<>();
    private final List<SinkConsistencyCapability> sinkCapabilities = new ArrayList<>();

    /** WI21 gate A equivalent: a registered sink implements TwoPhaseCommitSinkFunction. */
    private boolean twoPhaseSink;

    /**
     * WI6 S-E2: explicit edge partitioners for HASH edges emitted by the raw API —
     * the keyBy KeySelectorPartitioner freezes the keyed maxParallelism at graph
     * time (AR-01), so the compiler must route with THIS partitioner instance, not
     * a default-parallelism re-derivation.
     */
    private final Map<String, io.nop.commons.partition.IPartitioner<?>> edgePartitioners =
            new LinkedHashMap<>();

    public void registerEdgePartitioner(String streamId,
                                        io.nop.commons.partition.IPartitioner<?> partitioner) {
        edgePartitioners.put(streamId, partitioner);
    }

    public Map<String, io.nop.commons.partition.IPartitioner<?>> edgePartitioners() {
        return edgePartitioners;
    }

    public ApiIrGraph() {
        ir.setOperators(new ArrayList<>());
        ir.setStreams(new ArrayList<>());
        ir.setSources(new ArrayList<>());
        ir.setSinks(new ArrayList<>());
        ir.setStates(new ArrayList<>());
        ir.setPatterns(new ArrayList<>());
    }

    enum StreamRequirement_ {
        TWO_PHASE_COMMIT_SINK
    }

    /**
     * WI4 重开契约：稳定调用路径身份——operator id 由「operator 基名 + 上游节点 id
     * 血缘」确定性派生，插入无关节点不改变既有节点/边身份（出现次数不再是 canonical
     * 身份来源）。冲突消解：base 未占用 → base；否则 base + "-" + lineage；
     * 同血缘同基名（同父重复算子，如一行双 sink）追加 #n（形状确定性，与调用序无关
     * ——同父同基名的算子集合在固定图形状下 id 集合稳定）。
     *
     * <p>无血缘入口（source 根节点）使用 {@link #nextId(String)}。
     */
    public String nextId(String base, String lineage) {
        String clean = base == null || base.isEmpty() ? "op" : base;
        // WI4 重开契约：非根算子 id 一律 = base + "-" + lineage——id 完全由
        // (基名, 上游节点 id) 决定，与声明序无关；同 (base,lineage) 重复（同父
        // 同基名的病态形状）追加 #n。
        String candidate;
        if (lineage == null || lineage.isEmpty()) {
            candidate = clean;
            int n = 1;
            while (usedIds.contains(candidate)) {
                candidate = clean + "#1-" + n++;
            }
        } else {
            candidate = clean + "-" + lineage;
            int n = 1;
            while (usedIds.contains(candidate)) {
                candidate = clean + "-" + lineage + "#" + n++;
            }
        }
        usedIds.add(candidate);
        return candidate;
    }

    /**
     * source 根节点身份：无血缘。同名 source 冲突按声明序追加 #n——<b>身份插入无关性
     * 契约只覆盖血缘承载节点（operator/sink）与不同名 source</b>：根节点没有上游
     * 血缘可派生，同名双 source 在图形状上本质位置歧义（E3 R1 Major-1 裁定：
     * id 集合形状确定，个体映射跟随声明序，属文档化的既有限制——DSL 入口的
     * source 名由声明 id 派生，正常形状下名字互异，不触发该歧义）。
     */
    public String nextId(String base) {
        String clean = base == null || base.isEmpty() ? "op" : base;
        String candidate = clean;
        int n = 1;
        while (usedIds.contains(candidate)) {
            candidate = clean + "#" + n++;
        }
        usedIds.add(candidate);
        return candidate;
    }

    public void bind(String ref, Object fn) {
        functions.put(ref, fn);
    }

    Object resolve(String ref) {
        return functions.get(ref);
    }

    /**
     * Resolving AssemblyContext over the bound function objects: every binding is
     * ALSO registered under its node id in the AssemblyContext's pre-resolved
     * registry (the face StreamJobBuilder's pre-resolved-first resolution queries).
     */
    public AssemblyContext assemblyContext() {
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            Object fn = functions.get(ref);
            if (fn == null) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "no function object bound for reference '" + ref
                                + "' (expected " + expectedType.getName() + ")");
            }
            if (!expectedType.isInstance(fn)) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "object bound for '" + ref + "' is " + fn.getClass().getName()
                                + ", not " + expectedType.getName());
            }
            return fn;
        });
        functions.forEach(ctx::functionById);
        ctx.twoPhaseSink(twoPhaseSink);
        return ctx;
    }

    public GraphIR ir() {
        return ir;
    }

    /** Look up an emitted node by id (null when absent). */
    public GraphNode node(String id) {
        for (GraphNode n : ir.getOperators()) {
            if (n.getId().equals(id)) {
                return n;
            }
        }
        return null;
    }

    /** Keep the IR node's (operator or source) parallelism in sync with a deferred setParallelism call. */
    public void setNodeParallelism(String id, int parallelism) {
        GraphNode n = node(id);
        if (n != null) {
            n.setParallelism(parallelism);
            return;
        }
        if (ir.getSources() != null) {
            for (GraphSourceSpec s : ir.getSources()) {
                if (id.equals(s.getId())) {
                    s.setParallelism(parallelism);
                    return;
                }
            }
        }
    }

    // ==================== node emission ====================

    /** Operator node (kind per the caller; params.bean = the bound ref). */
    public GraphNode addOperator(String id, String kind, int parallelism,
                                 String upstreamNodeId, EdgePartitioning partitioning) {
        GraphNode n = new GraphNode();
        n.setId(id);
        n.setKind(kind);
        n.setParallelism(parallelism);
        n.setOutputs(new ArrayList<>());
        n.setInputs(new ArrayList<>());
        n.setInput(upstreamNodeId != null ? upstreamNodeId : null);
        if (upstreamNodeId != null) {
            n.getInputs().add(upstreamNodeId);
        }
        if (upstreamNodeId != null) {
            n.getParams().put("bean", id);
            addStream(id + "-in", upstreamNodeId, id, partitioning);
        }
        ir.getOperators().add(n);
        return n;
    }

    /** Union node: multiple incoming streams (one edge per input). */
    public GraphNode addUnion(String id, int parallelism, List<String> upstreamIds) {
        GraphNode n = new GraphNode();
        n.setId(id);
        n.setKind("union");
        n.setParallelism(parallelism);
        n.setOutputs(new ArrayList<>());
        n.setInputs(new ArrayList<>(upstreamIds));
        n.setInput(upstreamIds.size() == 1 ? upstreamIds.get(0) : null);
        int i = 0;
        for (String up : upstreamIds) {
            addStream(id + "-in" + (upstreamIds.size() == 1 ? "" : ("-" + i)), up, id, null);
            i++;
        }
        ir.getOperators().add(n);
        return n;
    }

    public GraphStream addStream(String id, String from, String to, EdgePartitioning partitioning) {
        GraphStream s = new GraphStream();
        s.setId(id);
        s.setFromOperator(from);
        s.setToOperator(to);
        if (partitioning != null) {
            s.setPartitioning(partitioning);
        } else {
            EdgePartitioning p = new EdgePartitioning();
            p.setType("FORWARD");
            s.setPartitioning(p);
        }
        ir.getStreams().add(s);
        return s;
    }

    public GraphSourceSpec addSource(String id, Object function, int parallelism) {
        GraphSourceSpec s = new GraphSourceSpec();
        s.setId(id);
        s.setParallelism(parallelism);
        s.getParams().put("bean", id);
        // WI3 重开契约：declared capability derives from the ACTUAL source function
        // (no hardcoded AT_LEAST_ONCE); non-SourceFunction objects keep the
        // conservative declared default (their real capability is enforced by the
        // setup-time double check, WI6).
        String declaredSourceCapability = "AT_LEAST_ONCE";
        if (function instanceof SourceFunction) {
            declaredSourceCapability = ((SourceFunction<?>) function)
                    .getSourceConsistency().name();
            sourceCapabilities.add(((SourceFunction<?>) function).getSourceConsistency());
        }
        s.getParams().put("consistencyCapability", declaredSourceCapability);
        ir.getSources().add(s);
        bind(id, function);
        return s;
    }

    public GraphSinkSpec addSink(String id, Object sinkFunction, int parallelism) {
        GraphSinkSpec s = new GraphSinkSpec();
        s.setId(id);
        s.setParallelism(parallelism);
        s.getParams().put("bean", id);
        // WI3 重开契约：commitProtocol derives from the ACTUAL sink capability (no
        // hardcoded "none"); canonical hyphen mapping identical to normalize.
        String commitProtocol = "none";
        if (sinkFunction instanceof SinkFunction) {
            SinkConsistencyCapability capability =
                    ((SinkFunction<?>) sinkFunction).getSinkConsistency();
            sinkCapabilities.add(capability);
            commitProtocol = capability.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }
        s.setCommitProtocol(commitProtocol);
        ir.getSinks().add(s);
        bind(id, sinkFunction);
        if (sinkFunction instanceof TwoPhaseCommitSinkFunction) {
            twoPhaseSink = true;
            ir.getRequirements().add(io.nop.stream.core.model.graph.GraphRequirement.TWO_PHASE_COMMIT_SINK);
        }
        return s;
    }

    boolean hasTwoPhaseSink() {
        return twoPhaseSink;
    }

    List<SourceConsistencyCapability> sourceCapabilities() {
        return sourceCapabilities;
    }

    List<SinkConsistencyCapability> sinkCapabilities() {
        return sinkCapabilities;
    }

    boolean requires(StreamRequirement_ requirement) {
        // WI3: the canonical requirements list is the single truth source
        for (io.nop.stream.core.model.graph.GraphRequirement r : ir.getRequirements()) {
            if (r.name().equals(requirement.name())) {
                return true;
            }
        }
        return false;
    }
}
