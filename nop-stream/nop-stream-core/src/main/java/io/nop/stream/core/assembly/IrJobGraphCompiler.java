/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.JobEdge;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.ResultPartitionType;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphSinkSpec;
import io.nop.stream.core.model.graph.GraphSourceSpec;
import io.nop.stream.core.model.graph.GraphStream;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * GraphIR → JobGraph compile chain (graph-ir roadmap WI6, design §3.1/§3.8): the
 * IR-driven replacement for the Transformation-based
 * {@code StreamGraphGenerator → JobGraphGenerator} pair. Vertices are
 * {@link JobVertex#fromProvider Provider-held} — the plan carries
 * {@link OperatorChainProvider}s; no template operator instance exists anywhere on
 * this path.
 *
 * <p><strong>Chain fusion rule</strong> (fixed, documented): an operator fuses into
 * its upstream vertex when the connecting stream is FORWARD and both sides declare
 * the same parallelism; multi-input nodes (union) and any HASH/JSON-keyed stream
 * break the chain. The vertex key is the IR node id of the chain head (design §3.4:
 * identity = node id).
 *
 * <p><strong>Slice scope (WI6 S-A)</strong>: all streams must be FORWARD — a keyed
 * (HASH + keyExpr) stream fails typed until the flow-level key-selector resolution
 * lands (S-D). Source/sink specs resolve through
 * {@link StreamJobBuilder#sourceProvider}/{@link #sinkProvider} (bean ref or
 * connector catalog).
 */
public class IrJobGraphCompiler {

    private final GraphIR ir;
    private final AssemblyContext ctx;
    private final StreamJobBuilder builder;

    public IrJobGraphCompiler(GraphIR ir, AssemblyContext ctx) {
        if (ir == null) {
            throw new IllegalArgumentException("IrJobGraphCompiler: ir is null");
        }
        if (ctx == null) {
            throw new IllegalArgumentException("IrJobGraphCompiler: ctx is null");
        }
        this.ir = ir;
        this.ctx = ctx;
        this.builder = new StreamJobBuilder(ir, ctx);
        // CEP resolvers read the pattern declarations from the assembly context.
        if (ir.getPatterns() != null) {
            // WI8: multi-pattern cep nodes register their output channels so the
            // resolver can typed-fail instead of silently assuming single-pattern.
            java.util.Map<String, java.util.List<String>> channelsByOperator = new java.util.LinkedHashMap<>();
            for (io.nop.stream.core.model.graph.GraphPatternSpec spec : ir.getPatterns()) {
                Object xml = spec.getSpec().get("xml");
                if (xml != null) {
                    ctx.patternXml(spec.getId(), String.valueOf(xml));
                }
                if (spec.getOutput() != null) {
                    channelsByOperator
                            .computeIfAbsent(spec.getOperatorId(), k -> new ArrayList<>())
                            .add(spec.getOutput());
                }
            }
            for (Map.Entry<String, java.util.List<String>> en : channelsByOperator.entrySet()) {
                if (en.getValue().size() > 1) {
                    ctx.multiPatternChannels(en.getKey(), en.getValue());
                }
            }
        }
    }

    /**
     * Registers an explicit edge partitioner for a stream (WI6 join decomposition:
     * the joinSideTag rewrite binds {@code JoinSideKeySelector} on the join's
     * consuming edges without a keyExpr declaration).
     */
    public IrJobGraphCompiler registerEdgePartitioner(String streamId,
                                                      io.nop.commons.partition.IPartitioner<?> partitioner) {
        // stored in the per-compile map via a holder — the compile() method reads it
        holderPartitioners.put(streamId, partitioner);
        return this;
    }

    private final Map<String, io.nop.commons.partition.IPartitioner<?>> holderPartitioners =
            new HashMap<>();

    /** Pass-through: registers a pluggable kind resolver on the internal builder. */
    public IrJobGraphCompiler registerKindResolver(String kind, NodeKindResolver resolver) {
        builder.registerKindResolver(kind, resolver);
        return this;
    }

    public JobGraph compile(String jobName) {
        if (jobName == null || jobName.isEmpty()) {
            throw new IllegalArgumentException("IrJobGraphCompiler: jobName is required");
        }
        // ---- fail-closed: every sink spec input must resolve to a declared stream
        java.util.Set<String> streamIds = new java.util.HashSet<>();
        if (ir.getStreams() != null) {
            for (GraphStream st : ir.getStreams()) {
                streamIds.add(st.getId());
            }
        }
        if (ir.getSinks() != null) {
            for (GraphSinkSpec spec : ir.getSinks()) {
                if (spec.getInput() != null && !streamIds.contains(spec.getInput())) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "sink '" + spec.getId() + "' declares input stream '" + spec.getInput()
                                    + "' which no GraphStream declares — the sink would silently "
                                    + "never receive records (fail-closed topology guard)");
                }
                if (spec.getInput() == null) {
                    // API-face sinks carry their connectivity in the streams, not in
                    // spec.input — a sink is only disconnected when NEITHER face declares
                    // an incoming edge.
                    boolean fed = ir.getStreams() != null && ir.getStreams().stream()
                            .anyMatch(st -> spec.getId().equals(st.getToOperator()));
                    if (!fed) {
                        throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                                "sink '" + spec.getId() + "' has no incoming stream"
                                        + " (fail-closed topology guard)");
                    }
                }
            }
        }

        // ---- key-selector resolution for HASH streams (WI6 S-D): the keyExpr ref
        // resolves through the AssemblyContext to a KeySelector instance, wrapped in
        // the production KeySelectorPartitioner (routing formula = keyed-state
        // ownership formula, AR-01). The target node's chain position carries the
        // selector (chainInnerOperators' KeyExtractingOutput contract).
        // F-nop-stream-core-part1-02: selectors are keyed by STREAM id — a
        // multi-input node may declare a different keyExpr per incoming HASH stream;
        // keying by target NODE id silently let the last stream's selector win for
        // every edge. The chain-position face (nodeSelectors) is derived below with
        // an explicit ambiguity guard.
        Map<String, io.nop.stream.core.common.functions.KeySelector<?, ?>> streamSelectors = new HashMap<>();
        Map<String, io.nop.stream.core.common.functions.KeySelector<?, ?>> selectorByKeyExpr = new HashMap<>();
        Map<String, List<String>> keyExprsByTarget = new java.util.LinkedHashMap<>();
        // WI6 join: streams whose partitioner is registered explicitly (e.g. the
        // joinSideTag decomposition binds JoinSideKeySelector) bypass keyExpr resolution.
        Map<String, io.nop.commons.partition.IPartitioner<?>> edgePartitioners = new HashMap<>(holderPartitioners);
        if (ir.getStreams() != null) {
            for (GraphStream stream : ir.getStreams()) {
                String type = stream.getPartitioning() == null ? "FORWARD"
                        : stream.getPartitioning().getType();
                if ("HASH".equals(type) && stream.getPartitioning().getKeyExpr() != null) {
                    Object sel = ctx.getFunctionResolver().resolve(
                            stream.getPartitioning().getKeyExpr(),
                            io.nop.stream.core.common.functions.KeySelector.class);
                    streamSelectors.put(stream.getId(),
                            (io.nop.stream.core.common.functions.KeySelector<?, ?>) sel);
                    selectorByKeyExpr.putIfAbsent(stream.getPartitioning().getKeyExpr(),
                            (io.nop.stream.core.common.functions.KeySelector<?, ?>) sel);
                    keyExprsByTarget.computeIfAbsent(stream.getToOperator(), k -> new ArrayList<>())
                            .add(stream.getPartitioning().getKeyExpr());
                } else if ("BROADCAST".equals(type)) {
                    // WI8 optional broadcast: registered as a declared broadcast
                    // partitioner so plan inference classifies the edge (AR-3 contract)
                    edgePartitioners.put(stream.getId(),
                            new io.nop.stream.core.datastream.DataStreamImpl.BroadcastPartitioner<>());
                } else if (!"FORWARD".equals(type)) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "stream '" + stream.getId() + "' partitioning " + type
                                    + " is not supported on the IR compile path yet (WI6 S-D)");
                }
            }
        }

        // Chain-position selectors: only chain heads can carry one (a HASH input
        // always breaks the chain and starts a vertex). A target with multiple
        // DISTINCT keyExprs is ambiguous — fail typed unless every such stream
        // carries an explicitly registered edge partitioner (the join decomposition
        // binds JoinSideKeySelector per edge).
        Map<String, io.nop.stream.core.common.functions.KeySelector<?, ?>> nodeSelectors = new HashMap<>();
        for (Map.Entry<String, List<String>> en : keyExprsByTarget.entrySet()) {
            java.util.Set<String> distinct = new java.util.LinkedHashSet<>(en.getValue());
            if (distinct.size() == 1) {
                nodeSelectors.put(en.getKey(), selectorByKeyExpr.get(en.getValue().get(0)));
                continue;
            }
            boolean allRegistered = true;
            if (ir.getStreams() != null) {
                for (GraphStream st : ir.getStreams()) {
                    if (en.getKey().equals(st.getToOperator())
                            && st.getPartitioning() != null
                            && "HASH".equals(st.getPartitioning().getType())
                            && st.getPartitioning().getKeyExpr() != null
                            && !edgePartitioners.containsKey(st.getId())) {
                        allRegistered = false;
                        break;
                    }
                }
            }
            if (!allRegistered) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "node '" + en.getKey() + "' has " + distinct.size()
                                + " distinct HASH keyExpr declarations " + distinct
                                + " without explicitly registered edge partitioners — "
                                + "key-selector routing is ambiguous (fail-closed)");
            }
        }

        // ---- node assemblies (providers per transform node)
        JobAssembly assembly = builder.assemble();
        Map<String, OperatorProvider> providers = new HashMap<>();
        Map<String, Boolean> shardables = new HashMap<>();
        for (JobAssembly.NodeAssembly n : assembly.getNodes()) {
            providers.put(n.getNodeId(), n.getProvider());
            shardables.put(n.getNodeId(), n.getShardable());
        }
        Map<String, io.nop.stream.core.model.graph.GraphNode> operatorsById = new HashMap<>();
        if (ir.getOperators() != null) {
            for (io.nop.stream.core.model.graph.GraphNode n : ir.getOperators()) {
                operatorsById.put(n.getId(), n);
            }
        }
        Map<String, OperatorProvider> sourceProviders = new HashMap<>();
        if (ir.getSources() != null) {
            for (GraphSourceSpec spec : ir.getSources()) {
                sourceProviders.put(spec.getId(), builder.sourceProvider(spec));
                shardables.put(spec.getId(), spec.isShardable() ? Boolean.TRUE : null);
            }
        }
        Map<String, OperatorProvider> sinkProviders = new HashMap<>();
        if (ir.getSinks() != null) {
            for (GraphSinkSpec spec : ir.getSinks()) {
                sinkProviders.put(spec.getId(), builder.sinkProvider(spec));
            }
        }

        // ---- incoming-stream index: nodeId -> [streams feeding it]
        Map<String, List<GraphStream>> incoming = new HashMap<>();
        Map<String, Integer> nodeParallelism = new HashMap<>();
        if (ir.getStreams() != null) {
            for (GraphStream st : ir.getStreams()) {
                incoming.computeIfAbsent(st.getToOperator(), k -> new ArrayList<>()).add(st);
            }
        }
        if (ir.getOperators() != null) {
            for (GraphNode n : ir.getOperators()) {
                nodeParallelism.put(n.getId(), Math.max(1, n.getParallelism()));
            }
        }
        if (ir.getSources() != null) {
            for (GraphSourceSpec s2 : ir.getSources()) {
                nodeParallelism.put(s2.getId(), Math.max(1, s2.getParallelism()));
            }
        }
        if (ir.getSinks() != null) {
            for (GraphSinkSpec s2 : ir.getSinks()) {
                nodeParallelism.put(s2.getId(), Math.max(1, s2.getParallelism()));
            }
        }

        // ---- chain grouping: walk from each chain head downstream over
        // single-incoming FORWARD streams with equal parallelism
        Map<String, String> nodeToVertex = new HashMap<>();
        List<ChainGroup> groups = new ArrayList<>();
        List<String> heads = new ArrayList<>();
        // chain heads: sources + operators/sinks with zero or multi incoming streams
        for (String id : sourceProviders.keySet()) {
            heads.add(id);
        }
        // A node is a chain head when it has zero/multi inputs OR a HASH/BROADCAST-
        // partitioned single input (the legacy KeyByTransformation boundary always
        // starts a vertex; WI8 broadcast edges are network boundaries too).
        java.util.function.Predicate<List<GraphStream>> isHeadInput = in -> in.size() != 1
                || isNetworkPartitioning(in.get(0));
        if (ir.getOperators() != null) {
            for (GraphNode n : ir.getOperators()) {
                if (isHeadInput.test(incoming.getOrDefault(n.getId(), List.of()))) {
                    heads.add(n.getId());
                }
            }
        }
        for (String id : sinkProviders.keySet()) {
            if (isHeadInput.test(incoming.getOrDefault(id, List.of()))) {
                heads.add(id);
            }
        }
        heads.sort(String::compareTo);
        // WI6 S-E2: a node whose parallelism differs from its upstream must also
        // start its own vertex (the walk above breaks on parallelism mismatch) —
        // promote any operator/sink not consumed as a member to a head until stable.
        java.util.Set<String> headSet = new java.util.LinkedHashSet<>(heads);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String head : new java.util.ArrayList<>(headSet)) {
                if (nodeToVertex.containsKey(head)) {
                    continue;
                }
                ChainGroup group = new ChainGroup(head, nodeParallelism.getOrDefault(head, 1));
                nodeToVertex.put(head, head);
                String cursor = head;
                while (true) {
                    List<GraphStream> outs = outgoing(ir, cursor);
                    if (outs.size() != 1) {
                        break;
                    }
                    GraphStream st = outs.get(0);
                    String next = st.getToOperator();
                    if (nodeToVertex.containsKey(next)) {
                        break;
                    }
                    List<GraphStream> nextIn = incoming.getOrDefault(next, List.of());
                    if (nextIn.size() != 1 || nodeParallelism.getOrDefault(next, 1) != group.parallelism) {
                        break;
                    }
                    // legacy keyBy boundary parity: a network-partitioned input (HASH /
                    // WI8 broadcast) always starts a new vertex
                    if (isNetworkPartitioning(nextIn.get(0))) {
                        break;
                    }
                    group.members.add(next);
                    nodeToVertex.put(next, head);
                    cursor = next;
                }
                groups.add(group);
                // any newly mapped member might have left ITS downstream unmapped —
                // the outer loop re-runs until no new heads appear
                if (ir.getOperators() != null) {
                    for (GraphNode n : ir.getOperators()) {
                        if (!nodeToVertex.containsKey(n.getId())
                                && incoming.getOrDefault(n.getId(), List.of()).size() >= 1) {
                            // reached only via a broken edge (parallelism/HASH/BROADCAST) —
                            // promote as head. E3 R2 m7 更正：无条件 grew=true——已入队
                            // 的头也必须再跑一轮处理（add() 返回 false 时若不置位 grew
                            // 会提前终止，新晋头不被展开 → endpoint not mapped）。
                            headSet.add(n.getId());
                            grew = true;
                        }
                    }
                }
                if (ir.getSinks() != null) {
                    for (GraphSinkSpec spec : ir.getSinks()) {
                        if (!nodeToVertex.containsKey(spec.getId())
                                && incoming.getOrDefault(spec.getId(), List.of()).size() >= 1
                                && headSet.add(spec.getId())) {
                            grew = true;
                        }
                    }
                }
            }
        }

        // ---- emit vertices
        JobGraph jobGraph = new JobGraph(jobName);
        for (ChainGroup group : groups) {
            List<OperatorProvider> chainProviders = new ArrayList<>();
            Boolean shardable = shardables.get(group.head);
            boolean sawDeclaredFalse = Boolean.FALSE.equals(shardable);
            if (sourceProviders.containsKey(group.head)) {
                chainProviders.add(sourceProviders.get(group.head));
            } else if (sinkProviders.containsKey(group.head)) {
                chainProviders.add(sinkProviders.get(group.head));
            } else {
                OperatorProvider p = providers.get(group.head);
                requireProvider(p, group.head);
                chainProviders.add(p);
                sawDeclaredFalse |= Boolean.FALSE.equals(shardables.get(group.head));
            }
            for (String member : group.members) {
                sawDeclaredFalse |= Boolean.FALSE.equals(shardables.get(member));
                OperatorProvider memberProvider = providers.containsKey(member) ? providers.get(member)
                        : sourceProviders.containsKey(member) ? sourceProviders.get(member)
                        : sinkProviders.get(member);
                chainProviders.add(requireProvider(memberProvider, member));
            }
            Boolean vertexShardable = sawDeclaredFalse ? Boolean.FALSE : shardable;
            // WI6 S-E2: a forceNonParallel node (head or member) locks the whole
            // vertex to parallel-1 — the plan/build faces force it against overrides
            boolean vertexLocked = false;
            {
                io.nop.stream.core.model.graph.GraphNode headNode = operatorsById.get(group.head);
                if (headNode != null && headNode.isParallelismLocked()) {
                    vertexLocked = true;
                }
                for (String member : group.members) {
                    io.nop.stream.core.model.graph.GraphNode mn = operatorsById.get(member);
                    if (mn != null && mn.isParallelismLocked()) {
                        vertexLocked = true;
                    }
                }
            }
            // key selectors aligned per chain position: a node whose incoming stream
            // was HASH carries its selector at its chain position (the same contract
            // JobGraphGenerator derives from StreamNode.getKeySelector).
            List<io.nop.stream.core.common.functions.KeySelector<?, ?>> keySelectors = new ArrayList<>();
            for (int i = 0; i < chainProviders.size(); i++) {
                String nodeId = i == 0 ? group.head : group.members.get(i - 1);
                keySelectors.add(nodeSelectors.get(nodeId));
            }
            JobVertex vertex = JobVertex.fromProvider(group.head, group.head,
                    group.parallelism,
                    new OperatorChainProvider(chainProviders, keySelectors),
                    vertexShardable, vertexLocked);
            // WI6：链内 IR 节点 id（[链头, 成员...]）随顶点携带——checkpoint 面
            // （CheckpointPlanBuilder）据此把 live 算子位映射回 IR 节点做
            // participant/state 声明双向校验
            List<String> irNodeIds = new ArrayList<>(1 + group.members.size());
            irNodeIds.add(group.head);
            irNodeIds.addAll(group.members);
            vertex.setIrNodeIds(irNodeIds);
            jobGraph.addVertex(vertex);
        }

        // ---- emit edges (one per stream; dedupe per vertex pair, union keeps all)
        Map<String, Boolean> unionTargets = new HashMap<>();
        if (ir.getOperators() != null) {
            for (GraphNode n : ir.getOperators()) {
                // union semantics: any multi-input node keeps one JobEdge per declared
                // stream (dedupe would drop the second input's records)
                if ("union".equals(n.getKind())
                        || incoming.getOrDefault(n.getId(), List.of()).size() > 1) {
                    unionTargets.put(n.getId(), true);
                }
            }
        }
        Map<String, Boolean> emitted = new HashMap<>();
        if (ir.getStreams() != null) {
            for (GraphStream st : sortedStreams(ir.getStreams())) {
                String srcVertex = nodeToVertex.get(st.getFromOperator());
                String tgtVertex = nodeToVertex.get(st.getToOperator());
                if (srcVertex == null || tgtVertex == null) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "stream '" + st.getId() + "' endpoint not mapped to a vertex ("
                                    + st.getFromOperator() + " -> " + st.getToOperator() + ")");
                }
                if (srcVertex.equals(tgtVertex)) {
                    continue; // fused inside one chain — no network edge
                }
                boolean keep = Boolean.TRUE.equals(unionTargets.get(st.getToOperator()));
                String dedupeKey = srcVertex + "->" + tgtVertex;
                if (!keep && emitted.putIfAbsent(dedupeKey, true) != null) {
                    continue;
                }
                GraphStream partitioning = st;
                boolean hash = partitioning.getPartitioning() != null
                        && "HASH".equals(partitioning.getPartitioning().getType());
                boolean broadcast = partitioning.getPartitioning() != null
                        && "BROADCAST".equals(partitioning.getPartitioning().getType());
                io.nop.commons.partition.IPartitioner<?> registered =
                        edgePartitioners.get(st.getId());
                JobEdge edge;
                if (registered != null) {
                    edge = new JobEdge(srcVertex, tgtVertex, ResultPartitionType.PIPELINED_BOUNDED,
                            registered);
                } else if (broadcast) {
                    // WI8 optional broadcast: the declared partitioner carries the policy
                    // (PartitionPolicyAware) so plan inference classifies the edge as
                    // BROADCAST; the writer routes to all target subtasks.
                    edge = new JobEdge(srcVertex, tgtVertex, ResultPartitionType.PIPELINED_BOUNDED,
                            new io.nop.stream.core.datastream.DataStreamImpl.BroadcastPartitioner<>());
                } else if (hash) {
                    io.nop.stream.core.common.functions.KeySelector<?, ?> selector =
                            streamSelectors.get(st.getId());
                    if (selector == null) {
                        throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                                "stream '" + st.getId() + "' declares HASH partitioning but its "
                                        + "target has no resolved key selector");
                    }
                    int maxParallelism = 128;
                    if (ir.getOperators() != null) {
                        for (GraphNode n : ir.getOperators()) {
                            if (n.getId().equals(st.getToOperator()) && n.getKeying() != null
                                    && n.getKeying().getMaxParallelism() > 0) {
                                maxParallelism = n.getKeying().getMaxParallelism();
                            }
                        }
                    }
                    edge = new JobEdge(srcVertex, tgtVertex, ResultPartitionType.PIPELINED_BOUNDED,
                            new io.nop.stream.core.datastream.DataStreamImpl.KeySelectorPartitioner<>(
                                    selector, maxParallelism));
                } else {
                    edge = new JobEdge(srcVertex, tgtVertex, ResultPartitionType.PIPELINED);
                }
                // WI6 S-E2: tag channels — a stream declaring outputTag routes only
                // its tagged records over this edge (GraphExecutionPlan registers the
                // tag-edge consumer per outputTagId)
                if (st.getOutputTag() != null) {
                    edge.setOutputTagId(st.getOutputTag());
                }
                jobGraph.addEdge(edge);
            }
        }
        jobGraph.setGraphIRFingerprint(
                io.nop.stream.core.model.graph.GraphIRFingerprint.of(ir));
        // WI6：源 IR 随 JobGraph 携带——checkpoint 面消费 participant/commit/state
        // 声明语义（live 发现降级为双向校验）
        jobGraph.setGraphIR(ir);
        // WI6 S-E2: carry the 2PC-sink declaration for the runtime gate (provider-
        // held vertices have empty template chains, so the legacy chain scan is blind)
        jobGraph.setTwoPhaseSink(ctx.isTwoPhaseSink());
        return jobGraph;
    }

    private OperatorProvider requireProvider(OperatorProvider p, String id) {
        if (p == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + id + "' has no assembled provider");
        }
        return p;
    }

    /** HASH / BROADCAST 入边是网络分区边界（WI8：广播边同样打断链融合）。 */
    private static boolean isNetworkPartitioning(GraphStream st) {
        String type = st.getPartitioning() == null ? "FORWARD" : st.getPartitioning().getType();
        return "HASH".equals(type) || "BROADCAST".equals(type);
    }

    private List<GraphStream> outgoing(GraphIR ir, String nodeId) {
        List<GraphStream> out = new ArrayList<>();
        if (ir.getStreams() != null) {
            for (GraphStream st : sortedStreams(ir.getStreams())) {
                if (st.getFromOperator().equals(nodeId)) {
                    out.add(st);
                }
            }
        }
        return out;
    }

    private List<GraphStream> sortedStreams(List<GraphStream> streams) {
        List<GraphStream> out = new ArrayList<>(streams);
        out.sort(java.util.Comparator.comparing(GraphStream::getId));
        return out;
    }

    private static final class ChainGroup {
        final String head;
        final int parallelism;
        final List<String> members = new ArrayList<>();

        ChainGroup(String head, int parallelism) {
            this.head = head;
            this.parallelism = parallelism;
        }
    }
}
