/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.correlate;

import io.nop.devtools.gateway.ws.DevToolsSession;

import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 全栈关联器（plan 2597 Phase 2，flux 设计 §10.3）：以 interactionId（默认
 * {@code IContext.getTraceId()} 语义）为键记录 Java 侧服务边界 span（service /
 * durationMs / error 摘要），环形保留 + 会话增量推送 {@code correlate.span} 事件，
 * 查询面 = {@code correlate.spansQuery}。仓库无 spanId / OpenTelemetry——span
 * 即网关自记录边界段（语义对齐设计 §10.3 "Java span"）。
 */
public class TraceCorrelator {
    public static final String EVENT_CORRELATE_SPAN = "correlate.span";

    private final int capacity;
    private final Deque<Map<String, Object>> spans = new ConcurrentLinkedDeque<>();
    private final AtomicLong droppedCount = new AtomicLong();

    public TraceCorrelator(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    /** after 边界记录一条 span 并推送给会话（session 为 null 时不推送、仅记录）。 */
    public void recordSpan(DevToolsSession session, String interactionId, String service, long durationMs,
                           Throwable error, boolean degraded) {
        Map<String, Object> span = new LinkedHashMap<>();
        span.put("interactionId", interactionId);
        span.put("service", service);
        span.put("durationMs", durationMs);
        if (error != null) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("type", error.getClass().getName());
            err.put("message", String.valueOf(error.getMessage()));
            span.put("error", err);
        }
        if (degraded)
            span.put("degraded", true);
        span.put("recordedAt", System.currentTimeMillis());
        spans.addLast(span);
        while (spans.size() > capacity) {
            if (spans.pollFirst() != null)
                droppedCount.incrementAndGet();
            else
                break;
        }
        if (session != null)
            session.sendEvent(EVENT_CORRELATE_SPAN, span);
    }

    /** 按 interactionId 过滤的 span 快照（最新在后），附 dropped 计数。 */
    public Map<String, Object> snapshot(String interactionId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> span : spans) {
            if (interactionId == null || interactionId.equals(span.get("interactionId")))
                out.add(span);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("spans", out);
        result.put("droppedSpanCount", droppedCount.get());
        return result;
    }

    public long droppedCount() {
        return droppedCount.get();
    }

    public int size() {
        return spans.size();
    }
}
