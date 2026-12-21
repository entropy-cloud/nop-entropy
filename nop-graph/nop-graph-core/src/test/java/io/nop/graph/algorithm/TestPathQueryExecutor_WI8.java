package io.nop.graph.algorithm;

import org.junit.jupiter.api.Test;

import io.nop.graph.api.Edge;
import io.nop.graph.api.IGraph;
import io.nop.graph.api.PathQuery;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI8/plan 2617 Phase 1：三缺陷回归（D1 edgeMatches 多跳/D2 visited 语义/D3 minHops）
 * + findKShortestPaths 正确性（权重排序/条数上限/edgeType 多跳/防环/平行边去重/参数 fail-fast）。
 */
public class TestPathQueryExecutor_WI8 {

    private IGraph chainGraph() {
        // a -> b -> c -> d（无环链）
        return graphOf("a->b", "b->c", "c->d");
    }

    private IGraph graphOf(String... edges) {
        io.nop.graph.impl.InMemoryGraph g = new io.nop.graph.impl.InMemoryGraph();
        for (String e : edges) {
            String[] parts = e.split("->");
            g.addEdge(parts[0], parts[1]);
        }
        return g;
    }

    // D1: 多跳 edgeType 过滤（原实现恒以 start 为 from，2 跳即失败）
    @Test
    public void testEdgeTypeMultiHop() {
        io.nop.graph.impl.InMemoryGraph g = new io.nop.graph.impl.InMemoryGraph();
        g.addEdge("a", "b", 1.0, "CALL");
        g.addEdge("b", "c", 1.0, "CALL");
        g.addEdge("c", "x", 1.0, "OTHER");
        Set<String> r = PathQueryExecutor.execute(g, "a",
                PathQuery.create().setEdgeType("CALL").setMaxHops(3));
        assertTrue(r.contains("c"), "2 跳 CALL 边可达 c（D1 回归），实际: " + r);
        assertFalse(r.contains("x"), "OTHER 类型边应被过滤");
    }

    // D2: 被 nodeFilter 拒绝的节点不进结果集
    @Test
    public void testNodeFilterExcludesRejected() {
        Set<String> r = PathQueryExecutor.execute(chainGraph(), "a",
                PathQuery.create().setMaxHops(3).setNodeFilter(n -> !n.equals("b")));
        assertFalse(r.contains("b"), "被过滤节点不得进入结果集（D2 回归），实际: " + r);
        // M3（审计）：硬切断语义——下游 c/d 因穿越 b 被拒也不可达
        assertFalse(r.contains("c"), "硬切断：下游节点不可达，实际: " + r);
        assertFalse(r.contains("d"), "硬切断：下游节点不可达，实际: " + r);
    }

    // D3: minHops 生效
    @Test
    public void testMinHops() {
        Set<String> r = PathQueryExecutor.execute(chainGraph(), "a",
                PathQuery.create().setMinHops(2).setMaxHops(3));
        assertFalse(r.contains("b"), "1 跳节点低于 minHops 应排除（D3 回归），实际: " + r);
        assertTrue(r.contains("c"), "2 跳节点应包含");
        assertTrue(r.contains("d"), "3 跳节点应包含");
    }

    // F-format-misc-04：稠密图 + 大 maxHops 下必须线性完成（原简单路径枚举为指数爆炸）
    @Test
    public void testDenseGraphLargeMaxHopsCompletesLinearly() {
        // 12 节点完全有向图：简单路径枚举在 maxHops=11 时需物化 >10^8 条路径（OOM 级），
        // 全局 visited 剪枝后 BFS 规模 = 节点数级别
        io.nop.graph.impl.InMemoryGraph g = new io.nop.graph.impl.InMemoryGraph();
        int n = 12;
        for (int i = 0; i < n; i++)
            for (int j = 0; j < n; j++)
                if (i != j)
                    g.addEdge("n" + i, "n" + j);
        Set<String> r = PathQueryExecutor.execute(g, "n0",
                PathQuery.create().setMaxHops(PathQuery.MAX_HOPS_LIMIT));
        // 缺省 minHops=1：start 自身不入结果集，其余 11 节点均在 maxHops 内可达
        assertEquals(n - 1, r.size(), "除 start 外全图节点均在 maxHops 内可达");
    }

    // F-format-misc-04：剪枝不改变结果——环图上可达集与原语义一致
    @Test
    public void testCycleReachabilityUnchanged() {
        IGraph g = graphOf("a->b", "b->a", "b->c", "c->d");
        Set<String> r = PathQueryExecutor.execute(g, "a",
                PathQuery.create().setMinHops(1).setMaxHops(6));
        assertEquals(Set.of("b", "c", "d"), r, "环图可达集");
    }

    // F-format-misc-05：minHops/maxHops 参数 fail-fast（0/minHops 与越界 maxHops 拒绝）
    @Test
    public void testHopRangeValidation() {
        assertThrows(IllegalArgumentException.class, () -> PathQuery.create().setMinHops(0));
        assertThrows(IllegalArgumentException.class, () -> PathQuery.create().setMaxHops(0));
        assertThrows(IllegalArgumentException.class,
                () -> PathQuery.create().setMaxHops(PathQuery.MAX_HOPS_LIMIT + 1));
    }

    // k 最短路：权重排序
    @Test
    public void testKShortestWeightOrder() {
        io.nop.graph.impl.InMemoryGraph g = new io.nop.graph.impl.InMemoryGraph();
        g.addEdge("a", "b", 1.0, "CALL");
        g.addEdge("b", "d", 5.0, "CALL");
        g.addEdge("a", "c", 1.0, "CALL");
        g.addEdge("c", "d", 1.0, "CALL");
        List<PathQueryExecutor.PathResult> paths =
                PathQueryExecutor.findKShortestPaths(g, "a", "d", 2, 5);
        assertEquals(2, paths.size());
        assertEquals(2.0, paths.get(0).totalWeight(), 1e-9, "a→c→d 应为最短");
        assertEquals(6.0, paths.get(1).totalWeight(), 1e-9);
        assertEquals(List.of("a", "c", "d"), paths.get(0).nodeIds());
    }

    // k 上限 + 提前终止正确性
    @Test
    public void testKLimit() {
        // a→b→c→d 链：只有 1 条路径，k=5 也只返回 1 条
        List<PathQueryExecutor.PathResult> paths =
                PathQueryExecutor.findKShortestPaths(chainGraph(), "a", "d", 5, 5);
        assertEquals(1, paths.size());
        assertEquals(List.of("a", "b", "c", "d"), paths.get(0).nodeIds());
    }

    // 防环 + 平行边去重
    @Test
    public void testCycleAndParallelEdges() {
        io.nop.graph.impl.InMemoryGraph g = new io.nop.graph.impl.InMemoryGraph();
        g.addEdge("a", "b", 1.0, "CALL");
        g.addEdge("b", "a", 1.0, "CALL"); // 环
        g.addEdge("b", "d", 1.0, "CALL");
        g.addEdge("b", "d", 1.0, "CALL"); // 平行边
        List<PathQueryExecutor.PathResult> paths =
                PathQueryExecutor.findKShortestPaths(g, "a", "d", 5, 5);
        assertEquals(1, paths.size(), "环不产路径、平行边按节点序列去重");
        assertEquals(List.of("a", "b", "d"), paths.get(0).nodeIds());
    }

    // edgeAttrs provenance 载体
    @Test
    public void testEdgeAttrsProvenance() {
        io.nop.graph.impl.InMemoryGraph g = new io.nop.graph.impl.InMemoryGraph();
        Edge edge = new Edge("a", "b", 1.0, "BIZ_REF");
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("deltaLayer", "base");
        attrs.put("extractorId", "x1");
        edge.setAttrs(attrs);
        g.addEdge(edge);
        List<PathQueryExecutor.PathResult> paths =
                PathQueryExecutor.findKShortestPaths(g, "a", "b", 1, 3);
        assertEquals(1, paths.size());
        assertEquals("base", paths.get(0).edges().get(0).getAttrs().get("deltaLayer"));
    }

    // 参数 fail-fast + start==end 约定 + 不可达空列表
    @Test
    public void testParameterValidation() {
        IGraph g = chainGraph();
        assertThrows(IllegalArgumentException.class,
                () -> PathQueryExecutor.findKShortestPaths(g, "a", "d", 0, 5));
        assertThrows(IllegalArgumentException.class,
                () -> PathQueryExecutor.findKShortestPaths(g, "a", "d", 3, 0));
        assertEquals(1, PathQueryExecutor.findKShortestPaths(g, "a", "a", 3, 5).size());
        assertTrue(PathQueryExecutor.findKShortestPaths(g, "d", "a", 3, 5).isEmpty(),
                "不可达返回空列表");
    }
}
