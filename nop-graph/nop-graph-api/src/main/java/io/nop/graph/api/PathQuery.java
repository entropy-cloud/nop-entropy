package io.nop.graph.api;

import java.util.function.Predicate;

/**
 * 路径表达式查询配置。
 *
 * 这是一个纯配置类型，不包含执行逻辑。
 * 执行由 nop-graph-core 的 PathQueryExecutor 完成。
 */
public class PathQuery {
    private String edgeType;
    private int minHops = 1;
    private int maxHops = 3;
    private Predicate<String> nodeFilter;

    /**
     * maxHops 上限（F-format-misc-04）：无上限的跳数放大遍历成本，封顶防稠密图 CPU 热点。
     */
    public static final int MAX_HOPS_LIMIT = 16;

    public String getEdgeType() {
        return edgeType;
    }

    public PathQuery setEdgeType(String edgeType) {
        this.edgeType = edgeType;
        return this;
    }

    public int getMinHops() {
        return minHops;
    }

    public PathQuery setMinHops(int minHops) {
        if (minHops < 1)
            throw new IllegalArgumentException("minHops must be positive: " + minHops);
        this.minHops = minHops;
        return this;
    }

    public int getMaxHops() {
        return maxHops;
    }

    public PathQuery setMaxHops(int maxHops) {
        if (maxHops < 1 || maxHops > MAX_HOPS_LIMIT)
            throw new IllegalArgumentException(
                    "maxHops must be in [1, " + MAX_HOPS_LIMIT + "]: " + maxHops);
        this.maxHops = maxHops;
        return this;
    }

    public Predicate<String> getNodeFilter() {
        return nodeFilter;
    }

    public PathQuery setNodeFilter(Predicate<String> nodeFilter) {
        this.nodeFilter = nodeFilter;
        return this;
    }

    public static PathQuery create() {
        return new PathQuery();
    }
}
