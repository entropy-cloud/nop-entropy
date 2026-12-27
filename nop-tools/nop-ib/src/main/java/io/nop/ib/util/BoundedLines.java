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
 *
 * <p>Line terminators follow {@link java.io.BufferedReader#readLine()}: {@code \n},
 * {@code \r} and {@code \r\n} all terminate a line; terminator characters are never
 * part of the returned line.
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
        // The cap is honored exactly (no silent floor): factories document "at most
        // maxChars per line", and callers that need a minimum budget pass it explicitly.
        this.maxChars = maxChars;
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
        // The previous chunk ended with '\r': a following '\n' belongs to the same
        // terminator and must be skipped when the next chunk arrives.
        boolean pendingCr = false;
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
                if (pendingCr) {
                    pendingCr = false;
                    if (buf[pos] == '\n')
                        pos++;
                }
            }
            int start = pos;
            int term = -1;
            boolean termIsCr = false;
            for (int i = pos; i < len; i++) {
                char c = buf[i];
                if (c == '\n' || c == '\r') {
                    term = i;
                    termIsCr = c == '\r';
                    break;
                }
            }
            int end = term >= 0 ? term : len;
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
            if (term >= 0) {
                if (!termIsCr) {
                    pos = term + 1;
                } else if (term == len - 1) {
                    // '\r' closes the chunk: consume it now and decide about a following
                    // '\n' on the next refill (pendingCr).
                    pos = len;
                    pendingCr = true;
                } else if (buf[term + 1] == '\n') {
                    pos = term + 2;
                } else {
                    pos = term + 1;
                }
                break;
            }
            pos = len;
        }
        String line = sb.toString();
        return truncated ? line + TRUNCATED_MARKER : line;
    }
}
