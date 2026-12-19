package io.nop.code.service.graph;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * 全链路路径查询结果（WI8/plan 2617，设计 §4.4）：节点序列 + 每跳 provenance
 */
public class TracePathDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private List<String> nodeIds;
    private List<Map<String, Object>> hops;
    private Double totalWeight;

    public List<String> getNodeIds() {
        return nodeIds;
    }

    public void setNodeIds(List<String> nodeIds) {
        this.nodeIds = nodeIds;
    }

    public List<Map<String, Object>> getHops() {
        return hops;
    }

    public void setHops(List<Map<String, Object>> hops) {
        this.hops = hops;
    }

    public Double getTotalWeight() {
        return totalWeight;
    }

    public void setTotalWeight(Double totalWeight) {
        this.totalWeight = totalWeight;
    }
}
