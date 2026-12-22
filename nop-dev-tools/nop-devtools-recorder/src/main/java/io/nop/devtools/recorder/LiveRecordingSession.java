/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.exceptions.NopException;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static io.nop.devtools.recorder.NopRecorderErrors.ERR_DEVTOOLS_RECORDER_INVALID_STATE;

/**
 * 单次录制会话（plan 2598 Phase 3）：状态机 + 有界事件缓冲 + 配额监控。
 *
 * <p>并发模型：多会话各自独立，{@link #serverSeq} 在会话内单调递增（跨会话无需全局序）；
 * 事件缓冲有界，超限丢弃最早条目并累计 {@code droppedCount}——审计缺口如实上报，
 * 不静默截断。内存预算达到 80% 置 {@code limitWarning}，100% 自动封存并置
 * {@code truncated}。
 */
public class LiveRecordingSession {
    private final String recordingSessionId;
    private volatile String gatewaySessionId;
    private final String ownerUserId;
    private final long memoryBudgetBytes;
    private final int maxEntries;

    private volatile RecordingState state = RecordingState.ACTIVE;
    private final AtomicLong serverSeq = new AtomicLong();
    private final AtomicInteger activeRequestCount = new AtomicInteger();
    private final AtomicLong estimatedBytes = new AtomicLong();
    private final AtomicLong droppedCount = new AtomicLong();
    private volatile boolean limitWarning;
    private volatile boolean truncated;
    private volatile long sealedAt;
    private final long createdAt = System.currentTimeMillis();

    private final ArrayDeque<BufferEntry> entries = new ArrayDeque<>();
    private final Map<String, Object> metadata = new LinkedHashMap<>();

    /** 缓冲条目及其字节数估算（丢弃最早条目时同步回减预算，保持「当前占用」语义）。 */
    private record BufferEntry(Map<String, Object> map, long sizeBytes) {
    }

    public LiveRecordingSession(String recordingSessionId, String gatewaySessionId, String ownerUserId,
                                long memoryBudgetBytes, int maxEntries) {
        this.recordingSessionId = recordingSessionId;
        this.gatewaySessionId = gatewaySessionId;
        this.ownerUserId = ownerUserId;
        this.memoryBudgetBytes = Math.max(1L, memoryBudgetBytes);
        this.maxEntries = Math.max(1, maxEntries);
    }

    public String recordingSessionId() {
        return recordingSessionId;
    }

    public String gatewaySessionId() {
        return gatewaySessionId;
    }

    public String ownerUserId() {
        return ownerUserId;
    }

    /** FT4.4：宽限内 resume 后重绑发起 WS 会话（后续 capture.upload/通知按新会话解析）。 */
    public void rebindGateway(String newGatewaySessionId) {
        this.gatewaySessionId = newGatewaySessionId;
    }

    public long createdAt() {
        return createdAt;
    }

    public RecordingState state() {
        return state;
    }

    public long nextServerSeq() {
        return serverSeq.incrementAndGet();
    }

    public long currentSeq() {
        return serverSeq.get();
    }

    public int activeRequestCount() {
        return activeRequestCount.get();
    }

    public boolean isLimitWarning() {
        return limitWarning;
    }

    public boolean isTruncated() {
        return truncated;
    }

    public long droppedCount() {
        return droppedCount.get();
    }

    /** 当前缓冲估算字节数（「当前占用」语义：丢弃条目时同步回减）。 */
    public long estimatedBytes() {
        return estimatedBytes.get();
    }

    public void setMetadata(String key, Object value) {
        metadata.put(key, value);
    }

    public Map<String, Object> metadata() {
        return new LinkedHashMap<>(metadata);
    }

    /** 在途请求计数（drain 语义依据）。 */
    public void enterRequest() {
        activeRequestCount.incrementAndGet();
    }

    public void exitRequest() {
        activeRequestCount.updateAndGet(current -> current > 0 ? current - 1 : 0);
    }

    /**
     * 追加一条录制条目。超条目上限丢弃最早并累计 {@code droppedCount}；
     * 超内存预算 80% 置 {@code limitWarning}，100% 自动封存并置 {@code truncated}。
     */
    public synchronized void append(Map<String, Object> entry, long estimatedSize) {
        if (state != RecordingState.ACTIVE && state != RecordingState.DRAINING
                && state != RecordingState.GRACE)
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE)
                    .param("recordingSessionId", recordingSessionId).param("state", state.name());

        if (entries.size() >= maxEntries) {
            BufferEntry evicted = entries.removeFirst();
            estimatedBytes.addAndGet(-evicted.sizeBytes());
            droppedCount.incrementAndGet();
        }
        long size = Math.max(0L, estimatedSize);
        entries.addLast(new BufferEntry(new LinkedHashMap<>(entry), size));

        long total = estimatedBytes.addAndGet(size);
        double ratio = (double) total / memoryBudgetBytes;
        if (ratio >= 0.8)
            limitWarning = true;
        if (ratio >= 1.0) {
            truncated = true;
            transitionTo(RecordingState.SEALED);
        }
    }

    public synchronized List<Map<String, Object>> entriesSnapshot() {
        List<Map<String, Object>> copy = new ArrayList<>(entries.size());
        for (BufferEntry buffered : entries)
            copy.add(new LinkedHashMap<>(buffered.map()));
        return copy;
    }

    public synchronized int size() {
        return entries.size();
    }

    public long sealedAt() {
        return sealedAt;
    }

    /** 状态迁移；非法迁移抛显式错误。 */
    public synchronized void transitionTo(RecordingState target) {
        RecordingState current = state;
        if (current == target)
            return;
        if (!current.canTransitionTo(target))
            throw new NopException(ERR_DEVTOOLS_RECORDER_INVALID_STATE)
                    .param("recordingSessionId", recordingSessionId).param("state", current.name())
                    .param("target", target.name());
        state = target;
        if (target == RecordingState.SEALED)
            sealedAt = System.currentTimeMillis();
    }

    public Map<String, Object> statusPayload() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("recordingSessionId", recordingSessionId);
        status.put("state", state.name());
        status.put("currentSeq", serverSeq.get());
        status.put("entryCount", size());
        status.put("droppedCount", droppedCount.get());
        status.put("activeRequestCount", activeRequestCount.get());
        status.put("limitWarning", limitWarning);
        status.put("truncated", truncated);
        status.put("createdAt", createdAt);
        status.put("sealedAt", sealedAt);
        return status;
    }
}
