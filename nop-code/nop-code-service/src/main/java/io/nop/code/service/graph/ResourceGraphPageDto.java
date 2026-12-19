package io.nop.code.service.graph;

import java.io.Serializable;
import java.util.List;

/**
 * 按模块分区的有界资源图页（WI12/plan 2635 Phase 1）：单模块一页节点（含出/入边），
 * nextCursor 按 fromPath 序推进；null 表示分区已取完。有界出口，不复用 exportGraph
 * 截断通道（设计 §5 包络约束）。
 */
public class ResourceGraphPageDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private String moduleId;
    private List<ResourceGraphNodeDto> nodes;
    private String nextCursor;

    public String getModuleId() {
        return moduleId;
    }

    public void setModuleId(String moduleId) {
        this.moduleId = moduleId;
    }

    public List<ResourceGraphNodeDto> getNodes() {
        return nodes;
    }

    public void setNodes(List<ResourceGraphNodeDto> nodes) {
        this.nodes = nodes;
    }

    public String getNextCursor() {
        return nextCursor;
    }

    public void setNextCursor(String nextCursor) {
        this.nextCursor = nextCursor;
    }
}
