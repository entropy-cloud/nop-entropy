/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.actuator.support.ActuatorCursor;
import io.nop.actuator.support.OutputBudget;
import io.nop.actuator.support.TextLimitReader;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Byte budget, limit reader and cursor contract: shared budget, UTF-8 counting, surrogate safety, bounded
 * reads and cursor binding/determinism.
 */
public class TestActuatorBoundsAndPaging {
    @Test
    public void testBudgetIsSharedBetweenConsumers() {
        OutputBudget budget = new OutputBudget(10);
        assertEquals("abc", budget.consumeText("abc"));
        assertEquals(7, budget.getRemainingBytes());
        assertEquals("de", budget.consumeText("de"));
        assertEquals(5, budget.getRemainingBytes());
        assertTrue(budget.tryConsume(5));
        assertEquals(0, budget.getRemainingBytes());
    }

    @Test
    public void testUtf8ByteCounting() {
        OutputBudget chinese = new OutputBudget(3);
        assertEquals("中", chinese.consumeText("中"));
        assertEquals(0, chinese.getRemainingBytes());

        OutputBudget emoji = new OutputBudget(4);
        assertEquals("😀", emoji.consumeText("😀"));
        assertEquals(0, emoji.getRemainingBytes());
    }

    @Test
    public void testSurrogatePairNotSplit() {
        OutputBudget budget = new OutputBudget(3);
        assertEquals("", budget.consumeText("😀"), "a 4-byte code point must not be cut into a lone surrogate");
        assertTrue(budget.isTruncated());
        assertEquals(0, budget.getUsedBytes());

        OutputBudget exact = new OutputBudget(5);
        assertEquals("😀a", exact.consumeText("😀a"));
        assertEquals(5, exact.getUsedBytes());
    }

    @Test
    public void testBudgetNeverOverspends() {
        OutputBudget budget = new OutputBudget(7);
        String text = "a中😀bc中";
        String accepted = budget.consumeText(text);
        assertTrue(budget.getUsedBytes() <= budget.getMaxBytes());
        assertTrue(accepted.length() <= text.length());
        assertTrue(budget.isTruncated());
    }

    @Test
    public void testExhaustedBudgetReturnsEmptyText() {
        OutputBudget budget = new OutputBudget(2);
        assertEquals("ab", budget.consumeText("ab"));
        assertEquals("", budget.consumeText("cd"));
        assertTrue(budget.isTruncated());
    }

    @Test
    public void testFailedConsumeDoesNotChangeBudget() {
        OutputBudget budget = new OutputBudget(10);
        assertTrue(budget.tryConsume(5));
        assertFalse(budget.tryConsume(6));
        assertEquals(5, budget.getUsedBytes());
        assertTrue(budget.isTruncated());
    }

    @Test
    public void testNonPositiveBudgetRejected() {
        assertEquals("nop.err.actuator.invalid-argument",
                assertThrows(NopException.class, () -> new OutputBudget(0)).getErrorCode());
        assertEquals("nop.err.actuator.invalid-argument",
                assertThrows(NopException.class, () -> new OutputBudget(-1)).getErrorCode());
    }

    @Test
    public void testLimitReaderDoesNotReadPastLimit() throws Exception {
        byte[] source = new byte[100];
        java.util.Arrays.fill(source, (byte) 'x');
        CountingInputStream in = new CountingInputStream(new ByteArrayInputStream(source));

        TextLimitReader.TextReadResult result = TextLimitReader.read(in, 10);
        assertEquals(10, result.getBytes());
        assertEquals(10, result.getText().length());
        assertTrue(result.isTruncated());
        assertTrue(in.getCount() <= 10, "must not read past the limit, read " + in.getCount());
    }

    @Test
    public void testLimitReaderLineBoundary() {
        String text = "line1\nline2\nline3";
        TextLimitReader.TextReadResult result = TextLimitReader.read(
                new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), 8, true);

        assertEquals("line1\n", result.getText());
        assertTrue(result.isTruncated());
    }

    @Test
    public void testLimitReaderExactFitAndEmptyStream() {
        TextLimitReader.TextReadResult exact = TextLimitReader.read(
                new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)), 3);
        assertEquals("abc", exact.getText());
        assertEquals(3, exact.getBytes());

        TextLimitReader.TextReadResult empty = TextLimitReader.read(new ByteArrayInputStream(new byte[0]), 3);
        assertEquals("", empty.getText());
        assertEquals(0, empty.getBytes());
        assertFalse(empty.isTruncated());
    }

    @Test
    public void testLimitReaderDoesNotEmitHalfCharacters() {
        byte[] bytes = "中中".getBytes(StandardCharsets.UTF_8);
        TextLimitReader.TextReadResult result = TextLimitReader.read(new ByteArrayInputStream(bytes), 4);
        assertEquals("中", result.getText());
        assertFalse(result.getText().contains("\uFFFD"), "decoder must not emit a replacement character");
        assertEquals(4, result.getBytes());
    }

    @Test
    public void testCursorRoundTrip() {
        String scope = ActuatorCursor.scope(Map.of("path", "/a", "limit", 10));
        String cursor = ActuatorCursor.encode("models", scope, "/a/b.xml");
        assertEquals("/a/b.xml", ActuatorCursor.decode(cursor, "models", scope));
    }

    @Test
    public void testCursorRejectsCrossEndpoint() {
        String scope = ActuatorCursor.scope(Map.of("path", "/a"));
        String cursor = ActuatorCursor.encode("models", scope, "/a/b.xml");
        assertInvalidCursor(() -> ActuatorCursor.decode(cursor, "beans", scope));
    }

    @Test
    public void testCursorRejectsCrossScope() {
        String cursor = ActuatorCursor.encode("models", ActuatorCursor.scope(Map.of("path", "/a")), "/a/b.xml");
        assertInvalidCursor(() -> ActuatorCursor.decode(cursor, "models",
                ActuatorCursor.scope(Map.of("path", "/b"))));
    }

    @Test
    public void testCursorRejectsTamperedVersion() {
        String scope = ActuatorCursor.scope(Map.of("path", "/a"));
        String cursor = ActuatorCursor.encode("models", scope, "/a/b.xml");
        String json = new String(java.util.Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
                .replace("\"v\":1", "\"v\":2");
        String tampered = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(json.getBytes(StandardCharsets.UTF_8));
        assertInvalidCursor(() -> ActuatorCursor.decode(tampered, "models", scope));
    }

    @Test
    public void testCursorRejectsMalformedAndEmptyAfter() {
        String scope = ActuatorCursor.scope(Map.of());
        assertInvalidCursor(() -> ActuatorCursor.decode("not-base64!!", "models", scope));

        String emptyAfter = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"v\":1,\"endpoint\":\"models\",\"scope\":\"" + scope + "\",\"after\":\"\"}")
                        .getBytes(StandardCharsets.UTF_8));
        assertInvalidCursor(() -> ActuatorCursor.decode(emptyAfter, "models", scope));

        assertInvalidCursor(() -> ActuatorCursor.encode("models", scope, ""));
    }

    @Test
    public void testScopeIsOrderIndependent() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("path", "/a");
        first.put("limit", 10);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("limit", 10);
        second.put("path", "/a");

        assertEquals(ActuatorCursor.scope(first), ActuatorCursor.scope(second));
        assertNotEquals(ActuatorCursor.scope(first), ActuatorCursor.scope(Map.of("path", "/b", "limit", 10)));
        assertEquals(16, ActuatorCursor.scope(first).length());
    }

    private void assertInvalidCursor(Runnable action) {
        NopException e = assertThrows(NopException.class, action::run);
        assertEquals("nop.err.actuator.invalid-cursor", e.getErrorCode());
    }

    static final class CountingInputStream extends InputStream {
        private final InputStream delegate;
        private final AtomicInteger count = new AtomicInteger();

        CountingInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        int getCount() {
            return count.get();
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b >= 0)
                count.incrementAndGet();
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            if (n > 0)
                count.addAndGet(n);
            return n;
        }
    }
}
