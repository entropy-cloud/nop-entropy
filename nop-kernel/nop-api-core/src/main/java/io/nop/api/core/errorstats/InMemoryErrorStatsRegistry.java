/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.util.SourceLocation;
import io.nop.api.core.time.CoreMetrics;


import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JDK-only 内存聚合实现（observability WI11，Plan 2628；设计 §7）。
 *
 * <p>结构：ConcurrentHashMap per-code 聚合（count/firstSeq/lastSeq/firstAt/lastAt/lastParams/
 * windowStart）。entries 上限 {@code nop.error-stats.max-codes}（缺省 4096）：超限 best-effort
 * 单次扫描淘汰最旧 lastAt 条目——record 全局单锁串行（保证不丢不重），淘汰即丢 count
 * （诊断数据可接受损失）。</p>
 *
 * <p>限流（Phase 2，缺省关闭）：启用时同 code 在滚动窗口（windowStart 锚点，超窗重置恢复）
 * 内计数达 min-count 后 {@code record} 返回 false——只抑制打印，不抑制统计。</p>
 */
public class InMemoryErrorStatsRegistry implements IErrorStatsRegistry {
    static final int DEFAULT_MAX_CODES = 4096;
    static final boolean DEFAULT_RATE_LIMIT_ENABLED = false;
    static final long DEFAULT_WINDOW_MS = 60_000;
    static final int DEFAULT_MIN_COUNT = 10;

    static final SourceLocation s_loc = SourceLocation.fromClass(InMemoryErrorStatsRegistry.class);

    static final class Entry {
        volatile long count;
        volatile long firstSeq;
        volatile long lastSeq;
        volatile long firstAt;
        volatile long lastAt;
        volatile long windowStart;
        volatile Map<String, Object> lastParams;
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final int maxCodes;
    private final boolean rateLimitEnabled;
    private final long windowMs;
    private final int minCount;

    public InMemoryErrorStatsRegistry() {
        this.maxCodes = AppConfig.varRef(s_loc, "nop.error-stats.max-codes", Integer.class,
                DEFAULT_MAX_CODES).get();
        this.rateLimitEnabled = AppConfig.varRef(s_loc, "nop.error-stats.rate-limit.enabled", Boolean.class,
                DEFAULT_RATE_LIMIT_ENABLED).get();
        this.windowMs = AppConfig.varRef(s_loc, "nop.error-stats.rate-limit.window-ms", Long.class,
                DEFAULT_WINDOW_MS).get();
        this.minCount = AppConfig.varRef(s_loc, "nop.error-stats.rate-limit.min-count", Integer.class,
                DEFAULT_MIN_COUNT).get();
    }

    public InMemoryErrorStatsRegistry(int maxCodes) {
        this.maxCodes = maxCodes;
        this.rateLimitEnabled = false;
        this.windowMs = DEFAULT_WINDOW_MS;
        this.minCount = DEFAULT_MIN_COUNT;
    }

    /**
     * 仅供同包测试注入确定性限流参数（生产经 AppConfig 键）。
     */
    InMemoryErrorStatsRegistry(int maxCodes, boolean rateLimitEnabled, long windowMs, int minCount) {
        this.maxCodes = maxCodes;
        this.rateLimitEnabled = rateLimitEnabled;
        this.windowMs = windowMs;
        this.minCount = minCount;
    }

    @Override
    public synchronized boolean record(String errorCode, long seq, Map<String, Object> params) {
        if (errorCode == null)
            throw new IllegalArgumentException("errorCode is null");

        // F-kernel-observability-07：淘汰放在 computeIfAbsent 之外——CHM 契约禁止
        // mapping function 内修改本 map（同 bin 并发 compute 会触发 Recursive update）
        evictIfOverflow();
        Entry entry = entries.computeIfAbsent(errorCode, k -> new Entry());

        long now = CoreMetrics.currentTimeMillis();
        boolean first = (entry.count == 0);
        if (first) {
            entry.firstSeq = seq;
            entry.firstAt = now;
            entry.windowStart = now;
        }
        entry.lastSeq = seq;
        entry.lastAt = now;
        entry.lastParams = params == null ? null : new HashMap<>(params);
        entry.count++;

        return !isRateLimited(entry, now, first);
    }

    private boolean isRateLimited(Entry entry, long now, boolean first) {
        if (!rateLimitEnabled)
            return false;
        if (first || now - entry.windowStart >= windowMs) {
            entry.windowStart = now;
            return false;
        }
        return entry.count > minCount;
    }

    private void evictIfOverflow() {
        if (entries.size() < maxCodes)
            return;
        List<Map.Entry<String, Entry>> sorted = new ArrayList<>(entries.entrySet());
        sorted.sort(Comparator.comparingLong(e -> e.getValue().lastAt));
        int toRemove = Math.max(1, sorted.size() / 16);
        for (int i = 0; i < toRemove && i < sorted.size(); i++) {
            entries.remove(sorted.get(i).getKey(), sorted.get(i).getValue());
        }
    }

    @Override
    public Map<String, ? extends ErrorStats> snapshot() {
        Map<String, ErrorStats> ret = new HashMap<>();
        entries.forEach((code, e) -> {
            Map<String, Object> params = e.lastParams;
            ret.put(code, new ImmutableErrorStats(e.count, e.firstSeq, e.lastSeq, e.firstAt,
                    e.lastAt, params == null ? null : new HashMap<>(params)));
        });
        return Collections.unmodifiableMap(ret);
    }

    @Override
    public void reset() {
        entries.clear();
    }

    // 仅供同包测试：绕过真实时钟注入窗口起点（Phase 2 限流恢复路径的确定性验证）
    void setWindowStartForTesting(String errorCode, long windowStart) {
        Entry e = entries.get(errorCode);
        if (e != null)
            e.windowStart = windowStart;
    }
}
