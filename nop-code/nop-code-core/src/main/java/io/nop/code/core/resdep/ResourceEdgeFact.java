package io.nop.code.core.resdep;

import java.io.Serializable;

/**
 * 资源级依赖边轻量事实（WI6，plan 2615；设计 deep-nop-analysis-design.md §4.3）。
 * 字段语义对齐 io.nop.code.dao.entity.NopResourceDependency 列；由调用方经
 * addEdge 落库。core 侧 DTO，不反向依赖 nop-code-dao。
 */
public class ResourceEdgeFact implements Serializable {
    private static final long serialVersionUID = 1L;

    private String toPath;
    private String edgeType;
    /** slot 承载（fragment/嵌套名/原文），参与唯一键的区分维度 */
    private String slotName;
    private boolean resolved;
    private boolean heuristic;
    private String extractorId;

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

    public String getSlotName() {
        return slotName;
    }

    public void setSlotName(String slotName) {
        this.slotName = slotName;
    }

    public boolean isResolved() {
        return resolved;
    }

    public void setResolved(boolean resolved) {
        this.resolved = resolved;
    }

    public boolean isHeuristic() {
        return heuristic;
    }

    public void setHeuristic(boolean heuristic) {
        this.heuristic = heuristic;
    }

    public String getExtractorId() {
        return extractorId;
    }

    public void setExtractorId(String extractorId) {
        this.extractorId = extractorId;
    }
}
