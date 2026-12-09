package io.nop.ib.service;

import io.nop.ib.json.JsonIn;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rolling execution telemetry: every run appends one JSON record, segments roll
 * at a byte cap, the window prunes, tail reads newest-first across segments, and
 * the summary aggregates the effectiveness facts an audit needs.
 */
class TestRunTelemetry {

    private static Map<String, Object> record(String cmd, int exit, String outcome, long durationMs) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("projectDir", "/proj");
        m.put("cmd", cmd);
        m.put("exitCode", exit);
        m.put("outcome", outcome);
        m.put("durationMs", durationMs);
        return m;
    }

    @Test
    void appendsOneJsonObjectPerRunAndTailReadsNewestFirst(@TempDir Path root) throws Exception {
        RunTelemetry t = new RunTelemetry(root);
        t.append(record("compile", 0, "fast-path", 120));
        t.append(record("test", 1, "fallback", 900));
        t.append(record("check", 0, "maven-delegation", 3000));

        List<Map<String, Object>> tail = t.tail(10);
        assertEquals(3, tail.size());
        // newest first
        assertEquals("check", tail.get(0).get("cmd"));
        assertEquals("compile", tail.get(2).get("cmd"));

        // every line is a parseable JSON object
        Path seg = t.currentSegment();
        List<String> lines = Files.readAllLines(seg, StandardCharsets.UTF_8);
        assertEquals(3, lines.size());
        for (String line : lines)
            assertTrue(JsonIn.silentParse(line) instanceof Map<?, ?>, line);
    }

    @Test
    void segmentsRollAtByteCapAndWindowPrunes(@TempDir Path root) throws Exception {
        // shrink the caps via system properties so the test is fast and deterministic
        System.setProperty("nop.ib.telemetry.segmentBytes", "200");
        System.setProperty("nop.ib.telemetry.maxSegments", "3");
        try {
            RunTelemetry t = new RunTelemetry(root);
            // each record is well under 200 bytes; enough records to cross several caps
            for (int i = 0; i < 40; i++)
                t.append(record("compile", 0, "fast-path", i));

            Path dir = root.resolve(".nop-ib").resolve("telemetry");
            long segCount;
            try (var s = Files.list(dir)) {
                segCount = s.filter(p -> p.toString().endsWith(".jsonl")).count();
            }
            // the window keeps at most maxSegments
            assertTrue(segCount <= 3, "segments must stay within the window, got " + segCount);
            assertTrue(segCount >= 1, "at least the current segment exists");

            // tail still serves the newest records after rolling
            List<Map<String, Object>> tail = t.tail(5);
            assertEquals(5, tail.size());
            assertEquals(39L, ((Number) tail.get(0).get("durationMs")).longValue());
        } finally {
            System.clearProperty("nop.ib.telemetry.segmentBytes");
            System.clearProperty("nop.ib.telemetry.maxSegments");
        }
    }

    @Test
    void summaryCountsOutcomesFailuresAndFallbacks(@TempDir Path root) {
        RunTelemetry t = new RunTelemetry(root);
        t.append(record("compile", 0, "fast-path", 100));
        t.append(record("compile", 0, "fast-path", 300));
        t.append(record("test", 1, "fallback", 800));
        t.append(record("check", 0, "maven-delegation", 5000));

        Map<String, Object> summary = t.summary();
        assertEquals(4L, ((Number) summary.get("total")).longValue());
        assertEquals(1L, ((Number) summary.get("failures")).longValue());
        assertEquals(1L, ((Number) summary.get("fallbacks")).longValue());
        assertEquals(1550L, ((Number) summary.get("avgDurationMs")).longValue());
        assertEquals(5000L, ((Number) summary.get("maxDurationMs")).longValue());

        @SuppressWarnings("unchecked")
        Map<String, Object> byOutcome = (Map<String, Object>) summary.get("byOutcome");
        assertEquals(2L, ((Number) byOutcome.get("fast-path")).longValue());
        assertEquals(1L, ((Number) byOutcome.get("fallback")).longValue());
        assertEquals(1L, ((Number) byOutcome.get("maven-delegation")).longValue());
    }

    @Test
    void emptyTelemetryIsNotAnError(@TempDir Path root) {
        RunTelemetry t = new RunTelemetry(root);
        assertTrue(t.tail(10).isEmpty());
        Map<String, Object> summary = t.summary();
        assertEquals(0L, ((Number) summary.get("total")).longValue());
        assertEquals(0L, ((Number) summary.get("segments")).longValue());
        assertNotNull(summary.get("byOutcome"));
    }

    @Test
    void tornLineIsSkippedNotFatal(@TempDir Path root) throws Exception {
        RunTelemetry t = new RunTelemetry(root);
        t.append(record("compile", 0, "fast-path", 10));
        Path seg = t.currentSegment();
        Files.writeString(seg, "{\"cmd\":\"test\",\"exit", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND); // truncated write
        t.append(record("check", 0, "fast-path", 20));
        List<Map<String, Object>> tail = t.tail(10);
        // the torn fragment is skipped; the two valid records survive
        assertEquals(2, tail.size());
    }
}
