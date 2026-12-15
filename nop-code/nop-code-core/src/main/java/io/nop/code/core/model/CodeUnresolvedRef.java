package io.nop.code.core.model;

import java.util.List;

import io.nop.api.core.annotations.data.DataBean;

/**
 * 索引期解析失败的符号引用。生命周期：PENDING（待重解析）→ RESOLVED（唯一候选命中，回填目标）
 * 或 DROPPED（重试超限，保留审计轨迹）。
 */
@DataBean
public class CodeUnresolvedRef {
    private String id;
    private String fromSymbolId;
    private String fileId;
    private String referenceName;
    private CodeUsageKind referenceKind;
    private int line;
    private int column;
    private List<String> candidates;
    private UnresolvedRefStatus status = UnresolvedRefStatus.PENDING;
    private String resolvedTargetId;
    private int attemptCount;
    private Long lastAttemptAt;

    public enum UnresolvedRefStatus {
        PENDING, RESOLVED, DROPPED
    }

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

    public String getFileId() {
        return fileId;
    }

    public void setFileId(String fileId) {
        this.fileId = fileId;
    }

    public String getReferenceName() {
        return referenceName;
    }

    public void setReferenceName(String referenceName) {
        this.referenceName = referenceName;
    }

    public CodeUsageKind getReferenceKind() {
        return referenceKind;
    }

    public void setReferenceKind(CodeUsageKind referenceKind) {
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

    public UnresolvedRefStatus getStatus() {
        return status;
    }

    public void setStatus(UnresolvedRefStatus status) {
        this.status = status;
    }

    public String getResolvedTargetId() {
        return resolvedTargetId;
    }

    public void setResolvedTargetId(String resolvedTargetId) {
        this.resolvedTargetId = resolvedTargetId;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public void setAttemptCount(int attemptCount) {
        this.attemptCount = attemptCount;
    }

    public Long getLastAttemptAt() {
        return lastAttemptAt;
    }

    public void setLastAttemptAt(Long lastAttemptAt) {
        this.lastAttemptAt = lastAttemptAt;
    }
}
