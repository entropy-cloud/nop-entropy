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
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_INVALID_STATE;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_SESSION_NOT_FOUND;
import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOO_MANY_SESSIONS;

/**
 * 录制会话管理器（plan 2598 Phase 3）：多会话并发隔离、配额、drain、封存回收。
 *
 * <p>零开销短路：{@link #activeSessionCount()} 为 0 时所有采集点直接返回，不做任何分配
 * ——未开启录制时该字段恒为 0。配额语义（plan 2646 T-4d）：计数 = 仍在录制中的会话
 * （ACTIVE/DRAINING/GRACE）；所有进入终态（SEALED/ABORTED/EXPORTED/EXPIRED）的路径
 * 必须递减配额并（除 SEALED 外）从 {@code sessions} 表移除——SEALED 保留在表中供
 * export 读取，由 reaper 按保留期回收或 export→EXPORTED 时移除。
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
        // T-4d：SEALED 已不在录制中，配额必须回收（会话保留在表中供 export/reaper）
        activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
        return session;
    }

    /** 连接终结回调（孤儿会话）：grace=0 时未封存的直接 ABORTED（既有语义）；宽限开启时转 GRACE（FT4.4）。 */
    public void onGatewaySessionEnded(String gatewaySessionId, String reason) {
        if ("detached".equals(reason) && graceExpiryCallback != null) {
            detachToGrace(gatewaySessionId);
            return;
        }
        for (LiveRecordingSession session : sessions.values()) {
            if (!gatewaySessionId.equals(session.gatewaySessionId()))
                continue;
            if (session.state() == RecordingState.ACTIVE || session.state() == RecordingState.DRAINING) {
                session.transitionTo(RecordingState.ABORTED);
                activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
                sessions.remove(session.recordingSessionId(), session);
            }
        }
    }

    /**
     * FT4.4（plan 2606）：detach 宽限——ACTIVE 会话转 GRACE 并调度宽限到期中止；
     * 到期回调（{@code graceExpiryCallback}，gateway 侧通知面）触发后走 abort
     * （同步递减 activeSessionCount，TOO_MANY_SESSIONS 配额不泄漏）。
     */
    protected long graceMs() {
        return NopRecorderConfigs.CFG_DETACH_GRACE_MS.get();
    }

    private void detachToGrace(String gatewaySessionId) {
        long graceMs = graceMs();
        for (LiveRecordingSession session : sessions.values()) {
            if (!gatewaySessionId.equals(session.gatewaySessionId()))
                continue;
            if (session.state() != RecordingState.ACTIVE)
                continue;
            if (graceMs <= 0) {
                session.transitionTo(RecordingState.ABORTED);
                activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
                sessions.remove(session.recordingSessionId(), session);
                continue;
            }
            session.transitionTo(RecordingState.GRACE);
            ensureReaper();
            reaper.schedule(() -> {
                if (session.state() == RecordingState.GRACE) {
                    session.transitionTo(RecordingState.ABORTED);
                    activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
                    sessions.remove(session.recordingSessionId(), session);
                    if (graceExpiryCallback != null) {
                        try {
                            graceExpiryCallback.accept(gatewaySessionId);
                        } catch (Throwable e) {
                            // 通知失败不影响中止语义
                        }
                    }
                }
            }, graceMs, TimeUnit.MILLISECONDS);
        }
    }

    /** FT4.4：宽限内恢复（GRACE → ACTIVE，条目连续；重绑发起 WS 会话；非 GRACE 显式失败）。 */
    public LiveRecordingSession resume(String recordingSessionId, String newGatewaySessionId) {
        LiveRecordingSession session = require(recordingSessionId);
        // R2.2（plan 2716 / 真宿主演练发现）：resume 是 GRACE 专属路径。原实现
        // transitionTo(ACTIVE) 对 ACTIVE→ACTIVE 静默 no-op 并重绑 WS 会话——持有
        // recordingSessionId 的任意连接可中途劫持录制会话，且违反"非 GRACE 显式失败"
        // 的 FT4.4 契约。
        if (session.state() != RecordingState.GRACE)
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE)
                    .param("recordingSessionId", recordingSessionId)
                    .param("state", session.state().name());
        session.transitionTo(RecordingState.ACTIVE);
        session.rebindGateway(newGatewaySessionId);
        return session;
    }

    /** FT4.4：宽限到期通知面（gateway 侧注入；null 时 detach 保持既有立即中止语义）。 */
    public void setGraceExpiryCallback(java.util.function.Consumer<String> callback) {
        this.graceExpiryCallback = callback;
    }

    private volatile java.util.function.Consumer<String> graceExpiryCallback;

    /** 手工中止。 */
    public void abort(String recordingSessionId, String reason) {
        LiveRecordingSession session = require(recordingSessionId);
        session.transitionTo(RecordingState.ABORTED);
        activeSessionCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
        sessions.remove(session.recordingSessionId(), session);
    }

    /** 导出完成（EXPORTED）或其它已终结会话的表移除；配额已在进入终态时回收。 */
    public void discard(String recordingSessionId) {
        LiveRecordingSession session = sessions.get(recordingSessionId);
        if (session == null)
            return;
        RecordingState state = session.state();
        if (state == RecordingState.ABORTED || state == RecordingState.EXPORTED
                || state == RecordingState.EXPIRED || state == RecordingState.SEALED)
            sessions.remove(recordingSessionId, session);
    }

    /** 回收过期封存会话（{@code sealed-retention-ms}）及全部残留终态会话，释放内存。 */
    public int reapExpired() {
        long retention = CFG_RECORDER_SEALED_RETENTION_MS.get();
        long now = System.currentTimeMillis();
        List<String> removed = new ArrayList<>();
        for (LiveRecordingSession session : sessions.values()) {
            RecordingState state = session.state();
            boolean terminal = state == RecordingState.ABORTED || state == RecordingState.EXPORTED
                    || state == RecordingState.EXPIRED;
            boolean sealedAged = state == RecordingState.SEALED
                    && now - session.sealedAt() >= retention;
            if (terminal || sealedAged) {
                if (sealedAged)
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
