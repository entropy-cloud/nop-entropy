/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 拦截改参审计环（plan 2597 Phase 2）：记录每次 modify / shortCircuit 决议（含
 * 超时 degraded 与 M3 非 Map 目标降级），环形上限配置化、溢出丢弃计数。查询面 =
 * {@code intercept.auditQuery}（WS handler 路由）。
 */
public class InterceptAuditRing {
    private final int capacity;
    private final Deque<Map<String, Object>> entries = new ConcurrentLinkedDeque<>();
    private final AtomicLong droppedCount = new AtomicLong();
    private final AtomicLong sequence = new AtomicLong();

    public InterceptAuditRing(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    /** 记录一条审计事件（时间戳 / 序号由本环填充，其余字段由调用方给定）。 */
    public void record(Map<String, Object> entry) {
        Map<String, Object> copy = new LinkedHashMap<>(entry);
        copy.put("seq", sequence.incrementAndGet());
        copy.put("recordedAt", System.currentTimeMillis());
        entries.addLast(copy);
        while (entries.size() > capacity) {
            if (entries.pollFirst() != null)
                droppedCount.incrementAndGet();
            else
                break;
        }
    }

    /** 快照（最新在后），附 dropped 计数。 */
    public Map<String, Object> snapshot() {
        List<Map<String, Object>> out = new ArrayList<>(entries);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entries", out);
        result.put("droppedAuditCount", droppedCount.get());
        return result;
    }

    public long droppedCount() {
        return droppedCount.get();
    }

    public int size() {
        return entries.size();
    }
}
