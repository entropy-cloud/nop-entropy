/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.util.Guard;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 触达账本会话路由（observability-analysis-fusion WI3，Plan 2636）。
 *
 * <p>按 recordingSessionId 持有各会话的 {@link TouchLedger}；采集点仅在录制上下文存在时
 * 经 {@link #ledgerFor(String)} 记账（生产常态无录制上下文，一次查找短路）。
 * 会话 SEALED/ABORTED 后由 {@link #removeSession(String)} 清理内存态（Phase 3 的
 * stop 挂点调用）。</p>
 */
public class TouchLedgerStore {
    private final int maxEntriesPerSession;
    private final Map<String, TouchLedger> ledgers = new ConcurrentHashMap<>();
    // 惰性注册的模型触达监听器（首个会话账本创建时 install，全清后 uninstall）
    private volatile RecordingModelLoadListener modelLoadListener;

    public TouchLedgerStore(int maxEntriesPerSession) {
        this.maxEntriesPerSession = Math.max(1, maxEntriesPerSession);
    }

    public void setModelLoadListener(RecordingModelLoadListener modelLoadListener) {
        this.modelLoadListener = modelLoadListener;
    }

    public java.util.Set<String> activeSessionIds() {
        return java.util.Set.copyOf(ledgers.keySet());
    }

    public boolean hasSession(String recordingSessionId) {
        return recordingSessionId != null && ledgers.containsKey(recordingSessionId);
    }

    /**
     * 会话创建即注册账本（record.start 挂点调用）：采集点此后经 hasSession 精确判定；
     * 惰性 ledgerFor 仅作为录制窗口内首次触达的兜底创建路径。
     */
    public void registerSession(String recordingSessionId) {
        Guard.notNull(recordingSessionId, "recordingSessionId");
        ledgerFor(recordingSessionId);
    }

    /**
     * 取会话账本；不存在则惰性创建（录制会话首次触达时）。sessionId 必须非空
     * （调用方由 RecordingContext 门控保证），空值显式拒绝不吞。
     */
    public TouchLedger ledgerFor(String recordingSessionId) {
        Guard.notNull(recordingSessionId, "recordingSessionId");
        TouchLedger ledger = ledgers.computeIfAbsent(recordingSessionId,
                id -> new TouchLedger(maxEntriesPerSession));
        RecordingModelLoadListener listener = this.modelLoadListener;
        if (listener != null && !listener.isInstalled())
            listener.install();
        return ledger;
    }

    /**
     * 会话 SEALED/ABORTED 后清理内存态；返回被清理的账本（持久化挂点消费后丢弃）。
     * 重复清理返回 null（幂等）。
     */
    public TouchLedger removeSession(String recordingSessionId) {
        Guard.notNull(recordingSessionId, "recordingSessionId");
        TouchLedger removed = ledgers.remove(recordingSessionId);
        RecordingModelLoadListener listener = this.modelLoadListener;
        if (listener != null && ledgers.isEmpty() && listener.isInstalled())
            listener.uninstall();
        return removed;
    }
}
