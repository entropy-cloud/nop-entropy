package io.nop.ib.util;

import java.io.IOException;
import java.io.Reader;

/**
 * Bounded line reader for subprocess and protocol streams.
 *
 * <p>{@link java.io.BufferedReader#readLine()} materializes a whole line before
 * any downstream cap can apply: one unterminated multi-hundred-MB line OOMs the
 * long-running service JVM (nop-ib.log evidence: maven-pump / LineTee heap
 * exhaustion). This reader bounds the retained characters while still consuming
 * the line to its terminator, so the stream stays in sync for the next call.
 *
 * <p>Two overflow policies: {@code truncating} keeps the first {@code maxChars}
 * and appends {@link #TRUNCATED_MARKER}; {@code strict} throws {@link IOException}
 * for protocol channels where a truncated line would be silently misinterpreted.
 */
public final class BoundedLines {

    public static final String TRUNCATED_MARKER = "...[line truncated]";

    /** Strict-channel overflow: the caller treats the channel as dead, not retryable. */
    public static final class LineTooLongException extends IOException {
        public LineTooLongException(String message) {
            super(message);
        }
    }

    private final Reader reader;
    private final int maxChars;
    private final boolean strictOverflow;
    private final char[] buf = new char[8192];
    private int pos;
    private int len;
    private boolean eof;

    private BoundedLines(Reader reader, int maxChars, boolean strictOverflow) {
        this.reader = reader;
        this.maxChars = Math.max(64, maxChars);
        this.strictOverflow = strictOverflow;
    }

    /** Keeps at most {@code maxChars} per line, marks overflow, never throws for length. */
    public static BoundedLines truncating(Reader reader, int maxChars) {
        return new BoundedLines(reader, maxChars, false);
    }

    /** A line longer than {@code maxChars} is a hard error (protocol integrity). */
    public static BoundedLines strict(Reader reader, int maxChars) {
        return new BoundedLines(reader, maxChars, true);
    }

    /** Same contract as {@link java.io.BufferedReader#readLine()}; null at EOF. */
    public String readLine() throws IOException {
        StringBuilder sb = new StringBuilder(Math.min(256, maxChars));
        boolean truncated = false;
        boolean any = false;
        while (true) {
            if (pos >= len) {
                if (eof) {
                    if (!any)
                        return null;
                    break;
                }
                len = reader.read(buf, 0, buf.length);
                pos = 0;
                if (len <= 0) {
                    eof = true;
                    len = 0;
                    continue;
                }
            }
            int start = pos;
            int nl = -1;
            for (int i = pos; i < len; i++) {
                if (buf[i] == '\n') {
                    nl = i;
                    break;
                }
            }
            int end = nl >= 0 ? nl : len;
            int n = end - start;
            if (n > 0) {
                any = true;
                int room = maxChars - sb.length();
                if (room > 0)
                    sb.append(buf, start, Math.min(n, room));
                if (n > room) {
                    // strict channels must fail BEFORE the line is silently cut;
                    // the stream position no longer matters because the caller
                    // treats the channel as dead.
                    if (strictOverflow)
                        throw new LineTooLongException("line exceeds " + maxChars + " chars");
                    truncated = true;
                }
            }
            if (nl >= 0) {
                pos = nl + 1;
                break;
            }
            pos = len;
        }
        String line = sb.toString();
        if (line.endsWith("\r"))
            line = line.substring(0, line.length() - 1);
        return truncated ? line + TRUNCATED_MARKER : line;
    }
}
