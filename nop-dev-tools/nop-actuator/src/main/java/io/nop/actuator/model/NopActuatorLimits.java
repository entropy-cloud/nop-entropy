/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * The numeric limits of design §4.5 as currently configured (design §7.1).
 */
@DataBean
public class NopActuatorLimits {
    private int maxResponseBytes;
    private int defaultPageSize;
    private int maxPageSize;
    private int maxModelBytes;
    private int maxDumpBytes;
    private int maxVfsDepth;
    private int maxVfsEntries;
    private int maxLineageDepth;
    private int maxLineageNodes;
    private int maxConfigValueLength;
    private int maxSqlTextLength;
    private int rateLimitPermitsPerSecond;
    private int rateLimitMaxKeys;

    public int getMaxResponseBytes() {
        return maxResponseBytes;
    }

    public void setMaxResponseBytes(int maxResponseBytes) {
        this.maxResponseBytes = maxResponseBytes;
    }

    public int getDefaultPageSize() {
        return defaultPageSize;
    }

    public void setDefaultPageSize(int defaultPageSize) {
        this.defaultPageSize = defaultPageSize;
    }

    public int getMaxPageSize() {
        return maxPageSize;
    }

    public void setMaxPageSize(int maxPageSize) {
        this.maxPageSize = maxPageSize;
    }

    public int getMaxModelBytes() {
        return maxModelBytes;
    }

    public void setMaxModelBytes(int maxModelBytes) {
        this.maxModelBytes = maxModelBytes;
    }

    public int getMaxDumpBytes() {
        return maxDumpBytes;
    }

    public void setMaxDumpBytes(int maxDumpBytes) {
        this.maxDumpBytes = maxDumpBytes;
    }

    public int getMaxVfsDepth() {
        return maxVfsDepth;
    }

    public void setMaxVfsDepth(int maxVfsDepth) {
        this.maxVfsDepth = maxVfsDepth;
    }

    public int getMaxVfsEntries() {
        return maxVfsEntries;
    }

    public void setMaxVfsEntries(int maxVfsEntries) {
        this.maxVfsEntries = maxVfsEntries;
    }

    public int getMaxLineageDepth() {
        return maxLineageDepth;
    }

    public void setMaxLineageDepth(int maxLineageDepth) {
        this.maxLineageDepth = maxLineageDepth;
    }

    public int getMaxLineageNodes() {
        return maxLineageNodes;
    }

    public void setMaxLineageNodes(int maxLineageNodes) {
        this.maxLineageNodes = maxLineageNodes;
    }

    public int getMaxConfigValueLength() {
        return maxConfigValueLength;
    }

    public void setMaxConfigValueLength(int maxConfigValueLength) {
        this.maxConfigValueLength = maxConfigValueLength;
    }

    public int getMaxSqlTextLength() {
        return maxSqlTextLength;
    }

    public void setMaxSqlTextLength(int maxSqlTextLength) {
        this.maxSqlTextLength = maxSqlTextLength;
    }

    public int getRateLimitPermitsPerSecond() {
        return rateLimitPermitsPerSecond;
    }

    public void setRateLimitPermitsPerSecond(int rateLimitPermitsPerSecond) {
        this.rateLimitPermitsPerSecond = rateLimitPermitsPerSecond;
    }

    public int getRateLimitMaxKeys() {
        return rateLimitMaxKeys;
    }

    public void setRateLimitMaxKeys(int rateLimitMaxKeys) {
        this.rateLimitMaxKeys = rateLimitMaxKeys;
    }
}
