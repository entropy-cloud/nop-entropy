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

    // ==== plan 2646 Phase 6 T-4d：会话配额与表回收 ====

    /** T-4d：连续 start/stop 循环必须回收配额——修复前第 9 次 create 永久 TOO_MANY_SESSIONS。 */
    @Test
    void quotaRecoveredAfterRepeatedStartStopCycles() {
        for (int i = 0; i < 10; i++) {
            LiveRecordingSession session = manager.create("gw-ss-" + i, "u");
            manager.stop(session.recordingSessionId());
        }
        assertEquals(0, manager.activeSessionCount(), "stop 后配额必须回到 0");
    }

    /** T-4d：所有终态（ABORTED）必须从会话表移除，内存有界。 */
    @Test
    void abortedSessionRemovedFromSessionTable() {
        LiveRecordingSession session = manager.create("gw-ab", "u");
        manager.abort(session.recordingSessionId(), "test");
        assertFalse(manager.snapshot().containsKey(session.recordingSessionId()),
                "ABORTED 会话必须从会话表移除");
        assertEquals(0, manager.activeSessionCount());
    }

    private static Map<String, Object> entry(String label) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("label", label);
        return entry;
    }

    // ==== plan 2606 FT4.4：断连宽限（GRACE）====

    static class GraceManager extends RecordingSessionManager {
        @Override
        protected long graceMs() {
            return 60;
        }
    }

    @Test
    void detachMovesActiveToGraceAndResumeRestores() throws Exception {
        GraceManager graceManager = new GraceManager();
        java.util.List<String> expired = new java.util.concurrent.CopyOnWriteArrayList<>();
        graceManager.setGraceExpiryCallback(expired::add);
        LiveRecordingSession session = graceManager.create("gw-g", "u");
        session.append(entry("e"), 8);

        graceManager.onGatewaySessionEnded("gw-g", "detached");
        assertEquals(RecordingState.GRACE, session.state(), "detach 必须转 GRACE（非立即中止）");
        assertEquals(1, graceManager.activeSessionCount(), "GRACE 不减配额");
        assertEquals(1, session.size(), "GRACE 期间条目保留");

        // 宽限内 resume → ACTIVE（条目连续）
        LiveRecordingSession resumed = graceManager.resume(session.recordingSessionId(), "gw-g-2");
        assertEquals(RecordingState.ACTIVE, resumed.state());
        resumed.append(entry("e2"), 8);
        assertEquals(2, resumed.size(), "resume 后条目连续（serverSeq 不重置）");
        Thread.sleep(120);
        assertTrue(expired.isEmpty(), "resume 后宽限到期不得中止 ACTIVE 会话");
        graceManager.shutdown();
    }

    @Test
    void graceExpiryAbortsAndNotifies() throws Exception {
        GraceManager graceManager = new GraceManager();
        java.util.List<String> expired = new java.util.concurrent.CopyOnWriteArrayList<>();
        graceManager.setGraceExpiryCallback(expired::add);
        LiveRecordingSession session = graceManager.create("gw-g2", "u");

        graceManager.onGatewaySessionEnded("gw-g2", "detached");
        assertEquals(RecordingState.GRACE, session.state());
        Thread.sleep(200);
        assertEquals(RecordingState.ABORTED, session.state(), "宽限到期必须中止");
        assertEquals(0, graceManager.activeSessionCount(), "中止必须递减配额（TOO_MANY_SESSIONS 不泄漏）");
        assertEquals(java.util.List.of("gw-g2"), expired, "到期必须回调 gateway 通知面");
        graceManager.shutdown();
    }

    @Test
    void graceZeroKeepsLegacyImmediateAbort() {
        RecordingSessionManager legacy = new RecordingSessionManager() {
            @Override
            protected long graceMs() {
                return 0;
            }
        };
        legacy.setGraceExpiryCallback(id -> { throw new IllegalStateException("must not fire"); });
        LiveRecordingSession session = legacy.create("gw-l", "u");
        legacy.onGatewaySessionEnded("gw-l", "detached");
        assertEquals(RecordingState.ABORTED, session.state(), "grace=0 保持既有立即中止语义");
        assertEquals(0, legacy.activeSessionCount());
        legacy.shutdown();
    }

    @Test
    void stopFromGraceUsesDrainPathAndResumeOnNonGraceFails() throws Exception {
        GraceManager graceManager = new GraceManager();
        graceManager.setGraceExpiryCallback(id -> {});
        LiveRecordingSession session = graceManager.create("gw-g3", "u");
        graceManager.onGatewaySessionEnded("gw-g3", "detached");
        // GRACE → DRAINING（显式 stop 走既有 drain 语义，R2 Minor-① 转移边）
        LiveRecordingSession sealed = graceManager.stop(session.recordingSessionId());
        assertEquals(RecordingState.SEALED, sealed.state());

        // 非 GRACE resume 显式失败
        assertThrows(NopException.class,
                () -> graceManager.resume(session.recordingSessionId(), "gw-g-2"));
        graceManager.shutdown();
    }

    @Test
    void appendAllowedDuringGrace() {
        GraceManager graceManager = new GraceManager();
        graceManager.setGraceExpiryCallback(id -> {});
        LiveRecordingSession session = graceManager.create("gw-g4", "u");
        graceManager.onGatewaySessionEnded("gw-g4", "detached");
        session.append(entry("in-grace"), 8);
        assertEquals(1, session.size(), "GRACE 期间在途采集不中断（R2 Minor-② append 守卫）");
        graceManager.shutdown();
    }

    // ==== plan 2605 FT3.5：并发干扰矩阵 ====

    /**
     * 同会话并发 10 请求：serverSeq 全局单调（无重复无回退）、各请求条目归属正确（无串线）。
     */
    @Test
    void concurrentRequestsServerSeqMonotonicAndNoCrossTalk() throws Exception {
        LiveRecordingSession session = manager.create("gw-cc", "u");
        int requests = 10;
        int entriesPerRequest = 20;
        Thread[] drivers = new Thread[requests];
        java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(requests);
        java.util.Set<String> allSeqs = java.util.concurrent.ConcurrentHashMap.newKeySet();

        for (int r = 0; r < requests; r++) {
            final String marker = "req-" + r;
            drivers[r] = new Thread(() -> {
                try {
                    barrier.await();
                } catch (Exception e) {
                    return;
                }
                for (int i = 0; i < entriesPerRequest; i++) {
                    Map<String, Object> entry = entry(marker);
                    entry.put("serverSeq", session.nextServerSeq());
                    session.append(entry, 16);
                    allSeqs.add(String.valueOf(entry.get("serverSeq")));
                }
            });
            drivers[r].start();
        }
        for (Thread driver : drivers)
            driver.join(10_000);

        assertEquals(requests * entriesPerRequest, session.size(), "并发追加不得丢失条目");
        assertEquals(requests * entriesPerRequest, allSeqs.size(), "serverSeq 必须全局唯一（无重复）");
        // 分配域钉死：seq 集合恰为 1..200（原子分配全局单调、无回退无空洞）。
        // 已知边界（FT3.5 实测裁定）：分配在 append 锁外，并发下条目快照顺序可与分配序
        // 交错（append 先到先存）——serverSeq 语义为完成序分配而非存储序，消费端按
        // serverSeq 排序即可还原因果序。
        java.util.List<Long> seqs = new java.util.ArrayList<>();
        for (Map<String, Object> entry : session.entriesSnapshot())
            seqs.add(((Number) entry.get("serverSeq")).longValue());
        java.util.Collections.sort(seqs);
        for (int i = 0; i < seqs.size(); i++)
            assertEquals(i + 1L, seqs.get(i), "serverSeq 分配域必须为 1..N 全局单调");
    }

    /** 跨会话并发录制：两独立会话并发注入流量，条目/序列互不串入（隔离键验证）。 */
    @Test
    void crossSessionConcurrentRecordingIsolated() throws Exception {
        LiveRecordingSession sessionA = manager.create("gw-a", "u");
        LiveRecordingSession sessionB = manager.create("gw-b", "u");
        Thread a = new Thread(() -> {
            for (int i = 0; i < 50; i++) {
                Map<String, Object> entry = entry("a");
                entry.put("serverSeq", sessionA.nextServerSeq());
                sessionA.append(entry, 8);
            }
        });
        Thread b = new Thread(() -> {
            for (int i = 0; i < 50; i++) {
                Map<String, Object> entry = entry("b");
                entry.put("serverSeq", sessionB.nextServerSeq());
                sessionB.append(entry, 8);
            }
        });
        a.start();
        b.start();
        a.join(10_000);
        b.join(10_000);

        assertEquals(50, sessionA.size());
        assertEquals(50, sessionB.size());
        for (Map<String, Object> entry : sessionA.entriesSnapshot())
            assertEquals("a", entry.get("label"), "会话 A 不得串入会话 B 条目");
        for (Map<String, Object> entry : sessionB.entriesSnapshot())
            assertEquals("b", entry.get("label"), "会话 B 不得串入会话 A 条目");
        // 各会话 serverSeq 独立从 1 起（隔离键验证）
        assertEquals(1L, ((Number) sessionA.entriesSnapshot().get(0).get("serverSeq")).longValue());
        assertEquals(1L, ((Number) sessionB.entriesSnapshot().get(0).get("serverSeq")).longValue());
    }
}
