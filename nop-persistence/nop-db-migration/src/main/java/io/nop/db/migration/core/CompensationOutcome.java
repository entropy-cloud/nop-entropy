/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The structured result of one compensation execution (plan D3/D5): what ran, what was
 * skipped, which compensation attempt was used and the terminal history state.
 *
 * <p>A failed compensation is reported both here (partial evidence) and as a typed
 * exception from the compensation entry; it is never a silent partial success.</p>
 */
public final class CompensationOutcome {

    private final CompensationRequest request;
    private boolean success;
    private String terminalState;
    private Integer compensationAttempt;
    private int executedInverses;
    private int skippedInverses;
    private final List<String> changeIds = new ArrayList<>();
    private String failureChangeId;
    private String detail;
    private long executionTime;

    public CompensationOutcome(CompensationRequest request) {
        this.request = request;
    }

    public CompensationRequest getRequest() {
        return request;
    }

    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    /** The history state after the run: {@code PENDING} (repair success) or {@code DIRTY}. */
    public String getTerminalState() {
        return terminalState;
    }

    public void setTerminalState(String terminalState) {
        this.terminalState = terminalState;
    }

    public Integer getCompensationAttempt() {
        return compensationAttempt;
    }

    public void setCompensationAttempt(Integer compensationAttempt) {
        this.compensationAttempt = compensationAttempt;
    }

    public int getExecutedInverses() {
        return executedInverses;
    }

    public void incrementExecutedInverses() {
        executedInverses++;
    }

    public int getSkippedInverses() {
        return skippedInverses;
    }

    public void incrementSkippedInverses() {
        skippedInverses++;
    }

    public List<String> getChangeIds() {
        return Collections.unmodifiableList(changeIds);
    }

    public void addChangeId(String changeId) {
        changeIds.add(changeId);
    }

    public String getFailureChangeId() {
        return failureChangeId;
    }

    public void setFailureChangeId(String failureChangeId) {
        this.failureChangeId = failureChangeId;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public long getExecutionTime() {
        return executionTime;
    }

    public void setExecutionTime(long executionTime) {
        this.executionTime = executionTime;
    }

    @Override
    public String toString() {
        return "CompensationOutcome{version=" + request.getVersion() + ", success=" + success
                + ", terminalState=" + terminalState + ", compensationAttempt=" + compensationAttempt
                + ", executed=" + executedInverses + ", skipped=" + skippedInverses
                + ", failureChangeId=" + failureChangeId + '}';
    }
}
