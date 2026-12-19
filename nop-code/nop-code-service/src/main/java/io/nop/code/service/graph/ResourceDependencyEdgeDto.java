package io.nop.code.service.graph;

import java.io.Serializable;

/**
 * 资源依赖边轻量查询结果（WI3 查询面返回 DTO）
 */
public class ResourceDependencyEdgeDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private String fromPath;
    private String toPath;
    private String edgeType;
    private String deltaLayer;
    private Integer layerPriority;
    private Boolean resolved;
    private Boolean heuristic;
    private String extractorId;

    public String getFromPath() {
        return fromPath;
    }

    public void setFromPath(String fromPath) {
        this.fromPath = fromPath;
    }

    public String getToPath() {
        return toPath;
    }

    public void setToPath(String toPath) {
        this.toPath = toPath;
    }

    public String getEdgeType() {
        return edgeType;
    }

    public void setEdgeType(String edgeType) {
        this.edgeType = edgeType;
    }

    public String getDeltaLayer() {
        return deltaLayer;
    }

    public void setDeltaLayer(String deltaLayer) {
        this.deltaLayer = deltaLayer;
    }

    public Integer getLayerPriority() {
        return layerPriority;
    }

    public void setLayerPriority(Integer layerPriority) {
        this.layerPriority = layerPriority;
    }

    public Boolean getResolved() {
        return resolved;
    }

    public void setResolved(Boolean resolved) {
        this.resolved = resolved;
    }

    public Boolean getHeuristic() {
        return heuristic;
    }

    public void setHeuristic(Boolean heuristic) {
        this.heuristic = heuristic;
    }

    public String getExtractorId() {
        return extractorId;
    }

    public void setExtractorId(String extractorId) {
        this.extractorId = extractorId;
    }
}
