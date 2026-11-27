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

    private final Map<String, Integer> nameCounts = new LinkedHashMap<>();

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

    /** Stable node/ref id: operator name + occurrence index (WI4 identity scheme). */
    public String nextId(String base) {
        String clean = base == null || base.isEmpty() ? "op" : base;
        int occurrence = nameCounts.merge(clean, 1, Integer::sum) - 1;
        return occurrence == 0 ? clean : clean + "#" + occurrence;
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

    /** Keep the IR node's parallelism in sync with a deferred setParallelism call. */
    public void setNodeParallelism(String id, int parallelism) {
        GraphNode n = node(id);
        if (n != null) {
            n.setParallelism(parallelism);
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
        s.getParams().put("consistencyCapability", "AT_LEAST_ONCE");
        ir.getSources().add(s);
        bind(id, function);
        if (function instanceof SourceFunction) {
            sourceCapabilities.add(((SourceFunction<?>) function).getSourceConsistency());
        }
        return s;
    }

    public GraphSinkSpec addSink(String id, Object sinkFunction, int parallelism) {
        GraphSinkSpec s = new GraphSinkSpec();
        s.setId(id);
        s.setParallelism(parallelism);
        s.getParams().put("bean", id);
        s.setCommitProtocol("none");
        ir.getSinks().add(s);
        bind(id, sinkFunction);
        if (sinkFunction instanceof SinkFunction) {
            sinkCapabilities.add(((SinkFunction<?>) sinkFunction).getSinkConsistency());
        }
        if (sinkFunction instanceof TwoPhaseCommitSinkFunction) {
            twoPhaseSink = true;
            requirements.add(StreamRequirement_.TWO_PHASE_COMMIT_SINK);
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
        return requirements.contains(requirement);
    }
}
