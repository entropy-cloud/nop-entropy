package io.nop.code.core.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * 过程内（单方法体）定义-使用链。端点锚点是 varName + line/column；
 * 符号 ID 仅在 AST 节点解析到已索引符号（字段/参数/全局函数等）时填充，局部变量不是符号。
 */
@DataBean
public class CodeDataFlow {
    private String id;
    private String enclosingSymbolId;
    private String fileId;
    private String varName;
    private DefSiteKind defSiteKind;
    private String defSymbolId;
    private int defLine;
    private int defColumn;
    private String useSymbolId;
    private int useLine;
    private int useColumn;
    private FlowKind flowKind;
    private EdgeProvenance provenance;

    public enum DefSiteKind {
        LITERAL, PARAMETER, FIELD, LOCAL
    }

    public enum FlowKind {
        ASSIGN, PARAMETER, RETURN, FIELD_ACCESS
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getEnclosingSymbolId() {
        return enclosingSymbolId;
    }

    public void setEnclosingSymbolId(String enclosingSymbolId) {
        this.enclosingSymbolId = enclosingSymbolId;
    }

    public String getFileId() {
        return fileId;
    }

    public void setFileId(String fileId) {
        this.fileId = fileId;
    }

    public String getVarName() {
        return varName;
    }

    public void setVarName(String varName) {
        this.varName = varName;
    }

    public DefSiteKind getDefSiteKind() {
        return defSiteKind;
    }

    public void setDefSiteKind(DefSiteKind defSiteKind) {
        this.defSiteKind = defSiteKind;
    }

    public String getDefSymbolId() {
        return defSymbolId;
    }

    public void setDefSymbolId(String defSymbolId) {
        this.defSymbolId = defSymbolId;
    }

    public int getDefLine() {
        return defLine;
    }

    public void setDefLine(int defLine) {
        this.defLine = defLine;
    }

    public int getDefColumn() {
        return defColumn;
    }

    public void setDefColumn(int defColumn) {
        this.defColumn = defColumn;
    }

    public String getUseSymbolId() {
        return useSymbolId;
    }

    public void setUseSymbolId(String useSymbolId) {
        this.useSymbolId = useSymbolId;
    }

    public int getUseLine() {
        return useLine;
    }

    public void setUseLine(int useLine) {
        this.useLine = useLine;
    }

    public int getUseColumn() {
        return useColumn;
    }

    public void setUseColumn(int useColumn) {
        this.useColumn = useColumn;
    }

    public FlowKind getFlowKind() {
        return flowKind;
    }

    public void setFlowKind(FlowKind flowKind) {
        this.flowKind = flowKind;
    }

    public EdgeProvenance getProvenance() {
        return provenance;
    }

    public void setProvenance(EdgeProvenance provenance) {
        this.provenance = provenance;
    }
}
