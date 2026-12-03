package io.nop.stream.core.perf;

import io.nop.stream.core.common.buffer.PerKeyOrderedBuffer;
import io.nop.stream.core.execution.transport.StreamElementCodec;
import io.nop.stream.core.execution.transport.StreamMessageEnvelope;
import io.nop.stream.core.streamrecord.StreamRecord;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2601 Phase 1 focused tests — behavior-equivalence guards for the
 * mechanical hot-path fixes (C9-004 / C9-008 / C9-001 / PF-02 / PF-03).
 *
 * <p>Each test is discriminative against the pre-fix behavior where applicable:
 * PF-02/03 guard the ascending (ts, seq) ordering contract and the exact
 * dropped-key sets of the trim variants after the redundant sort removal and
 * the headMap rewrite.
 */
class TestPerfR3HotPathEquivalence {

    // ------------------------------------------------------------------
    // C9-008: validation only on cache miss — rejected names still fail,
    // accepted names resolve and decode identically.
    // ------------------------------------------------------------------

    @Test
    void decode_rejectedValueType_failsWithSameSemantics() {
        StreamMessageEnvelope env = new StreamMessageEnvelope(
                0L, StreamMessageEnvelope.TYPE_STREAM_RECORD,
                "com.evil.Foreign", "\"x\"");
        assertThrows(Exception.class, () -> StreamElementCodec.decode(env));
        // a second occurrence must fail identically (never cached)
        assertThrows(Exception.class, () -> StreamElementCodec.decode(env));
    }

    @Test
    void decode_allowedValueType_roundTripsAfterCacheHit() {
        StreamMessageEnvelope env = new StreamMessageEnvelope(
                0L, StreamMessageEnvelope.TYPE_STREAM_RECORD,
                "java.lang.String", "\"hello\"");
        Object first = StreamElementCodec.decode(env);
        Object second = StreamElementCodec.decode(env);
        assertEquals("hello", ((StreamRecord<?>) first).getValue());
        assertEquals("hello", ((StreamRecord<?>) second).getValue());
    }

    @Test
    void decode_nullValueType_leavesPayloadAsIs() {
        StreamMessageEnvelope env = new StreamMessageEnvelope(
                0L, StreamMessageEnvelope.TYPE_STREAM_RECORD, null, "raw");
        StreamRecord<?> rec = (StreamRecord<?>) StreamElementCodec.decode(env);
        assertEquals("raw", rec.getValue());
    }

    // ------------------------------------------------------------------
    // PF-02 / PF-03: PerKeyOrderedBuffer ordering + trim-variant contracts
    // ------------------------------------------------------------------

    @Test
    void sortedTimestamps_outOfOrderInserts_returnsAscendingTsSeqOrder() {
        PerKeyOrderedBuffer<String, String> buf = new PerKeyOrderedBuffer<>();
        long[] k5 = buf.add("k", 5L, "v5");
        long[] k1a = buf.add("k", 1L, "v1a");
        long[] k1b = buf.add("k", 1L, "v1b");
        long[] k3 = buf.add("k", 3L, "v3");

        List<long[]> ts = buf.sortedTimestamps("k");
        assertEquals(4, ts.size());
        assertTrue(isAscending(ts), "expected ascending (ts,seq): " + fmt(ts));
        // same-ts keeps arrival order (seq disambiguates)
        assertEquals(k1a, ts.get(0));
        assertEquals(k1b, ts.get(1));
        assertEquals(k3, ts.get(2));
        assertEquals(k5, ts.get(3));
    }

    @Test
    void sortedEntries_matchesSortedTimestampsOrderAndValues() {
        PerKeyOrderedBuffer<String, String> buf = new PerKeyOrderedBuffer<>();
        buf.add("k", 5L, "v5");
        buf.add("k", 1L, "v1");
        buf.add("k", 3L, "v3");

        List<Map.Entry<long[], String>> entries = buf.sortedEntries("k");
        List<long[]> ts = buf.sortedTimestamps("k");
        assertEquals(ts.size(), entries.size());
        for (int i = 0; i < ts.size(); i++) {
            assertEquals(ts.get(i)[0], entries.get(i).getKey()[0]);
            assertEquals(ts.get(i)[1], entries.get(i).getKey()[1]);
            assertEquals(buf.valueAt("k", ts.get(i)), entries.get(i).getValue());
        }
        assertNull(buf.valueAt("missing", new long[]{1L, 0L}));
    }

    @Test
    void trimToWatermarkWithKeys_droppedSetAndRemainingMatchHeadMapSemantics() {
        PerKeyOrderedBuffer<String, String> buf = new PerKeyOrderedBuffer<>();
        buf.add("k", 1L, "a");
        buf.add("k", 2L, "b");
        buf.add("k", 3L, "c");
        buf.add("k", 9L, "d");

        List<long[]> dropped = buf.trimToWatermarkWithKeys("k", 2L);
        assertEquals(2, dropped.size());
        assertTrue(isAscending(dropped));
        assertEquals(1L, dropped.get(0)[0]);
        assertEquals(2L, dropped.get(1)[0]);
        // entries at or below the watermark are gone; the rest survive
        assertEquals(2, buf.size("k"));
        assertEquals(3L, buf.sortedTimestamps("k").get(0)[0]);
    }

    @Test
    void trimToCountWithKeys_dropsOldestPrefix_keepsNewestCount() {
        PerKeyOrderedBuffer<String, String> buf = new PerKeyOrderedBuffer<>();
        for (long i = 1; i <= 6; i++) {
            buf.add("k", i, "v" + i);
        }
        List<long[]> dropped = buf.trimToCountWithKeys("k", 2);
        assertEquals(4, dropped.size());
        assertTrue(isAscending(dropped));
        assertEquals(1L, dropped.get(0)[0]);
        assertEquals(4L, dropped.get(3)[0]);
        List<long[]> rest = buf.sortedTimestamps("k");
        assertEquals(2, rest.size());
        assertEquals(5L, rest.get(0)[0]);
        assertEquals(6L, rest.get(1)[0]);
    }

    @Test
    void trimToCount_dropsOldestPrefix_keepsNewestCount() {
        PerKeyOrderedBuffer<String, String> buf = new PerKeyOrderedBuffer<>();
        for (long i = 1; i <= 5; i++) {
            buf.add("k", i, "v" + i);
        }
        assertEquals(2, buf.trimToCount("k", 3));
        List<long[]> rest = buf.sortedTimestamps("k");
        assertEquals(3, rest.size());
        assertEquals(3L, rest.get(0)[0]);
        assertEquals(0, buf.trimToCount("k", 10));
    }

    @Test
    void trimToWatermarkWithKeys_emptyKey_returnsEmptyAndCleansKey() {
        PerKeyOrderedBuffer<String, String> buf = new PerKeyOrderedBuffer<>();
        assertEquals(List.of(), buf.trimToWatermarkWithKeys("nope", 100L));
        buf.add("k", 1L, "a");
        buf.trimToWatermarkWithKeys("k", 10L);
        assertEquals(0, buf.size("k"));
    }

    private static boolean isAscending(List<long[]> ts) {
        for (int i = 1; i < ts.size(); i++) {
            long[] prev = ts.get(i - 1);
            long[] cur = ts.get(i);
            if (prev[0] > cur[0] || (prev[0] == cur[0] && prev[1] >= cur[1])) {
                return false;
            }
        }
        return true;
    }

    private static String fmt(List<long[]> ts) {
        StringBuilder sb = new StringBuilder();
        for (long[] k : ts) {
            sb.append('(').append(k[0]).append(',').append(k[1]).append(") ");
        }
        return sb.toString();
    }
}
