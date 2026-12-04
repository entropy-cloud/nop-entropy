/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.correlate;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 后端 span 与前端 interaction 的关联表（plan 2598 WI3，设计 §10.3 合并时间轴）。
 *
 * <p>服务端在服务调用边界记录 span（服务名、耗时、结果、异常摘要），以
 * {@code interactionId} 为键挂到前端 Log 树同名节点。关联表按会话有界保留：
 * 每 interactionId 最多 {@code maxSpansPerInteraction} 条，超出丢弃最早的并累计
 * {@code droppedSpanCount}（对应 {@code correlate.spansQuery} 结果的该字段）——
 * 面板据此如实提示"有 span 未保留"，不静默截断。
 *
 * <p>这里的实现只承载关联与查询，服务边界织入由后续 WI 调用
 * {@link #record(String, Map)}。
 */
public class SpanCorrelator {
    private final int maxSpansPerInteraction;
    private final int maxInteractions;

    private final Map<String, Deque<Map<String, Object>>> spans = new ConcurrentHashMap<>();
    private final Map<String, Integer> droppedCounts = new ConcurrentHashMap<>();
    private final Deque<String> interactionOrder = new ArrayDeque<>();

    public SpanCorrelator(int maxSpansPerInteraction, int maxInteractions) {
        this.maxSpansPerInteraction = Math.max(1, maxSpansPerInteraction);
        this.maxInteractions = Math.max(1, maxInteractions);
    }

    /** 记录一条后端 span（失败/超时摘要保留，便于合并时间轴归因）。 */
    public void record(String interactionId, Map<String, Object> span) {
        if (interactionId == null || interactionId.isEmpty())
            return;
        Deque<Map<String, Object>> queue = spans.get(interactionId);
        if (queue == null) {
            evictInteractionsIfNeeded();
            queue = new ArrayDeque<>();
            Deque<Map<String, Object>> existing = spans.putIfAbsent(interactionId, queue);
            if (existing != null) {
                queue = existing;
            } else {
                synchronized (interactionOrder) {
                    interactionOrder.addLast(interactionId);
                }
            }
        }
        synchronized (queue) {
            if (queue.size() >= maxSpansPerInteraction) {
                queue.pollFirst();
                droppedCounts.merge(interactionId, 1, Integer::sum);
            }
            queue.addLast(new LinkedHashMap<>(span));
        }
    }

    /**
     * 查询某 interaction 的后端 span。{@code interactionId} 为 null 时返回全部已保留
     * span（前端时间轴初始化时拉取）。返回值总是包含 {@code droppedSpanCount}。
     */
    public Map<String, Object> query(String interactionId, int limit) {
        List<Map<String, Object>> result = new ArrayList<>();
        int dropped = 0;
        if (interactionId == null || interactionId.isEmpty()) {
            for (Map.Entry<String, Deque<Map<String, Object>>> entry : spans.entrySet()) {
                appendBounded(entry.getValue(), entry.getKey(), result, limit);
                dropped += droppedCounts.getOrDefault(entry.getKey(), 0);
            }
        } else {
            Deque<Map<String, Object>> queue = spans.get(interactionId);
            if (queue != null)
                appendBounded(queue, interactionId, result, limit);
            dropped = droppedCounts.getOrDefault(interactionId, 0);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("spans", result);
        payload.put("droppedSpanCount", dropped);
        return payload;
    }

    public void clear() {
        spans.clear();
        droppedCounts.clear();
        synchronized (interactionOrder) {
            interactionOrder.clear();
        }
    }

    private void appendBounded(Deque<Map<String, Object>> queue, String interactionId,
                               List<Map<String, Object>> target, int limit) {
        synchronized (queue) {
            for (Map<String, Object> span : queue) {
                if (limit > 0 && target.size() >= limit)
                    return;
                Map<String, Object> copy = new LinkedHashMap<>(span);
                copy.putIfAbsent("interactionId", interactionId);
                target.add(copy);
            }
        }
    }

    private void evictInteractionsIfNeeded() {
        synchronized (interactionOrder) {
            while (interactionOrder.size() >= maxInteractions) {
                String evicted = interactionOrder.pollFirst();
                if (evicted == null)
                    break;
                spans.remove(evicted);
                droppedCounts.remove(evicted);
            }
        }
    }
}
