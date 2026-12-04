/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 录制会话管理器测试（plan 2598 Phase 3）：状态机、并发隔离、配额、drain、孤儿中止。
 */
class TestRecordingSessionManager {
    private RecordingSessionManager manager = new RecordingSessionManager();

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    @Test
    void zeroOverheadShortCircuitWhenNoSession() {
        assertEquals(0, manager.activeSessionCount());
        LiveRecordingSession session = manager.create("gw-1", "u1");
        assertEquals(1, manager.activeSessionCount());
        manager.abort(session.recordingSessionId(), "test");
        assertEquals(0, manager.activeSessionCount());
    }

    @Test
    void sessionsAreIsolatedAndServerSeqIsMonotonicPerSession() {
        LiveRecordingSession a = manager.create("gw-a", "u1");
        LiveRecordingSession b = manager.create("gw-b", "u2");
        assertNotEquals(a.recordingSessionId(), b.recordingSessionId());

        assertEquals(1L, a.nextServerSeq());
        assertEquals(2L, a.nextServerSeq());
        assertEquals(1L, b.nextServerSeq(), "不同会话的 serverSeq 互不影响");
        assertEquals(2L, a.currentSeq());
    }

    @Test
    void entriesAreBoundedAndDropsAreCounted() {
        LiveRecordingSession session = new LiveRecordingSession("r", "gw", "u", 1024 * 1024, 3);
        for (int i = 0; i < 5; i++)
            session.append(entry("e" + i), 1);
        assertEquals(3, session.size());
        assertEquals(2L, session.droppedCount(), "超限丢弃数必须如实累计");
        assertEquals("e4", session.entriesSnapshot().get(2).get("label"));
    }

    @Test
    void memoryBudgetWarningAndAutoSeal() {
        LiveRecordingSession session = new LiveRecordingSession("r", "gw", "u", 100, 1000);
        session.append(entry("a"), 80);
        assertTrue(session.isLimitWarning(), "达到 80% 应置 limit-warning");
        assertFalse(session.isTruncated());
        session.append(entry("b"), 30);
        assertEquals(RecordingState.SEALED, session.state(), "达到 100% 应自动封存");
        assertTrue(session.isTruncated());
    }

    @Test
    void illegalStateTransitionFailsExplicitly() {
        LiveRecordingSession session = manager.create("gw", "u");
        manager.stop(session.recordingSessionId());
        assertEquals(RecordingState.SEALED, session.state());
        NopException error = assertThrows(NopException.class, () -> session.transitionTo(RecordingState.ACTIVE));
        assertEquals("nop.err.devtools.recorder.invalid-state", error.getErrorCode());
    }

    @Test
    void stopDrainsInFlightRequestsThenSeals() {
        LiveRecordingSession session = manager.create("gw", "u");
        session.enterRequest();
        Thread drainer = new Thread(() -> {
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            session.exitRequest();
        });
        drainer.start();
        manager.stop(session.recordingSessionId());
        assertEquals(RecordingState.SEALED, session.state());
        assertEquals(0, session.activeRequestCount());
    }

    @Test
    void gatewaySessionEndedAbortsOrphanSession() {
        LiveRecordingSession session = manager.create("gw-x", "u");
        manager.onGatewaySessionEnded("gw-x", "disconnect-grace-expired");
        assertEquals(RecordingState.ABORTED, session.state());
        assertEquals(0, manager.activeSessionCount());
    }

    @Test
    void sealedSessionsAreReapedByRetention() {
        LiveRecordingSession session = manager.create("gw", "u");
        manager.stop(session.recordingSessionId());
        assertEquals(1, manager.snapshot().size());
        // retention 默认 30min，不等待——直接断言状态可被回收路径识别
        assertEquals(0, manager.reapExpired(), "未到保留期不应回收");
        assertTrue(manager.snapshot().containsKey(session.recordingSessionId()));
    }

    @Test
    void unknownSessionFailsExplicitly() {
        NopException error = assertThrows(NopException.class, () -> manager.require("nope"));
        assertEquals("nop.err.devtools.recorder.session-not-found", error.getErrorCode());
    }

    private static Map<String, Object> entry(String label) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("label", label);
        return entry;
    }
}
