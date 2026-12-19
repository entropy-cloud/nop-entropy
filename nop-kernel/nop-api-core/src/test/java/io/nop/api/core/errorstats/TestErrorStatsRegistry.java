/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI11（Plan 2628）：注册表直测 + logIfNotTraced 挂钩接线。
 */
public class TestErrorStatsRegistry {

    private static final ErrorCode TEST_ERR = ErrorCode.define("nop.err.test.stats", "test");

    /** no-op slf4j Logger：JDK Proxy 桩（error 吞掉；TestBeanContainer.java:59 先例）。 */
    private org.slf4j.Logger noopLogger() {
        return (org.slf4j.Logger) java.lang.reflect.Proxy.newProxyInstance(
                org.slf4j.Logger.class.getClassLoader(),
                new Class<?>[]{org.slf4j.Logger.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getName":
                            return "test";
                        case "isErrorEnabled":
                            return true;
                        default:
                            if (method.getReturnType() == boolean.class)
                                return false;
                            return null;
                    }
                });
    }

    @AfterEach
    void reset() {
        ErrorStatsRegistryProvider.registerInstance(null);
        ErrorStatsRegistryProvider.instance().reset();
    }

    private static NopException newNopEx() {
        return new NopException(TEST_ERR);
    }

    /**
     * 直测：count/firstSeq/lastSeq/firstAt/lastAt/lastParams 聚合正确。
     */
    @Test
    public void testAggregation() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry();
        Map<String, Object> params = new HashMap<>();
        params.put("id", "x1");
        reg.record("nop.err.test.a", 1, null);
        reg.record("nop.err.test.a", 5, params);

        ErrorStats stats = reg.snapshot().get("nop.err.test.a");
        assertEquals(2, stats.getCount());
        assertEquals(1, stats.getFirstSeq());
        assertEquals(5, stats.getLastSeq());
        assertEquals("x1", stats.getLastParams().get("id"));
        assertTrue(stats.getFirstAt() <= stats.getLastAt());
    }

    /**
     * snapshot 不可变。
     */
    @Test
    public void testSnapshotImmutable() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry();
        reg.record("nop.err.test.b", 1, null);
        Map<String, ? extends ErrorStats> snap = reg.snapshot();
        assertThrows(UnsupportedOperationException.class, () -> snap.remove("nop.err.test.b"));
        ErrorStats stats = snap.get("nop.err.test.b");
        assertThrows(UnsupportedOperationException.class,
                () -> stats.getLastParams().put("k", "v"));
    }

    /**
     * null errorCode 快速失败（显式契约，非静默）。
     */
    @Test
    public void testNullErrorCodeFailsFast() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry();
        assertThrows(IllegalArgumentException.class, () -> reg.record(null, 1, null));
    }

    /**
     * 并发 record 同码：count 精确。
     */
    @Test
    public void testConcurrentRecordExactCount() throws Exception {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry();
        int threads = 8, per = 500;
        CountDownLatch latch = new CountDownLatch(threads);
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread t = new Thread(() -> {
                for (int j = 0; j < per; j++)
                    reg.record("nop.err.test.c", j, null);
                latch.countDown();
            });
            ts.add(t);
            t.start();
        }
        latch.await();
        assertEquals(threads * per, reg.snapshot().get("nop.err.test.c").getCount());
    }

    /**
     * 淘汰：超限后条目数不超过上限（诊断数据可接受损失）。
     */
    @Test
    public void testEvictionKeepsBound() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry(4);
        for (int i = 0; i < 8; i++)
            reg.record("nop.err.test.e" + i, i, null);
        assertTrue(reg.snapshot().size() <= 4);
    }

    /**
     * hook 接线：logIfNotTraced 真实调用注册表（count 断言非零）+ alreadyTraced 去重不双计。
     */
    @Test
    public void testHookWiringAndDedup() {
        TestRegistry reg = new TestRegistry();
        ErrorStatsRegistryProvider.registerInstance(reg);

        NopException ex = newNopEx();
        NopException.logIfNotTraced(noopLogger(), "first", ex);
        assertEquals(1, reg.recordCount.get());
        assertTrue(ex.isAlreadyTraced());

        // 同一异常二次打印：alreadyTraced 先于计数 → 不双计
        NopException.logIfNotTraced(noopLogger(), "second", ex);
        assertEquals(1, reg.recordCount.get());
    }

    /**
     * 非 NopException：显式跳过计数（无条目、无异常）。
     */
    @Test
    public void testNonNopExceptionSkipped() {
        TestRegistry reg = new TestRegistry();
        ErrorStatsRegistryProvider.registerInstance(reg);
        NopException.logIfNotTraced(noopLogger(), "plain", new RuntimeException("plain"));
        assertEquals(0, reg.recordCount.get());
        assertTrue(reg.snapshot().isEmpty());
    }

    /**
     * record null errorCode 快速失败。
     */
    @Test
    public void testRecordNullErrorCodeFailsFast() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry();
        assertThrows(IllegalArgumentException.class, () -> reg.record(null, 1, null));
    }

    /**
     * 两段式注册：重复注册非 null 抛错；null 回到缺省。
     */
    @Test
    public void testProviderTwoPhase() {
        TestRegistry reg = new TestRegistry();
        ErrorStatsRegistryProvider.registerInstance(reg);
        assertThrows(NopException.class, () -> ErrorStatsRegistryProvider.registerInstance(new TestRegistry()));
        ErrorStatsRegistryProvider.registerInstance(null);
        assertTrue(ErrorStatsRegistryProvider.instance() instanceof InMemoryErrorStatsRegistry);
    }

    /**
     * 限流（Phase 2）：enabled + 窗口内超 min-count → record false 抑制打印（计数继续）；
     * windowStart 注入为过期 → 恢复 true。
     */
    @Test
    public void testRateLimitSuppressAndRecover() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry(4096,
                true, 600_000L, 2);
        ErrorStatsRegistryProvider.registerInstance(reg);

        assertTrue(reg.record("nop.err.test.rl", 1, null));
        assertTrue(reg.record("nop.err.test.rl", 2, null));
        // 窗口内第 3 次 → 限流
        assertFalse(reg.record("nop.err.test.rl", 3, null));
        // 计数不受限流影响
        assertEquals(3, reg.snapshot().get("nop.err.test.rl").getCount());
        // 窗口过期（windowStart 注入为过去）→ 恢复
        reg.setWindowStartForTesting("nop.err.test.rl", 0);
        assertTrue(reg.record("nop.err.test.rl", 4, null));
    }

    /**
     * 默认（限流关闭）：重复 record 恒 shouldLog=true。
     */
    @Test
    public void testRateLimitDefaultOff() {
        InMemoryErrorStatsRegistry reg = new InMemoryErrorStatsRegistry();
        for (int i = 0; i < 20; i++)
            assertTrue(reg.record("nop.err.test.default", i, null), "限流缺省关闭时必须恒 true");
    }

    static final class TestRegistry implements IErrorStatsRegistry {
        final AtomicLong recordCount = new AtomicLong();

        @Override
        public boolean record(String errorCode, long seq, Map<String, Object> params) {
            recordCount.incrementAndGet();
            return true;
        }

        @Override
        public Map<String, ? extends ErrorStats> snapshot() {
            return Collections.emptyMap();
        }

        @Override
        public void reset() {
        }
    }
}
