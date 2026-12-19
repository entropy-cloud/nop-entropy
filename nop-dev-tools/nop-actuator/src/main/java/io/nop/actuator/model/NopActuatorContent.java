/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.model;

import io.nop.api.core.annotations.data.DataBean;

/**
 * Bounded content carrier (design §6.4). {@code text} is null when nothing can be returned, and the reason is
 * then recorded in {@code omittedReason}. {@code bytes} is the UTF-8 length of {@code text}.
 */
@DataBean
public class NopActuatorContent {
    private String view;
    private String format;
    private String text;
    private int bytes;
    private boolean truncated;
    private int redactedCount;
    private String redactionMode;
    private String omittedReason;

    public String getView() {
        return view;
    }

    public void setView(String view) {
        this.view = view;
    }

    public String getFormat() {
        return format;
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public int getBytes() {
        return bytes;
    }

    public void setBytes(int bytes) {
        this.bytes = bytes;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public void setTruncated(boolean truncated) {
        this.truncated = truncated;
    }

    public int getRedactedCount() {
        return redactedCount;
    }

    public void setRedactedCount(int redactedCount) {
        this.redactedCount = redactedCount;
    }

    public String getRedactionMode() {
        return redactionMode;
    }

    public void setRedactionMode(String redactionMode) {
        this.redactionMode = redactionMode;
    }

    public String getOmittedReason() {
        return omittedReason;
    }

    public void setOmittedReason(String omittedReason) {
        this.omittedReason = omittedReason;
    }
}
