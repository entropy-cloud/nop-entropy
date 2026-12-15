package io.nop.code.api.dto;

import java.io.Serializable;

import io.nop.api.core.annotations.data.DataBean;
@DataBean
public class DataFlowDTO implements Serializable {
    private static final long serialVersionUID = 1L;

    private String id;
    private String enclosingSymbolId;
    private String varName;
    private String defSiteKind;
    private String defSymbolId;
    private int defLine;
    private int defColumn;
    private String useSymbolId;
    private int useLine;
    private int useColumn;
    private String flowKind;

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

    public String getVarName() {
        return varName;
    }

    public void setVarName(String varName) {
        this.varName = varName;
    }

    public String getDefSiteKind() {
        return defSiteKind;
    }

    public void setDefSiteKind(String defSiteKind) {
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

    public String getFlowKind() {
        return flowKind;
    }

    public void setFlowKind(String flowKind) {
        this.flowKind = flowKind;
    }
}
