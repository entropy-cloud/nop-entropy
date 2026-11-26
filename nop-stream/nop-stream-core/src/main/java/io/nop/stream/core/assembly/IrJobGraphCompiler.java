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
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import io.nop.stream.core.jobgraph.JobEdge;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.ResultPartitionType;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphNode;
import io.nop.stream.core.model.graph.GraphSinkSpec;
import io.nop.stream.core.model.graph.GraphSourceSpec;
import io.nop.stream.core.model.graph.GraphStream;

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
            }
        }

        // ---- slice-scope guard: FORWARD-only until key selectors land (S-D)
        if (ir.getStreams() != null) {
            for (GraphStream stream : ir.getStreams()) {
                String type = stream.getPartitioning() == null ? "FORWARD"
                        : stream.getPartitioning().getType();
                if (!"FORWARD".equals(type) || (stream.getPartitioning() != null
                        && stream.getPartitioning().getKeyExpr() != null)) {
                    throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                            "stream '" + stream.getId() + "' partitioning " + type
                                    + " requires key-selector resolution on the IR compile path — "
                                    + "lands with the flow-level resolver (WI6 S-D); the job stays "
                                    + "on the legacy path until then");
                }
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
        if (ir.getOperators() != null) {
            for (GraphNode n : ir.getOperators()) {
                List<GraphStream> in = incoming.getOrDefault(n.getId(), List.of());
                if (in.size() != 1) {
                    heads.add(n.getId());
                }
            }
        }
        for (String id : sinkProviders.keySet()) {
            List<GraphStream> in = incoming.getOrDefault(id, List.of());
            if (in.size() != 1) {
                heads.add(id);
            }
        }
        heads.sort(String::compareTo);
        for (String head : heads) {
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
                group.members.add(next);
                nodeToVertex.put(next, head);
                cursor = next;
            }
            groups.add(group);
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
            JobVertex vertex = JobVertex.fromProvider(group.head, group.head,
                    group.parallelism,
                    new OperatorChainProvider(chainProviders, List.of()),
                    vertexShardable, false);
            jobGraph.addVertex(vertex);
        }

        // ---- emit edges (one per stream; dedupe per vertex pair, union keeps all)
        Map<String, Boolean> unionTargets = new HashMap<>();
        if (ir.getOperators() != null) {
            for (GraphNode n : ir.getOperators()) {
                if ("union".equals(n.getKind())) {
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
                JobEdge edge = new JobEdge(srcVertex, tgtVertex, ResultPartitionType.PIPELINED);
                jobGraph.addEdge(edge);
            }
        }
        jobGraph.setGraphIRFingerprint(
                io.nop.stream.core.model.graph.GraphIRFingerprint.of(ir));
        return jobGraph;
    }

    private OperatorProvider requireProvider(OperatorProvider p, String id) {
        if (p == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "node '" + id + "' has no assembled provider");
        }
        return p;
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
