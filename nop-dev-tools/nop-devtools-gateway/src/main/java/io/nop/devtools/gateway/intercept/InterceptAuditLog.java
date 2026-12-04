/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 拦截审计日志（plan 2598 WI3，M0 {@code intercept.auditQuery}）。
 *
 * <p>记录每个拦截帧的判定结论（continue / modify / shortCircuit / timeout-degraded）
 * 及发起会话，供发布审计与问题回溯。有界环形保留：超限丢弃最早条目并累计
 * {@code droppedAuditCount}，查询结果如实返回该计数——审计缺口不能被静默隐藏。
 */
public class InterceptAuditLog {
    private final int capacity;
    private final List<Map<String, Object>> entries = new ArrayList<>();
    private long dropped;

    public InterceptAuditLog(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    /** 记录一次拦截判定。 */
    public synchronized void record(String sessionId, String eventId, String service, String phase,
                                    String decision, String reason, long durationMs) {
        if (entries.size() >= capacity) {
            entries.remove(0);
            dropped++;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("eventId", eventId);
        entry.put("sessionId", sessionId);
        entry.put("service", service);
        entry.put("phase", phase);
        entry.put("decision", decision);
        if (reason != null)
            entry.put("reason", reason);
        entry.put("durationMs", durationMs);
        entry.put("recordedAt", System.currentTimeMillis());
        entries.add(entry);
    }

    /** 查询审计条目（最新在前），返回 {@code entries} + {@code droppedAuditCount}。 */
    public synchronized Map<String, Object> query(int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (limit > 0 && result.size() >= limit)
                break;
            result.add(new LinkedHashMap<>(entries.get(i)));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("entries", result);
        payload.put("droppedAuditCount", dropped);
        return payload;
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized void clear() {
        entries.clear();
        dropped = 0;
    }
}
