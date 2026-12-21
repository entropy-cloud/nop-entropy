/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestNoopTraceFacade {

    private final NoopTraceFacade facade = NoopTraceFacade.INSTANCE;

    @AfterEach
    void clearThreadState() {
        // 回收当前线程可能残留的局部状态：开启并立即关闭一个顶层 scope
        try (TraceScope ignored = facade.startSpan("cleanup")) {
            // 进入时若无状态则生成新 traceId，close 后恢复为无状态
        }
        assertNull(facade.currentTraceId(), "局部 trace 状态在测试结束后必须被清空");
    }

    /**
     * plan 2646 T-1 守卫单测：detach 恢复开启线程进入前 trace 状态且不结束 span 语义
     * （no-op span 无结束效果，断言状态不变）；detach 后 close 幂等、不再改变线程状态；
     * 嵌套场景 detach 内层仅回退到外层。
     */
    @Test
    public void testDetachRestoresCallerStateWithoutClosingSpan() {
        assertNull(facade.currentTraceId());
        TraceScope scope = facade.startSpan("op");
        scope.detach();
        // detach 即恢复进入前状态
        assertNull(facade.currentTraceId(), "detach must restore caller thread state");
        // detach 后 close 幂等：不改变线程状态（span 已无绑定）
        scope.close();
        assertNull(facade.currentTraceId());

        // 嵌套：外层保持，内层 detach 回退到外层
        try (TraceScope outer = facade.startSpan("outer")) {
            String outerId = facade.currentTraceId();
            TraceScope inner = facade.startSpan("inner");
            assertEquals(outerId, facade.currentTraceId());
            inner.detach();
            assertEquals(outerId, facade.currentTraceId(), "inner detach must fall back to outer");
            inner.close();
            assertEquals(outerId, facade.currentTraceId(), "close after detach must not change state");
        }
        // 外层 close 恢复
        assertNull(facade.currentTraceId());
    }

    /**
     * F-kernel-observability-06 守卫单测：captureScope 返回只读快照句柄——
     * close/detach 不改变任何线程的 trace 状态，getTraceId 返回捕获时刻的值；
     * attachTraceId(null) 返回空 scope 且不变更线程状态。
     */
    @Test
    public void testCaptureScopeIsReadOnlySnapshot() {
        try (TraceScope scope = facade.startSpan("op")) {
            String traceId = facade.currentTraceId();
            TraceScope snapshot = facade.captureScope();
            assertEquals(traceId, snapshot.getTraceId());
            snapshot.close();
            assertEquals(traceId, facade.currentTraceId(), "snapshot close must not alter thread state");
            snapshot.detach();
            assertEquals(traceId, facade.currentTraceId(), "snapshot detach must not alter thread state");
        }
        assertNull(facade.currentTraceId());

        // 无活动 trace：空 scope，close/detach 无效果
        TraceScope empty = facade.captureScope();
        assertNull(empty.getTraceId());
        empty.close();
        empty.detach();
        assertNull(facade.currentTraceId());

        // attachTraceId(null)：空 scope，不变更线程状态
        TraceScope nullScope = facade.attachTraceId(null);
        assertNull(nullScope.getTraceId());
        nullScope.close();
        assertNull(facade.currentTraceId());
    }

    /**
     * no-op span 为共享无状态单例：多次 startSpan 返回同一实例（Exit Criteria 的 isSameAs 断言）。
     */
    @Test
    public void testStartSpanReturnsSharedSingletonSpan() {
        try (TraceScope scope1 = facade.startSpan("op1");
             TraceScope scope2 = facade.startSpan("op2")) {
            assertSame(NoopTraceSpan.INSTANCE, scope1.getSpan());
            assertSame(NoopTraceSpan.INSTANCE, scope2.getSpan());
            assertSame(scope1.getSpan(), scope2.getSpan());
        }
    }

    /**
     * 无静默跳过：no-op span 的变更方法为有意的 no-op 语义，调用后实例不变、属性视图为空、重复 end 安全。
     */
    @Test
    public void testNoopSpanSemantics() {
        try (TraceScope scope = facade.startSpan("op", Map.of("k", "v"))) {
            ITraceSpan span = scope.getSpan();
            assertEquals("noop", span.getName());
            assertSame(span, span.setAttribute("a", 1));
            assertEquals(Collections.emptyMap(), span.getAttributes());
            span.recordError(new RuntimeException("ignored"));
            span.end();
            span.end(); // 重复 end 必须安全
        }
    }

    /**
     * traceId 读取顺序（no-op 分支）：无活动 trace 时 currentTraceId 为 null；
     * startSpan 后返回生成的 traceId；嵌套 span 复用同一 traceId、spanId 不同；
     * 内层 close 恢复外层状态（traceId 与 spanId 均回到外层值）。
     */
    @Test
    public void testTraceIdReadOrderAndNesting() {
        assertNull(facade.currentTraceId());

        String outerTraceId;
        String outerSpanId;
        try (TraceScope outer = facade.startSpan("outer")) {
            outerTraceId = outer.getTraceId();
            outerSpanId = outer.getSpan().getSpanId();
            assertEquals(outerTraceId, facade.currentTraceId());
            assertEquals(outerTraceId, outer.getSpan().getTraceId());
            assertEquals(32, outerTraceId.length());
            assertEquals(16, outerSpanId.length());

            try (TraceScope inner = facade.startSpan("inner")) {
                assertEquals(outerTraceId, inner.getTraceId());
                assertEquals(outerTraceId, facade.currentTraceId());
                assertNotEquals(outerSpanId, inner.getSpan().getSpanId());
            }
            // 内层 close 后恢复到外层的 traceId + spanId（单例 span 读取当前线程局部状态）
            assertEquals(outerTraceId, facade.currentTraceId());
            assertEquals(outerSpanId, NoopTraceSpan.INSTANCE.getSpanId());
            try (TraceScope probe = facade.startSpan("probe")) {
                assertEquals(outerTraceId, probe.getTraceId());
                // startSpan 总是生成新的 spanId
                assertNotEquals(outerSpanId, probe.getSpan().getSpanId());
            }
        }
        assertNull(facade.currentTraceId());
    }

    /**
     * scope close 幂等：重复 close 不改变状态。
     */
    @Test
    public void testScopeCloseIdempotent() {
        TraceScope scope = facade.startSpan("op");
        scope.close();
        scope.close();
        assertNull(facade.currentTraceId());
    }

    /**
     * 默认便捷重载 startSpan(name) 可用。
     */
    @Test
    public void testDefaultStartSpanOverload() {
        try (TraceScope scope = facade.startSpan("overload")) {
            assertEquals(32, scope.getTraceId().length());
        }
    }

    /**
     * TraceIds 并发唯一性：多线程并发生成 traceId/spanId，无重复。
     */
    @Test
    public void testTraceIdsUniqueUnderConcurrency() throws Exception {
        int threads = 16;
        int perThread = 200;
        Set<String> traceIds = ConcurrentHashMap.newKeySet();
        Set<String> spanIds = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        for (int j = 0; j < perThread; j++) {
                            traceIds.add(TraceIds.newTraceId());
                            spanIds.add(TraceIds.newSpanId());
                        }
                    } finally {
                        latch.countDown();
                    }
                }));
            }
            assertTrue(latch.await(30, TimeUnit.SECONDS));
            assertEquals(threads * perThread, traceIds.size());
            assertEquals(threads * perThread, spanIds.size());
        } finally {
            for (Future<?> f : futures)
                f.cancel(true);
            pool.shutdownNow();
        }
    }
}
