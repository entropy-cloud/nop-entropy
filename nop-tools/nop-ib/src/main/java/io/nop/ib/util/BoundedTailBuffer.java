package io.nop.ib.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Bounded {@link Appendable} retaining only the last {@code maxChars} (and
 * counting total lines) so multi-hundred-MB Maven delegations cannot OOM the
 * long-running service JVM during execution (DF-14 / CONC-13).
 */
public final class BoundedTailBuffer implements Appendable {
    private final int maxChars;
    private final StringBuilder buf = new StringBuilder();
    private int totalLines;
    private boolean truncated;

    public BoundedTailBuffer(int maxChars) {
        this.maxChars = Math.max(1024, maxChars);
    }

    @Override
    public synchronized Appendable append(CharSequence csq) {
        if (csq == null)
            return append("null");
        return append(csq, 0, csq.length());
    }

    @Override
    public synchronized Appendable append(CharSequence csq, int start, int end) {
        CharSequence s = csq == null ? "null" : csq;
        for (int i = start; i < end; i++) {
            if (s.charAt(i) == '\n')
                totalLines++;
        }
        int n = end - start;
        if (n >= maxChars) {
            // a single oversized chunk must never be materialized in full first
            // (the historical OOM was one 2GB append): the buffer's contract is
            // tail retention, so drop the older content and keep the chunk tail
            buf.setLength(0);
            buf.append(s, end - maxChars, end);
            truncated = true;
        } else {
            buf.append(s, start, end);
            trimIfNeeded();
        }
        return this;
    }

    @Override
    public synchronized Appendable append(char c) {
        if (c == '\n')
            totalLines++;
        buf.append(c);
        trimIfNeeded();
        return this;
    }

    /**
     * audit IB-A-022 (plan 2602): over the limit, every small append used to
     * trigger a full O(maxChars) arraycopy ("one drop per append"). Cut down to
     * a low watermark instead — one bulk drop serves many subsequent appends.
     * Contract unchanged: {@code toString().length() <= maxChars} always holds.
     */
    private void trimIfNeeded() {
        if (buf.length() > maxChars) {
            int target = Math.max(1024, maxChars / 2);
            buf.delete(0, buf.length() - target);
            truncated = true;
        }
    }

    public synchronized boolean isTruncated() {
        return truncated;
    }

    public synchronized int totalLines() {
        return totalLines;
    }

    public synchronized List<String> tailLines(int n) {
        Deque<String> dq = new ArrayDeque<>(Math.min(n + 1, 256));
        String text = buf.toString();
        String[] parts = text.split("\n", -1);
        int end = parts.length;
        while (end > 0 && parts[end - 1].isEmpty())
            end--;
        int from = Math.max(0, end - n);
        List<String> out = new ArrayList<>(end - from);
        for (int i = from; i < end; i++)
            out.add(parts[i]);
        return out;
    }

    @Override
    public synchronized String toString() {
        return buf.toString();
    }
}
