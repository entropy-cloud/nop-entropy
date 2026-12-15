package io.nop.code.core.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * 结构型引用边（usage kind 家族：RETURNS / OVERRIDES / INSTANTIATES / TYPE_OF 等）。
 * 语言适配器只产内存模型，落库统一由 CodeIndexService 负责。
 * 目标类型优先解析为符号；解析不到时 targetQualifiedName 保留原始名并登记 unresolvedRef。
 */
@DataBean
public class CodeUsage {
    private String id;
    private String sourceSymbolId;
    private CodeUsageKind kind;
    private String targetQualifiedName;
    private String resolvedTargetId;
    private int line;
    private int column;
    private EdgeProvenance provenance;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSourceSymbolId() {
        return sourceSymbolId;
    }

    public void setSourceSymbolId(String sourceSymbolId) {
        this.sourceSymbolId = sourceSymbolId;
    }

    public CodeUsageKind getKind() {
        return kind;
    }

    public void setKind(CodeUsageKind kind) {
        this.kind = kind;
    }

    public String getTargetQualifiedName() {
        return targetQualifiedName;
    }

    public void setTargetQualifiedName(String targetQualifiedName) {
        this.targetQualifiedName = targetQualifiedName;
    }

    public String getResolvedTargetId() {
        return resolvedTargetId;
    }

    public void setResolvedTargetId(String resolvedTargetId) {
        this.resolvedTargetId = resolvedTargetId;
    }

    public int getLine() {
        return line;
    }

    public void setLine(int line) {
        this.line = line;
    }

    public int getColumn() {
        return column;
    }

    public void setColumn(int column) {
        this.column = column;
    }

    public EdgeProvenance getProvenance() {
        return provenance;
    }

    public void setProvenance(EdgeProvenance provenance) {
        this.provenance = provenance;
    }
}
