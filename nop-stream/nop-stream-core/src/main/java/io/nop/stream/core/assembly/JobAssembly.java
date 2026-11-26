/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.assembly;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.nop.stream.core.model.graph.GraphNode;

/**
 * The output of {@link StreamJobBuilder}: the Provider wiring graph (graph-ir design
 * §3.5). One {@link NodeAssembly} per IR operator node; instantiation happens later,
 * per subtask, via {@link OperatorProvider#setup(SubtaskCtx)} — the assembly itself
 * holds no live operator.
 */
public class JobAssembly {

    /** Per-node assembly: provider + declarative shardability. */
    public static final class NodeAssembly {
        private final GraphNode node;
        private final OperatorProvider provider;
        private final Boolean shardable;

        NodeAssembly(GraphNode node, OperatorProvider provider, Boolean shardable) {
            this.node = node;
            this.provider = provider;
            this.shardable = shardable;
        }

        public GraphNode getNode() {
            return node;
        }

        public String getNodeId() {
            return node.getId();
        }

        public OperatorProvider getProvider() {
            return provider;
        }

        /**
         * The declarative shardability of the node (null = no declaration):
         * {@code FALSE} forbids parallelism > 1; {@code TRUE} declares per-subtask
         * sharding semantics; setup-time mismatch with the actual function
         * capability fails closed inside the provider contract.
         */
        public Boolean getShardable() {
            return shardable;
        }
    }

    private final Map<String, NodeAssembly> nodes = new LinkedHashMap<>();
    private final List<String> assemblyOrder = new ArrayList<>();

    void add(NodeAssembly assembly) {
        nodes.put(assembly.getNodeId(), assembly);
        assemblyOrder.add(assembly.getNodeId());
    }

    public NodeAssembly node(String nodeId) {
        return nodes.get(nodeId);
    }

    /** Node assemblies in IR canonical order (sorted by node id). */
    public List<NodeAssembly> getNodes() {
        return Collections.unmodifiableList(assemblyOrder.stream().map(nodes::get)
                .collect(java.util.stream.Collectors.toList()));
    }
}
