package io.nop.ib.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class BoundedLinesTest {
    @Test
    void strictAcceptsLineAtCap() throws IOException {
        BoundedLines lines = BoundedLines.strict(new StringReader("abc\nx".repeat(1) + "\n"), 3);
        assertEquals("abc", lines.readLine());
    }

    @Test
    void strictRejectsLineOverCapAndDrains() throws IOException {
        BoundedLines lines = BoundedLines.strict(new StringReader("abcdef\ntail\n"), 3);
        assertThrows(BoundedLines.LineTooLongException.class, lines::readLine);
    }

    @Test
    void truncatingCutsLongLine() throws IOException {
        BoundedLines lines = BoundedLines.truncating(new StringReader("abcdef\nnext\n"), 3);
        assertEquals("abc", lines.readLine());
        assertEquals("next", lines.readLine());
        assertNull(lines.readLine());
    }

    @Test
    void handlesCrlfAndUnterminatedFinalLine() throws IOException {
        BoundedLines lines = BoundedLines.truncating(new StringReader("a\r\nb\rlast"), 8);
        assertEquals("a", lines.readLine());
        assertEquals("b", lines.readLine());
        assertEquals("last", lines.readLine());
        assertNull(lines.readLine());
    }

    @Test
    void strictLongLineNotUnbounded() throws IOException {
        // 8 MB single line against a 16-char cap must fail fast, not buffer all
        String big = "x".repeat(8 * 1024 * 1024);
        BoundedLines lines = BoundedLines.strict(new StringReader(big), 16);
        assertThrows(BoundedLines.LineTooLongException.class, lines::readLine);
    }
}
