package io.nop.graph.algorithm;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Predicate;

import io.nop.graph.api.Edge;
import io.nop.graph.api.IGraph;
import io.nop.graph.api.PathQuery;

/**
 * PathQuery 执行器。
 *
 * 根据 PathQuery 配置在图上做受限 BFS 遍历。
 */
public final class PathQueryExecutor {

    private PathQueryExecutor() {
    }

    /**
     * 执行路径查询。
     *
     * @param graph 图
     * @param start 起始节点 ID
     * @param query 查询配置
     * @return 匹配的节点 ID 集合
     */
    public static Set<String> execute(IGraph graph, String start, PathQuery query) {
        if (graph == null || start == null || query == null) {
            throw new IllegalArgumentException("graph, start, and query must not be null");
        }

        String edgeType = query.getEdgeType();
        Predicate<String> nodeFilter = query.getNodeFilter();
        int minHops = query.getMinHops();
        int maxHops = query.getMaxHops();

        Predicate<String> effectiveFilter = nodeFilter != null ? nodeFilter : nodeId -> true;

        // WI8/plan 2617 Phase 1（缺陷 D1+D2+D3 修复）+ F-format-misc-04/05 修订：
        // 语义不变——被过滤节点不进结果集且不可穿越（硬切断，start 自身除外）；minHops 生效。
        // 实现：全局 visited（node → 首达 hops，BFS 序即最短跳数）。因节点过滤是纯节点谓词
        // （与路径无关），更长的重复路径不产生新节点，可安全剪枝——恢复线性复杂度并消除
        // 简单路径枚举的指数爆炸与逐条路径拷贝。
        Set<String> result = new LinkedHashSet<>();
        record WalkEntry(String node, int hops) {
        }
        Deque<WalkEntry> queue = new ArrayDeque<>();
        Map<String, Integer> minHopsSeen = new HashMap<>();
        minHopsSeen.put(start, 0);
        queue.add(new WalkEntry(start, 0));
        while (!queue.isEmpty()) {
            WalkEntry cur = queue.poll();
            boolean accepted = effectiveFilter.test(cur.node());
            if (accepted) {
                if (cur.hops() >= minHops)
                    result.add(cur.node());
                if (cur.hops() >= maxHops)
                    continue;
            }
            // 被过滤节点不可穿越；start 自身不受 filter 限制
            if (!accepted && !cur.node().equals(start))
                continue;
            List<Edge> out = edgeType == null ? graph.getOutEdges(cur.node())
                    : filterEdges(graph.getOutEdges(cur.node()), edgeType);
            for (Edge edge : out) {
                String next = edge.getTargetId();
                // BFS 首达即最短跳数：后续经更长路径到达不产生新节点，剪枝
                if (minHopsSeen.putIfAbsent(next, cur.hops() + 1) != null)
                    continue;
                queue.add(new WalkEntry(next, cur.hops() + 1));
            }
        }
        return result;
    }

    private static List<Edge> filterEdges(List<Edge> edges, String edgeType) {
        List<Edge> out = new ArrayList<>();
        for (Edge edge : edges) {
            if (edgeType.equals(edge.getType()))
                out.add(edge);
        }
        return out;
    }

    /**
     * k 最短路径（WI8/plan 2617，设计 §4.4）：惰性最佳优先 + 路径局部访问
     * （全局 visited 在环图上漏路径）+ 确定性平局决胜（cumWeight → hops → 节点序列
     * 字典序）+ 按节点序列去重平行边 + 提前终止（k 条且队首权重≥第 k 优权重）。
     *
     * @param k       返回路径条数上限；&lt;=0 抛错
     * @param maxHops 跳数上限；&lt;=0 抛错
     * @return 按累计权重升序的路径（节点序列+边序列+总权重）；start==end 返回单条空路径；
     *         无可达路径返回空列表
     */
    public static List<PathResult> findKShortestPaths(IGraph graph, String start, String end, int k, int maxHops) {
        if (graph == null || start == null || end == null)
            throw new IllegalArgumentException("graph, start, end must not be null");
        if (k <= 0)
            throw new IllegalArgumentException("k must be positive: " + k);
        if (maxHops <= 0)
            throw new IllegalArgumentException("maxHops must be positive: " + maxHops);

        List<PathResult> results = new ArrayList<>();
        if (start.equals(end))
            return List.of(new PathResult(List.of(start), Collections.emptyList(), 0.0));

        // 队列项：best-first，路径局部访问防环
        record QueueItem(String node, List<String> nodes, List<Edge> edges,
                         double weight, int hops) {
        }
        PriorityQueue<QueueItem> queue = new PriorityQueue<>(Comparator
                .comparingDouble(QueueItem::weight)
                .thenComparingInt(QueueItem::hops)
                .thenComparing(q -> String.join("\u0001", q.nodes())));
        queue.add(new QueueItem(start, List.of(start), Collections.emptyList(), 0.0, 0));
        Set<String> seenNodeSeqs = new HashSet<>();
        seenNodeSeqs.add(start);

        while (!queue.isEmpty()) {
            // 提前终止：已有 k 条且队首权重 >= 第 k 优
            if (results.size() >= k) {
                double kthWeight = results.get(results.size() - 1).totalWeight();
                if (!queue.isEmpty() && queue.peek().weight() >= kthWeight)
                    break;
            }
            QueueItem cur = queue.poll();
            if (cur.hops() >= maxHops)
                continue;
            for (Edge edge : graph.getOutEdges(cur.node())) {
                String next = edge.getTargetId();
                if (cur.nodes().contains(next))
                    continue; // 路径局部访问防环
                List<String> nodes = new ArrayList<>(cur.nodes());
                nodes.add(next);
                String nodeSeqKey = String.join("\u0001", nodes);
                if (!seenNodeSeqs.add(nodeSeqKey))
                    continue; // 平行边按节点序列去重
                List<Edge> edges = new ArrayList<>(cur.edges());
                edges.add(edge);
                double weight = cur.weight() + edge.getWeight();
                QueueItem item = new QueueItem(next, nodes, edges, weight, cur.hops() + 1);
                if (next.equals(end)) {
                    results.add(new PathResult(nodes, edges, weight));
                    if (results.size() >= k)
                        continue;
                } else if (queue.size() < 100_000) {
                    queue.add(item);
                }
            }
            results.sort(Comparator.comparingDouble(PathResult::totalWeight)
                    .thenComparing(r -> String.join("\u0001", r.nodeIds())));
            if (results.size() > k)
                results.subList(k, results.size()).clear();
        }
        results.sort(Comparator.comparingDouble(PathResult::totalWeight)
                .thenComparing(r -> String.join("\u0001", r.nodeIds())));
        if (results.size() > k)
            results.subList(k, results.size()).clear();
        return results;
    }

    /**
     * 一条路径：节点序列 + 边序列（Edge.attrs 即每跳 provenance 载体）+ 总权重
     */
    public static final class PathResult {
        private final List<String> nodeIds;
        private final List<Edge> edges;
        private final double totalWeight;

        public PathResult(List<String> nodeIds, List<Edge> edges, double totalWeight) {
            this.nodeIds = List.copyOf(nodeIds);
            this.edges = List.copyOf(edges);
            this.totalWeight = totalWeight;
        }

        public List<String> nodeIds() {
            return nodeIds;
        }

        public List<Edge> edges() {
            return edges;
        }

        public double totalWeight() {
            return totalWeight;
        }
    }

}
