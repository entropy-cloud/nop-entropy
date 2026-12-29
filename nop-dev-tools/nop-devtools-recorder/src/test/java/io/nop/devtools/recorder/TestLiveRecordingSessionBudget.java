/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 triage F-06 回归：内存预算按「当前占用」计——丢弃最早条目时同步回减估算字节，
 * 长会话不因累计写入量被误封存；entries 有界（maxEntries）。
 */
public class TestLiveRecordingSessionBudget {

    private Map<String, Object> entry(String label) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "mark");
        entry.put("label", label);
        return entry;
    }

    @Test
    public void testEvictionDecrementsEstimatedBytesAndKeepsSessionActive() {
        // 预算 100 字节、上限 3 条：当前占用 90%，触发 80% 告警但不触发 100% 封存
        LiveRecordingSession session = new LiveRecordingSession("r", "gw", "u", 100, 3);
        for (int i = 0; i < 50; i++)
            session.append(entry("m" + i), 30);

        assertEquals(3, session.size());
        assertEquals(90, session.estimatedBytes());
        assertEquals(47, session.droppedCount());
        assertTrue(session.isLimitWarning());
        assertFalse(session.isTruncated());
        assertEquals(RecordingState.ACTIVE, session.state());
    }

    @Test
    public void testWarningOnlyAtEightyPercentThreshold() {
        LiveRecordingSession session = new LiveRecordingSession("r", "gw", "u", 100, 100);
        session.append(entry("below"), 79);
        assertFalse(session.isLimitWarning(), "低于 80% 不得提前告警");
        assertFalse(session.isTruncated());
        assertEquals(RecordingState.ACTIVE, session.state());

        session.append(entry("boundary"), 1);
        assertTrue(session.isLimitWarning(), "恰达 80% 必须告警");
        assertFalse(session.isTruncated(), "80% 只告警，不得自动封存");
        assertEquals(RecordingState.ACTIVE, session.state());
    }

    @Test
    public void testBudgetStillSealsOnTrueBreach() {
        LiveRecordingSession session = new LiveRecordingSession("r", "gw", "u", 100, 100);
        session.append(entry("a"), 90);
        session.append(entry("b"), 90);

        assertTrue(session.isTruncated());
        assertEquals(RecordingState.SEALED, session.state());
        assertEquals(180, session.estimatedBytes());
    }

    @Test
    public void testSnapshotReflectsBoundedWindow() {
        LiveRecordingSession session = new LiveRecordingSession("r", "gw", "u", 10_000, 2);
        session.append(entry("m1"), 10);
        session.append(entry("m2"), 10);
        session.append(entry("m3"), 10);

        assertEquals(2, session.entriesSnapshot().size());
        assertEquals("m2", session.entriesSnapshot().get(0).get("label"));
        assertEquals("m3", session.entriesSnapshot().get(1).get("label"));
        assertEquals(20, session.estimatedBytes());
    }
}
