package io.nop.graph.impl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.graph.api.Edge;
import io.nop.graph.api.IGraph;

/**
 * 内存图实现。内部使用 HashMap 存储出边和入边。
 *
 * 这是结构级线程安全的实现：结构操作（增删点边/快照读）线程安全；返回列表中的
 * Edge 元素为共享实例（防御拷贝仅拷贝列表），Edge 字段（含 attrs）的跨线程可见性
 * 由 {@link Edge} 自身契约保证（attrs 为 volatile，见 nop-graph-api Edge javadoc
 * 可见性契约）——本类的 synchronized 不覆盖 Edge 字段级读写。
 */
public class InMemoryGraph implements IGraph {

    private final Map<String, List<Edge>> outEdges = new HashMap<>();
    private final Map<String, List<Edge>> inEdges = new HashMap<>();
    private final Set<String> nodes = new LinkedHashSet<>();
    private final Set<Edge> allEdges = new LinkedHashSet<>();

    public synchronized void addNode(String nodeId) {
        nodes.add(nodeId);
    }

    public synchronized void addEdge(String sourceId, String targetId) {
        addEdge(sourceId, targetId, 1.0, null);
    }

    public synchronized void addEdge(String sourceId, String targetId, double weight, String type) {
        addEdge(new Edge(sourceId, targetId, weight, type));
    }

    /**
     * WI8/plan 2617 F2：直接添加含 attrs（provenance）的边
     */
    public synchronized void addEdge(Edge edge) {
        nodes.add(edge.getSourceId());
        nodes.add(edge.getTargetId());
        outEdges.computeIfAbsent(edge.getSourceId(), k -> new ArrayList<>()).add(edge);
        inEdges.computeIfAbsent(edge.getTargetId(), k -> new ArrayList<>()).add(edge);
        allEdges.add(edge);
    }

    @Override
    public synchronized List<Edge> getOutEdges(String nodeId) {
        List<Edge> edges = outEdges.get(nodeId);
        return edges != null ? new ArrayList<>(edges) : Collections.emptyList();
    }

    @Override
    public synchronized List<Edge> getInEdges(String nodeId) {
        List<Edge> edges = inEdges.get(nodeId);
        return edges != null ? new ArrayList<>(edges) : Collections.emptyList();
    }

    public synchronized Set<String> nodeSet() {
        return new LinkedHashSet<>(nodes);
    }

    public synchronized Set<Edge> edgeSet() {
        return new LinkedHashSet<>(allEdges);
    }

    public synchronized int getNodeCount() {
        return nodes.size();
    }

    public synchronized int getEdgeCount() {
        return allEdges.size();
    }
}
