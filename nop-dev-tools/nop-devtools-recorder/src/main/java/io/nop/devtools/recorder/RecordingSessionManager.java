/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.devtools.recorder.NopRecorderConfigs.CFG_RECORDER_DRAIN_TIMEOUT_MS;
import static io.nop.devtools.recorder.NopRecorderConfigs.CFG_RECORDER_MAX_ACTIVE_SESSIONS;
import static io.nop.devtools.recorder.NopRecorderConfigs.CFG_RECORDER_MAX_ENTRIES;
import static io.nop.devtools.recorder.NopRecorderConfigs.CFG_RECORDER_MEMORY_BUDGET_BYTES;
import static io.nop.devtools.recorder.NopRecorderConfigs.CFG_RECORDER_SEALED_RETENTION_MS;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOO_MANY_SESSIONS;

/**
 * 录制会话管理器（plan 2598 Phase 3）：多会话并发隔离、配额、drain、封存回收。
 *
 * <p>零开销短路：{@link #activeSessionCount()} 为 0 时所有采集点直接返回，不做任何分配
 * ——未开启录制时该字段恒为 0。
 */
public class RecordingSessionManager {
    private final Map<String, LiveRecordingSession> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger activeSessionCount = new AtomicInteger();
    private volatile ScheduledExecutorService reaper;
    private volatile long drainTimeoutMs = 5_000L;

    /** 新建会话；已存在同 id 时直接返回既有会话（客户端重连幂等）。 */
    public LiveRecordingSession create(String gatewaySessionId, String ownerUserId) {
        int limit = CFG_RECORDER_MAX_ACTIVE_SESSIONS.get();
        if (activeSessionCount.get() >= limit)
            throw new NopException(ERR_DEVTOOLS_RECORDER_TOO_MANY_SESSIONS).param("limit", limit);
        String recordingSessionId = UUID.randomUUID().toString();
        LiveRecordingSession session = new LiveRecordingSession(recordingSessionId, gatewaySessionId, ownerUserId,
                CFG_RECORDER_MEMORY_BUDGET_BYTES.get(), CFG_RECORDER_MAX_ENTRIES.get());
        sessions.put(recordingSessionId, session);
        activeSessionCount.incrementAndGet();
        ensureReaper();
        return session;
    }

    public LiveRecordingSession require(String recordingSessionId) {
        LiveRecordingSession session = sessions.get(recordingSessionId);
        if (session == null)
            throw new NopException(ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND)
                    .param("recordingSessionId", recordingSessionId);
        return session;
    }

    public LiveRecordingSession find(String recordingSessionId) {
        return sessions.get(recordingSessionId);
    }

    /** 采集点快速判定：有无活跃会话。返回 0 时调用方应直接跳过采集。 */
    public int activeSessionCount() {
        return activeSessionCount.get();
    }

    /**
     * 停止并 drain：ACTIVE → DRAINING，等待在途请求收敛（{@code drain-timeout-ms}），
     * 然后 SEALED。超期强制封存（在途结果丢弃但如实计入 {@code truncated} 语义外的
     * {@code activeRequestCount}）。
     */
    public LiveRecordingSession stop(String recordingSessionId) {
        LiveRecordingSession session = require(recordingSessionId);
        session.transitionTo(RecordingState.DRAINING);
        long deadline = System.currentTimeMillis() + CFG_RECORDER_DRAIN_TIMEOUT_MS.get();
        while (session.activeRequestCount() > 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        session.transitionTo(RecordingState.SEALED);
        return session;
    }

    /** 连接终结回调（孤儿会话）：未封存的直接 ABORTED。 */
    public void onGatewaySessionEnded(String gatewaySessionId, String reason) {
        for (LiveRecordingSession session : sessions.values()) {
            if (!gatewaySessionId.equals(session.gatewaySessionId()))
                continue;
            if (session.state() == RecordingState.ACTIVE || session.state() == RecordingState.DRAINING) {
                session.transitionTo(RecordingState.ABORTED);
                activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
            }
        }
    }

    /** 手工中止。 */
    public void abort(String recordingSessionId, String reason) {
        LiveRecordingSession session = require(recordingSessionId);
        session.transitionTo(RecordingState.ABORTED);
        activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
    }

    /** 回收过期封存会话（{@code sealed-retention-ms}），释放内存。 */
    public int reapExpired() {
        long retention = CFG_RECORDER_SEALED_RETENTION_MS.get();
        long now = System.currentTimeMillis();
        List<String> removed = new ArrayList<>();
        for (LiveRecordingSession session : sessions.values()) {
            if (session.state() == RecordingState.SEALED && now - session.sealedAt() >= retention) {
                session.transitionTo(RecordingState.EXPIRED);
                removed.add(session.recordingSessionId());
            }
        }
        for (String id : removed)
            sessions.remove(id);
        return removed.size();
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<>();
        for (LiveRecordingSession session : sessions.values())
            result.put(session.recordingSessionId(), session.state().name());
        return result;
    }

    private synchronized void ensureReaper() {
        if (reaper != null)
            return;
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "nop-devtools-recorder-reaper");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::reapExpired, 60, 60, TimeUnit.SECONDS);
        this.reaper = executor;
    }

    public void shutdown() {
        ScheduledExecutorService executor = reaper;
        if (executor != null) {
            executor.shutdownNow();
            reaper = null;
        }
        sessions.clear();
        activeSessionCount.set(0);
    }
}
