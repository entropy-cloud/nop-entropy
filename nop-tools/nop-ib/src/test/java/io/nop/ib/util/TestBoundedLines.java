package io.nop.ib.util;

import org.junit.jupiter.api.Test;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2619 Phase 1: bounded line reads must cap one line's retained memory
 * without losing stream sync for the next line.
 */
class TestBoundedLines {

    @Test
    void normalLinesAndEof() throws Exception {
        BoundedLines lines = BoundedLines.truncating(new StringReader("a\nb\n"), 64);
        assertEquals("a", lines.readLine());
        assertEquals("b", lines.readLine());
        assertNull(lines.readLine());
    }

    @Test
    void crlfIsStripped() throws Exception {
        BoundedLines lines = BoundedLines.truncating(new StringReader("a\r\nb\r\n"), 64);
        assertEquals("a", lines.readLine());
        assertEquals("b", lines.readLine());
    }

    @Test
    void eofWithoutTerminatorReturnsPartialLine() throws Exception {
        BoundedLines lines = BoundedLines.truncating(new StringReader("a\npartial"), 64);
        assertEquals("a", lines.readLine());
        assertEquals("partial", lines.readLine());
        assertNull(lines.readLine());
    }

    @Test
    void truncatesLongLineAndResyncsOnNextLine() throws Exception {
        String longLine = "x".repeat(500);
        BoundedLines lines = BoundedLines.truncating(new StringReader(longLine + "\nnext\n"), 64);
        String first = lines.readLine();
        assertTrue(first.endsWith(BoundedLines.TRUNCATED_MARKER), first);
        assertEquals(64 + BoundedLines.TRUNCATED_MARKER.length(), first.length());
        assertEquals("next", lines.readLine(),
                "the line after a truncated one must not be lost");
        assertNull(lines.readLine());
    }

    @Test
    void strictModeThrowsOnOverflow() {
        BoundedLines lines = BoundedLines.strict(new StringReader("y".repeat(500)), 64);
        assertThrows(BoundedLines.LineTooLongException.class, lines::readLine);
    }

    @Test
    void exactCapIsNotTruncated() throws Exception {
        BoundedLines lines = BoundedLines.truncating(new StringReader("z".repeat(64) + "\n"), 64);
        assertEquals("z".repeat(64), lines.readLine());
    }
}
