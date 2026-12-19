package io.nop.code.service.graph;

import java.io.Serializable;
import java.util.List;

/**
 * 分区资源图页内的聚合节点（WI12/plan 2635 Phase 1）：节点出边/入边 + provenance 由
 * {@link ResourceDependencyEdgeDto} 承载。moduleId 为行级实际归属（null = 根路径，
 * 经合成 `(root)` 分区访问）。
 */
public class ResourceGraphNodeDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private String nodeId;
    private String moduleId;
    private List<ResourceDependencyEdgeDto> outEdges;
    private List<ResourceDependencyEdgeDto> inEdges;

    public String getNodeId() {
        return nodeId;
    }

    public void setNodeId(String nodeId) {
        this.nodeId = nodeId;
    }

    public String getModuleId() {
        return moduleId;
    }

    public void setModuleId(String moduleId) {
        this.moduleId = moduleId;
    }

    public List<ResourceDependencyEdgeDto> getOutEdges() {
        return outEdges;
    }

    public void setOutEdges(List<ResourceDependencyEdgeDto> outEdges) {
        this.outEdges = outEdges;
    }

    public List<ResourceDependencyEdgeDto> getInEdges() {
        return inEdges;
    }

    public void setInEdges(List<ResourceDependencyEdgeDto> inEdges) {
        this.inEdges = inEdges;
    }
}
