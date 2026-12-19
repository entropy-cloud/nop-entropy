package io.nop.code.service.graph;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * 节点全息卡数据（WI13/plan 2637 Phase 1）：相邻边（正/反向，有界）+ 该 filePath
 * 下的模型符号树（XDSL_META 的 FIELD 子节点 / ORM_ENTITY 的 ORM_FIELD 等）。
 * symbols 直查 NopCodeSymbol 实体（store 仅 persist 无查询 API，plan 2637 审查裁定 ①）。
 */
public class ResourceNodeDetailDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private String path;
    private List<ResourceDependencyEdgeDto> outEdges;
    private List<ResourceDependencyEdgeDto> inEdges;
    private List<Map<String, Object>> symbols;

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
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

    public List<Map<String, Object>> getSymbols() {
        return symbols;
    }

    public void setSymbols(List<Map<String, Object>> symbols) {
        this.symbols = symbols;
    }
}
