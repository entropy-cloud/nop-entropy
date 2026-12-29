/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.IContext;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一次请求内的录制上下文（plan 2598 Phase 3）。由 {@link RecordingHttpServerFilter}
 * 以 {@link RecordingConstants#ATTR_RECORDING_CONTEXT} 键写入 {@link IContext} 属性槽，
 * 下游采集点（operation invoker / graphql logger / orm collector / var collector /
 * dao metrics wrapper）统一经 {@link #from(IContext)} 读取并按 recordingSessionId 精确路由。
 *
 * <p>所有写会话动作经 {@link #append} 做防御性隔离——录制故障绝不中断业务。
 */
public final class RecordingContext {
    private final LiveRecordingSession session;
    /** 交互级因果键（请求头 nop-interaction-id；SpanCorrelator 归集键）。 */
    private final String interactionId;
    /** 请求级因果键（请求头 nop-id = 前端 requestInstanceId）。 */
    private final String requestId;
    /** R2.2（plan 2716）：客户端会话内单调序（请求头 nop-client-seq）；未携带为 null。 */
    private final Long clientSeq;
    private final AtomicLong childSeq = new AtomicLong();
    private final Map<String, Object> collectorState = new ConcurrentHashMap<>();
    private final Set<String> createdRows = ConcurrentHashMap.newKeySet();
    private final Map<String, Map<String, Object>> beforeImages = new ConcurrentHashMap<>();

    public RecordingContext(LiveRecordingSession session) {
        this(session, null, null, null);
    }

    /**
     * 当前线程的录制上下文（observability-analysis-fusion WI3，Plan 2636）：跨包采集点
     * （如 ledger 子包）的单一公共访问点，委托包内 {@code RecordingSlots} 属性槽读取。
     * 无上下文（生产常态）返回 null。
     */
    public static RecordingContext current() {
        return RecordingSlots.currentRecordingContext();
    }

    public RecordingContext(LiveRecordingSession session, String interactionId, String requestId) {
        this(session, interactionId, requestId, null);
    }

    public RecordingContext(LiveRecordingSession session, String interactionId, String requestId, Long clientSeq) {
        this.session = session;
        this.interactionId = interactionId;
        this.requestId = requestId;
        this.clientSeq = clientSeq;
    }

    /** 客户端会话内单调序；请求未携带时为 null。 */
    public Long clientSeq() {
        return clientSeq;
    }

    public LiveRecordingSession session() {
        return session;
    }

    public String recordingSessionId() {
        return session.recordingSessionId();
    }

    /** 交互级因果键；请求未携带时为 null（span 归集零动作）。 */
    public String interactionId() {
        return interactionId;
    }

    /** 请求级因果键（nop-id 头值）；请求未携带时为 null，禁止调用方兜底生成。 */
    public String requestId() {
        return requestId;
    }

    /** 请求内子序号（spanId 生成依据），会话内 serverSeq 仍由 session 单调保证。 */
    public long nextChildSeq() {
        return childSeq.incrementAndGet();
    }

    /** 采集器私有状态槽（标量值），按键隔离（FT3.1：最近一次 ORM 写绑定的事务标识）。 */
    public void setCollectorValue(String key, Object value) {
        collectorState.put(key, value);
    }

    /** 读取标量状态槽（与 {@link #attribute} 的 Map 槽分离）。 */
    public Object collectorValue(String key) {
        return collectorState.get(key);
    }

    /** 采集器私有状态槽（如事务缓冲），按键隔离。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> attribute(String key) {
        return (Map<String, Object>) collectorState.computeIfAbsent(key,
                k -> new ConcurrentHashMap<String, Object>());
    }

    public void markCreatedRow(String rowKey) {
        createdRows.add(rowKey);
    }

    public boolean isCreatedRow(String rowKey) {
        return createdRows.contains(rowKey);
    }

    /** 按列 putIfAbsent 合并 Before-Image，避免同请求多次读覆盖首次采集值。 */
    public void mergeBeforeImage(String rowKey, Map<String, Object> columns) {
        Map<String, Object> image = beforeImages.computeIfAbsent(rowKey, k -> new ConcurrentHashMap<>());
        for (Map.Entry<String, Object> entry : columns.entrySet())
            image.putIfAbsent(entry.getKey(), entry.getValue());
    }

    public Map<String, Object> takeBeforeImage(String rowKey) {
        Map<String, Object> image = beforeImages.remove(rowKey);
        return image == null ? null : new LinkedHashMap<>(image);
    }

    /**
     * 请求结束时通知所有请求级采集缓冲收尾（如无事务 pending 缓冲的丢弃处理）。
     * 由 {@link RecordingHttpServerFilter} 在 finish 阶段调用。
     */
    public void completeRequest() {
        for (Object value : collectorState.values()) {
            if (!(value instanceof Map))
                continue;
            for (Object inner : ((Map<?, ?>) value).values()) {
                if (inner instanceof RequestScopedCollector)
                    ((RequestScopedCollector) inner).onRequestComplete();
            }
        }
        collectorState.clear();
        beforeImages.clear();
    }

    /**
     * 防御性追加录制条目：任何录制内部故障只累计丢弃计数，绝不向业务抛出。
     */
    public void append(Map<String, Object> entry) {
        try {
            session.append(entry, estimateSize(entry));
        } catch (Throwable e) {
            // 防御性隔离：录制失败不影响业务请求
        }
    }

    private static long estimateSize(Map<String, Object> entry) {
        long total = 32;
        for (Map.Entry<String, Object> entry2 : entry.entrySet()) {
            Object value = entry2.getValue();
            total += entry2.getKey().length() + 8 + (value == null ? 4 : String.valueOf(value).length());
        }
        return total;
    }

    /** 请求级采集缓冲收尾协议。 */
    interface RequestScopedCollector {
        void onRequestComplete();
    }
}
