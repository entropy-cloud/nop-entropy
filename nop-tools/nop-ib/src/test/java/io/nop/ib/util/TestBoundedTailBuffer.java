package io.nop.ib.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2619 Phase 1: one oversized append used to be materialized in full before
 * trimming (the historical 2GB Maven-pump OOM). Tail retention must hold without
 * that transient.
 */
class TestBoundedTailBuffer {

    @Test
    void oversizedChunkKeepsOnlyItsTail() {
        BoundedTailBuffer buf = new BoundedTailBuffer(1024);
        String chunk = "a".repeat(10 * 1024) + "\n" + "b".repeat(10 * 1024);
        buf.append(chunk);
        String out = buf.toString();
        assertEquals(1024, out.length(), "buffer contract: never more than maxChars");
        assertTrue(out.endsWith("b"), "tail retention keeps the newest content");
        assertEquals(1, buf.totalLines(), "line counting covers the whole chunk");
        assertTrue(buf.isTruncated());
    }

    @Test
    void manySmallAppendsStillKeepTail() {
        BoundedTailBuffer buf = new BoundedTailBuffer(1024);
        for (int i = 0; i < 100; i++)
            buf.append("line-" + i + "\n");
        String out = buf.toString();
        assertTrue(out.length() <= 1024);
        assertTrue(out.endsWith("line-99\n"), out);
        assertEquals(100, buf.totalLines());
    }

    @Test
    void charAppendsRemainBounded() {
        BoundedTailBuffer buf = new BoundedTailBuffer(1024);
        for (int i = 0; i < 5000; i++)
            buf.append('x');
        assertEquals(1024, buf.toString().length());
    }
}
