/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator.support;

import io.nop.api.core.exceptions.NopException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static io.nop.actuator.NopActuatorErrors.ARG_DETAIL;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_INVALID_ARGUMENT;
import static io.nop.actuator.NopActuatorErrors.ERR_ACTUATOR_READ_FAILED;
import static io.nop.actuator.NopActuatorErrors.ARG_PATH;

/**
 * Reads at most a byte limit from a stream and decodes UTF-8 without producing half multi-byte characters.
 * It never materializes the full string first and never reads past the limit.
 */
public final class TextLimitReader {
    private TextLimitReader() {
    }

    public static TextReadResult read(InputStream in, int maxBytes) {
        return read(in, maxBytes, false);
    }

    /**
     * @param lineBoundary when true and the content was truncated, the returned text is cut back to the last
     *                     complete line
     */
    public static TextReadResult read(InputStream in, int maxBytes, boolean lineBoundary) {
        if (in == null)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT).param(ARG_DETAIL, "input stream must not be null");
        if (maxBytes < 0)
            throw new NopException(ERR_ACTUATOR_INVALID_ARGUMENT)
                    .param(ARG_DETAIL, "maxBytes must not be negative: " + maxBytes);

        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buffer = new byte[4096];
        int total = 0;
        try {
            while (total < maxBytes) {
                int n = in.read(buffer, 0, Math.min(buffer.length, maxBytes - total));
                if (n < 0)
                    break;
                out.write(buffer, 0, n);
                total += n;
            }
        } catch (IOException e) {
            throw new NopException(ERR_ACTUATOR_READ_FAILED, e).param(ARG_PATH, "<stream>");
        }

        // Reading exactly up to the cap cannot distinguish "stream ended" from "more data follows" without
        // reading past the cap, so the flag is conservative at the boundary.
        boolean truncated = total == maxBytes;

        byte[] bytes = out.toByteArray();
        int valid = validUtf8PrefixLength(bytes);
        String text = new String(bytes, 0, valid, StandardCharsets.UTF_8);

        if (lineBoundary && truncated) {
            int pos = text.lastIndexOf('\n');
            text = pos < 0 ? "" : text.substring(0, pos + 1);
        }
        return new TextReadResult(text, total, truncated);
    }

    /**
     * Length of the longest prefix that ends on a complete UTF-8 character boundary.
     */
    static int validUtf8PrefixLength(byte[] bytes) {
        int i = bytes.length;
        int continuations = 0;
        while (i > 0 && continuations < 3 && (bytes[i - 1] & 0xC0) == 0x80) {
            i--;
            continuations++;
        }
        if (i == 0)
            return 0;

        int lead = bytes[i - 1] & 0xFF;
        int expected = lead < 0x80 ? 1 : (lead < 0xE0 ? 2 : (lead < 0xF0 ? 3 : 4));
        int available = bytes.length - (i - 1);
        if (available < expected)
            return i - 1;
        return bytes.length;
    }

    /**
     * Text read from a stream: the decoded prefix, the number of bytes consumed from the stream, and whether
     * the read stopped at the cap.
     */
    public static final class TextReadResult {
        private final String text;
        private final int bytes;
        private final boolean truncated;

        TextReadResult(String text, int bytes, boolean truncated) {
            this.text = text;
            this.bytes = bytes;
            this.truncated = truncated;
        }

        public String getText() {
            return text;
        }

        /**
         * Bytes consumed from the stream (never more than the cap).
         */
        public int getBytes() {
            return bytes;
        }

        public boolean isTruncated() {
            return truncated;
        }
    }
}
