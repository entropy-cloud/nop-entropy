package io.nop.code.api.dto;

import java.io.Serializable;
import java.util.List;

import io.nop.api.core.annotations.data.DataBean;
@DataBean
public class UnresolvedRefDTO implements Serializable {
    private static final long serialVersionUID = 1L;

    private String id;
    private String fromSymbolId;
    private String referenceName;
    private String referenceKind;
    private int line;
    private int column;
    private List<String> candidates;
    private String status;
    private String resolvedTargetId;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getFromSymbolId() {
        return fromSymbolId;
    }

    public void setFromSymbolId(String fromSymbolId) {
        this.fromSymbolId = fromSymbolId;
    }

    public String getReferenceName() {
        return referenceName;
    }

    public void setReferenceName(String referenceName) {
        this.referenceName = referenceName;
    }

    public String getReferenceKind() {
        return referenceKind;
    }

    public void setReferenceKind(String referenceKind) {
        this.referenceKind = referenceKind;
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

    public List<String> getCandidates() {
        return candidates;
    }

    public void setCandidates(List<String> candidates) {
        this.candidates = candidates;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getResolvedTargetId() {
        return resolvedTargetId;
    }

    public void setResolvedTargetId(String resolvedTargetId) {
        this.resolvedTargetId = resolvedTargetId;
    }
}
