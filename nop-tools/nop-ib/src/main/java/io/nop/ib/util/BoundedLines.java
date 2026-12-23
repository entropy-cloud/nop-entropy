package io.nop.ib.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;

/**
 * Bounded line reader for child-process pipes.
 *
 * A single unterminated multi-MB line must not OOM the service: BufferedReader
 *.readLine() accumulates the whole line unbounded, so protocol pipes go through
 * this class instead. Two modes:
 *
 * - strict(child, cap): a line longer than cap chars is fatal — the rest of the
 *   line is drained and {@link LineTooLongException} is thrown (protocol channel).
 * - truncating(child, cap): a longer line is cut to cap chars and the rest is
 *   skipped (diagnostic stderr/stdout tee).
 *
 * Introduced as the missing implementation behind the BoundedLines call sites
 * added in 45146e1c14 (the class was referenced but never committed, which broke
 * the nop-ib build).
 */
public final class BoundedLines {
    private final BufferedReader in;
    private final int maxChars;
    private final boolean strict;

    private BoundedLines(Reader reader, int maxChars, boolean strict) {
        this.in = reader instanceof BufferedReader b ? b : new BufferedReader(reader);
        this.maxChars = maxChars;
        this.strict = strict;
    }

    public static BoundedLines strict(Reader reader, int maxChars) {
        return new BoundedLines(reader, maxChars, true);
    }

    public static BoundedLines truncating(Reader reader, int maxChars) {
        return new BoundedLines(reader, maxChars, false);
    }

    /**
     * Reads one line (without the terminator). In strict mode throws
     * {@link LineTooLongException} when the line exceeds maxChars; in
     * truncating mode returns the first maxChars chars of the line. Returns
     * null at EOF.
     */
    public String readLine() throws IOException {
        StringBuilder sb = new StringBuilder(Math.min(maxChars, 1024));
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n')
                return sb.toString();
            if (c == '\r') {
                // tolerate \r\n and bare \r as terminators, like readLine()
                in.mark(1);
                if (in.read() != '\n')
                    in.reset();
                return sb.toString();
            }
            if (sb.length() < maxChars) {
                sb.append((char) c);
            } else if (!strict) {
                // already at cap, truncating: keep discarding until terminator
            } else {
                drainRestOfLine();
                throw new LineTooLongException(
                        "protocol line exceeds cap " + maxChars + " chars");
            }
        }
        // EOF: a final line without terminator is still a line
        return sb.length() > 0 ? sb.toString() : null;
    }

    private void drainRestOfLine() throws IOException {
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n')
                return;
            if (c == '\r') {
                in.mark(1);
                if (in.read() != '\n')
                    in.reset();
                return;
            }
        }
    }

    /** Fatal over-long protocol line. */
    public static final class LineTooLongException extends IOException {
        public LineTooLongException(String message) {
            super(message);
        }
    }
}
