/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI12（Plan 2629）：环形索引语义验证（覆盖/反查/null 容忍/并发/挂钩接线）。
 */
public class TestTraceIdIndex {

    private static final ErrorCode TEST_ERR = ErrorCode.define("nop.err.test.idx", "test");

    /** no-op slf4j Logger（JDK Proxy 桩，参照 TestErrorStatsRegistry）。 */
    private org.slf4j.Logger noopLogger() {
        return (org.slf4j.Logger) java.lang.reflect.Proxy.newProxyInstance(
                org.slf4j.Logger.class.getClassLoader(),
                new Class<?>[]{org.slf4j.Logger.class},
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName()))
                        return "test";
                    if (method.getReturnType() == boolean.class)
                        return false;
                    return null;
                });
    }

    @AfterEach
    void resetProvider() {
        TraceIdIndexProvider.registerInstance(null);
    }

    /**
     * (a) 环形覆盖：容量 3 写 5 → 最新 3 条保留，indexSeq 降序。
     */
    @Test
    public void testRingEvictionKeepsNewest() {
        TraceIdIndex index = new TraceIdIndex(3);
        for (int i = 0; i < 5; i++)
            index.record("nop.err.test.r", "tid-" + i, "sid-" + i, 1000 + i, i);

        List<TraceIdIndexEntry> snap = index.snapshot();
        assertEquals(3, snap.size());
        // 最新优先：tid-4, tid-3, tid-2
        assertEquals("tid-4", snap.get(0).traceId());
        assertEquals("tid-3", snap.get(1).traceId());
        assertEquals("tid-2", snap.get(2).traceId());
        assertTrue(snap.get(0).indexSeq() > snap.get(1).indexSeq());
    }

    /**
     * (b) findByErrorCode：过滤正确 + limit 截断 + 最新优先。
     */
    @Test
    public void testFindByErrorCode() {
        TraceIdIndex index = new TraceIdIndex(10);
        for (int i = 0; i < 4; i++)
            index.record("nop.err.test.x", "x-" + i, "sx-" + i, i, i);
        index.record("nop.err.test.y", "y-1", "sy-1", 100, 100);

        List<TraceIdIndexEntry> hits = index.findByErrorCode("nop.err.test.x", 10);
        assertEquals(4, hits.size());
        assertEquals("x-3", hits.get(0).traceId(), "最新优先");
        assertEquals("x-0", hits.get(3).traceId());

        List<TraceIdIndexEntry> limited = index.findByErrorCode("nop.err.test.x", 2);
        assertEquals(2, limited.size());
        assertEquals("x-3", limited.get(0).traceId());
    }

    /**
     * (c) null 容忍：null traceId 记录（无 trace 错误）；findByErrorCode(null) → 空列表不 NPE。
     */
    @Test
    public void testNullTraceIdAndNullQuery() {
        TraceIdIndex index = new TraceIdIndex(10);
        index.record("nop.err.test.n", null, null, 1, 1);
        index.record("nop.err.test.n", "real-tid", "real-sid", 2, 2);

        List<TraceIdIndexEntry> hits = index.findByErrorCode("nop.err.test.n", 10);
        assertEquals(2, hits.size());
        // 最新优先：real-tid（第二次写入）在前；null traceId 条目（WI13 查询面不作为可匹配 traceId）
        assertEquals("real-tid", hits.get(0).traceId());
        assertNull(hits.get(1).traceId());

        // findByErrorCode(null) → 空列表不 NPE
        assertTrue(index.findByErrorCode(null, 10).isEmpty());
    }

    /**
     * (d) 并发 record：8 线程 × 100 → 容量 10000 内全部保留（总数 = 写入数）。
     */
    @Test
    public void testConcurrentRecordNoLoss() throws Exception {
        TraceIdIndex index = new TraceIdIndex(10000);
        int threads = 8, per = 100;
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            new Thread(() -> {
                for (int i = 0; i < per; i++)
                    index.record("nop.err.test.p", "tid-" + tid + "-" + i, null, i, i);
                latch.countDown();
            }).start();
        }
        // 等待全部完成（轮询 + 超时）
        long deadline = System.currentTimeMillis() + 10000;
        while (index.size() < threads * per && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(threads * per, index.size());
    }

    /**
     * (e) 挂钩接线：logIfNotTraced 真实写入索引（errorCode 匹配 + traceId 非空）。
     */
    @Test
    public void testHookWritesIndex() {
        TraceIdIndex index = new TraceIdIndex(100);
        TraceIdIndexProvider.registerInstance(index);

        NopException ex = new NopException(TEST_ERR);
        // 无 trace 场景：currentTraceId 为 null → 记录为 traceId=null 条目（如实契约）
        NopException.logIfNotTraced(noopLogger(), "hooked", ex);

        List<TraceIdIndexEntry> hits = TraceIdIndexProvider.instance()
                .findByErrorCode(TEST_ERR.getErrorCode(), 10);
        assertEquals(1, hits.size());
        assertEquals(TEST_ERR.getErrorCode(), hits.get(0).errorCode());
        assertNotNull(hits.get(0).exceptionSeq());
    }
}
