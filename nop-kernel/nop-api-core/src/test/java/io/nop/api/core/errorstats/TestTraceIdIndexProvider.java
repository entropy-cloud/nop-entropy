/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import io.nop.api.core.ApiErrors;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * plan 2651 Phase 2（F-05）红→绿：registerInstance 重复注册必须抛
 * {@code ERR_TRACE_ID_INDEX_ALREADY_INITIALIZED}（NopException，非裸
 * IllegalStateException），且注册原子（并发注册恰有一个赢家，不丢更新）；
 * {@code registerInstance(null)} 重置语义保留。
 */
public class TestTraceIdIndexProvider {

    @AfterEach
    void resetToDefault() {
        TraceIdIndexProvider.registerInstance(null);
    }

    @Test
    public void testDoubleRegisterThrowsNopExceptionWithErrorCode() {
        TraceIdIndex first = new TraceIdIndex(10);
        TraceIdIndexProvider.registerInstance(first);
        NopException ex = assertThrows(NopException.class,
                () -> TraceIdIndexProvider.registerInstance(new TraceIdIndex(20)));
        assertEquals(ApiErrors.ERR_TRACE_ID_INDEX_ALREADY_INITIALIZED.getErrorCode(), ex.getErrorCode());
        assertSame(first, TraceIdIndexProvider.instance(), "被拒绝的注册不得覆盖现有实例");
    }

    @Test
    public void testNullResetRestoresDefaultInstance() {
        TraceIdIndex custom = new TraceIdIndex(10);
        TraceIdIndexProvider.registerInstance(custom);
        assertSame(custom, TraceIdIndexProvider.instance());
        TraceIdIndexProvider.registerInstance(null);
        assertNotSame(custom, TraceIdIndexProvider.instance(), "null 重置后回到缺省内存实现");
        // 重置后可再次注册（两段式替换）
        TraceIdIndex second = new TraceIdIndex(20);
        TraceIdIndexProvider.registerInstance(second);
        assertSame(second, TraceIdIndexProvider.instance());
    }

    @Test
    public void testConcurrentRegisterExactlyOneWinner() throws Exception {
        int threads = 4;
        int rounds = 200;
        for (int round = 0; round < rounds; round++) {
            TraceIdIndex[] customs = new TraceIdIndex[threads];
            for (int i = 0; i < threads; i++)
                customs[i] = new TraceIdIndex(10);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);
            AtomicReference<TraceIdIndex> winner = new AtomicReference<>();
            for (int i = 0; i < threads; i++) {
                TraceIdIndex custom = customs[i];
                new Thread(() -> {
                    try {
                        start.await();
                        try {
                            TraceIdIndexProvider.registerInstance(custom);
                            if (!winner.compareAndSet(null, custom))
                                throw new AssertionError("并发注册出现多个赢家");
                        } catch (NopException expected) {
                            // 输家必须收到 already-initialized，且不得覆盖实例
                        }
                    } catch (Throwable t) {
                        winner.set(null);
                        t.printStackTrace();
                    } finally {
                        done.countDown();
                    }
                }).start();
            }
            start.countDown();
            done.await();
            TraceIdIndex finalInstance = TraceIdIndexProvider.instance();
            assertEquals(winner.get(), finalInstance, "最终实例必须等于唯一赢家注册的实例");
            TraceIdIndexProvider.registerInstance(null);
        }
    }
}
