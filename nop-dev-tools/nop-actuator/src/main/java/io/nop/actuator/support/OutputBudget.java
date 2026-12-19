/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.support;

import io.nop.api.core.exceptions.NopException;

import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;

/**
 * One shared UTF-8 byte budget for every list and text of a single actuator response. It never overspends,
 * never splits a surrogate pair, and records truncation explicitly instead of returning a seemingly complete
 * empty value.
 */
public class OutputBudget {
    private final int maxBytes;
    private int usedBytes;
    private boolean truncated;

    public OutputBudget(int maxBytes) {
        if (maxBytes <= 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "maxBytes must be positive: " + maxBytes);
        this.maxBytes = maxBytes;
    }

    public int getMaxBytes() {
        return maxBytes;
    }

    public int getUsedBytes() {
        return usedBytes;
    }

    public int getRemainingBytes() {
        return maxBytes - usedBytes;
    }

    public boolean isTruncated() {
        return truncated;
    }

    /**
     * Consumes the given byte count when it fits. On failure the budget is unchanged and the truncation flag
     * is set.
     */
    public boolean tryConsume(int bytes) {
        if (bytes < 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "bytes must not be negative: " + bytes);
        if (bytes > getRemainingBytes()) {
            truncated = true;
            return false;
        }
        usedBytes += bytes;
        return true;
    }

    /**
     * Consumes as much of the text as fits, on code point boundaries (no split surrogate pair and no partial
     * multi-byte character). Returns the accepted prefix; sets the truncation flag when not all was accepted.
     */
    public String consumeText(String text) {
        if (text == null)
            return null;

        int remaining = getRemainingBytes();
        StringBuilder ret = new StringBuilder(Math.min(text.length(), remaining));
        int consumed = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int length = utf8Length(codePoint);
            if (consumed + length > remaining) {
                truncated = true;
                break;
            }
            ret.appendCodePoint(codePoint);
            consumed += length;
            i += Character.charCount(codePoint);
        }
        usedBytes += consumed;
        return ret.toString();
    }

    /**
     * UTF-8 byte length of a code point.
     */
    public static int utf8Length(int codePoint) {
        if (codePoint <= 0x7F)
            return 1;
        if (codePoint <= 0x7FF)
            return 2;
        if (codePoint <= 0xFFFF)
            return 3;
        return 4;
    }
}
