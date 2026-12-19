/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * errorCode→traceId 有界环形索引（observability WI12，Plan 2629；设计 §7）。
 *
 * <p>定长数组环形缓冲：record 满时覆盖最旧；「最新」排序一律以 indexSeq（本地单调写序号）
 * 为准——timestamp 可能回退/同毫秒，不作排序依据。synchronized 保证并发 record 不丢不重。</p>
 */
public class TraceIdIndex {
    private final TraceIdIndexEntry[] ring;
    private long writeSeq;
    private int writePos;
    private int size;

    public TraceIdIndex(int capacity) {
        if (capacity < 1)
            throw new IllegalArgumentException("capacity must be >= 1");
        this.ring = new TraceIdIndexEntry[capacity];
    }

    /**
     * 写入一条。synchronized：并发 record 不丢不重。
     */
    public synchronized void record(String errorCode, String traceId, String spanId,
                                    long timestamp, long exceptionSeq) {
        ring[writePos] = new TraceIdIndexEntry(errorCode, traceId, spanId,
                timestamp, exceptionSeq, writeSeq++);
        writePos = (writePos + 1) % ring.length;
        if (size < ring.length)
            size++;
    }

    /**
     * 按 errorCode 反查，按 indexSeq 降序（最新优先），最多 limit 条。
     * errorCode 为 null 时返回空列表（不 NPE、不 match-all）。
     */
    public synchronized List<TraceIdIndexEntry> findByErrorCode(String errorCode, int limit) {
        if (errorCode == null || limit <= 0 || size == 0)
            return new ArrayList<>();
        List<TraceIdIndexEntry> ret = new ArrayList<>();
        // 从最新写入位置向前扫描（环序 = 写序逆序）
        for (int i = 0; i < size && ret.size() < limit; i++) {
            int pos = (writePos - 1 - i + ring.length * 1000) % ring.length;
            TraceIdIndexEntry e = ring[pos];
            if (errorCode.equals(e.errorCode()))
                ret.add(e);
        }
        return ret;
    }

    /**
     * @return 当前环内条目（indexSeq 降序）不可变快照。
     */
    public synchronized List<TraceIdIndexEntry> snapshot() {
        List<TraceIdIndexEntry> ret = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            int pos = (writePos - 1 - i + ring.length * 1000) % ring.length;
            ret.add(ring[pos]);
        }
        return Collections.unmodifiableList(ret);
    }

    public synchronized void clear() {
        java.util.Arrays.fill(ring, null);
        writePos = 0;
        size = 0;
    }

    public synchronized int size() {
        return size;
    }
}
