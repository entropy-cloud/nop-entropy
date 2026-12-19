/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

import java.util.ArrayList;
import java.util.List;

/**
 * Common response metadata (design §6.4), carried as the first field of every endpoint result.
 */
@DataBean
public class NopActuatorResultMeta {
    private String endpoint;
    private long generatedAt;
    private boolean truncated;
    private String nextCursor;
    private List<String> warnings = new ArrayList<>();
    private int redactedCount;

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public long getGeneratedAt() {
        return generatedAt;
    }

    public void setGeneratedAt(long generatedAt) {
        this.generatedAt = generatedAt;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public void setTruncated(boolean truncated) {
        this.truncated = truncated;
    }

    public String getNextCursor() {
        return nextCursor;
    }

    public void setNextCursor(String nextCursor) {
        this.nextCursor = nextCursor;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings == null ? new ArrayList<>() : warnings;
    }

    public int getRedactedCount() {
        return redactedCount;
    }

    public void setRedactedCount(int redactedCount) {
        this.redactedCount = redactedCount;
    }
}
