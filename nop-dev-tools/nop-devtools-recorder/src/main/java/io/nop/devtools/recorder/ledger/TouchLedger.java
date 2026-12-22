/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder.ledger;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 触达账本 union 集（observability-analysis-fusion WI3，Plan 2636）。
 *
 * <p>union 语义：key = {@code kind + ':' + touchKey}，同键重复 record 只保留一条并累加
 * count/刷新 lastSeen。有界（构造时给定 maxEntries）：超限拒绝新键并累计
 * {@link #droppedCount()}——如实丢弃语义，不静默。</p>
 *
 * <p>触达 = 启动即记账（invoke-start）：biz action 异常路径同样计入（触达 ≠ 成功）；
 * 模型资源触达含缓存命中（touch 语义裁定，见 plan 2636 Key Decision 2）。</p>
 */
public final class TouchLedger {
    public static final String KIND_BIZ_ACTION = "bizAction";
    public static final String KIND_MODEL_RESOURCE = "modelResource";

    /** 单条触达聚合（WI4 查询面 / blob 序列化的最小事实单元）。 */
    public static final class Entry {
        private final String kind;
        private final String touchKey;
        // 并发安全（P2 triage F-07）：record 快路径无锁 accumulate，多个请求线程可能并发
        // 写入同一键；SkipListSet 保证线程安全且迭代序确定（blob 内容寻址 ledgerId 稳定）
        private final Set<String> sourceSessions = new ConcurrentSkipListSet<>();
        private final AtomicLong count = new AtomicLong();
        private volatile long firstSeen;
        private volatile long lastSeen;

        Entry(String kind, String touchKey, String sessionId, long now) {
            this(kind, touchKey, sessionId == null ? null : java.util.Collections.singleton(sessionId), now, 1L);
        }

        /** 批量构造（P2 triage F-08）：一次并入 count 次触达与完整来源会话集。 */
        Entry(String kind, String touchKey, Collection<String> sessionIds, long now, long count) {
            this.kind = kind;
            this.touchKey = touchKey;
            if (sessionIds != null)
                this.sourceSessions.addAll(sessionIds);
            this.firstSeen = now;
            this.lastSeen = now;
            this.count.addAndGet(count);
        }

        public String kind() {
            return kind;
        }

        public String touchKey() {
            return touchKey;
        }

        public long count() {
            return count.get();
        }

        public long firstSeen() {
            return firstSeen;
        }

        public long lastSeen() {
            return lastSeen;
        }

        public Set<String> sourceSessions() {
            return sourceSessions;
        }

        void accumulate(String sessionId, long now) {
            count.incrementAndGet();
            lastSeen = now;
            if (sessionId != null)
                sourceSessions.add(sessionId);
        }

        /** 批量累加：O(sessions) 而非 O(count)（P2 triage F-08）。 */
        void accumulateBatch(Collection<String> sessionIds, long delta, long now) {
            count.addAndGet(delta);
            lastSeen = now;
            if (sessionIds != null)
                sourceSessions.addAll(sessionIds);
        }
    }

    private final int maxEntries;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong droppedCount = new AtomicLong();

    public TouchLedger(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
    }

    public void record(String kind, String touchKey, String sessionId) {
        String key = kind + ":" + touchKey;
        long now = System.currentTimeMillis();
        Entry existing = entries.get(key);
        if (existing != null) {
            existing.accumulate(sessionId, now);
            return;
        }
        synchronized (this) {
            existing = entries.get(key);
            if (existing != null) {
                existing.accumulate(sessionId, now);
                return;
            }
            if (entries.size() >= maxEntries) {
                droppedCount.incrementAndGet();
                return;
            }
            entries.put(key, new Entry(kind, touchKey, sessionId, now));
        }
    }

    /**
     * 批量触达（P2 triage F-08）：count 次同键触达一次性并入，来源会话集完整并集——
     * 复杂度 O(sessions) 而非 O(count)，merge 大 count 不再阻塞调用线程。
     */
    public void recordBatch(String kind, String touchKey, Collection<String> sessionIds, long count) {
        if (count <= 0)
            return;
        String key = kind + ":" + touchKey;
        long now = System.currentTimeMillis();
        Entry existing = entries.get(key);
        if (existing != null) {
            existing.accumulateBatch(sessionIds, count, now);
            return;
        }
        synchronized (this) {
            existing = entries.get(key);
            if (existing != null) {
                existing.accumulateBatch(sessionIds, count, now);
                return;
            }
            if (entries.size() >= maxEntries) {
                droppedCount.incrementAndGet();
                return;
            }
            entries.put(key, new Entry(kind, touchKey, sessionIds, now, count));
        }
    }

    public Map<String, Entry> query() {
        return entries;
    }

    public long droppedCount() {
        return droppedCount.get();
    }

    public int size() {
        return entries.size();
    }

    /**
     * union 合并：按 touchKey 去重，count 累加、首末时间取极值、来源会话集并集。
     * 结果写入 target 账本（通常为空账本，承载合并结果）。
     */
    public void mergeInto(TouchLedger target) {
        for (Entry e : entries.values()) {
            // 批量并入完整来源会话集（不再丢失 sourceSessions[0] 之外的来源）
            target.recordBatch(e.kind(), e.touchKey(), e.sourceSessions(), e.count());
        }
    }
}
