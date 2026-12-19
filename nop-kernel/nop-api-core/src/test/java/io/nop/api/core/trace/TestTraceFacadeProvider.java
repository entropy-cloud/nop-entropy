/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import io.nop.api.core.ApiErrors;
import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TestTraceFacadeProvider {

    @AfterEach
    void resetToDefault() {
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * 默认实例为 no-op 实现。
     */
    @Test
    public void testDefaultInstanceIsNoop() {
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());
    }

    /**
     * 注册自定义 facade 后 instance() 返回新实例；传 null 注销后回到 no-op 默认。
     */
    @Test
    public void testRegisterAndUnregister() {
        StubFacade stub = new StubFacade();
        TraceFacadeProvider.registerInstance(stub);
        assertSame(stub, TraceFacadeProvider.instance());

        TraceFacadeProvider.registerInstance(null);
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());
    }

    /**
     * 重复注册非 null 实例抛 ERR_TRACE_FACADE_ALREADY_INITIALIZED（与 ContextProvider 契约一致）。
     */
    @Test
    public void testDuplicateRegisterThrows() {
        TraceFacadeProvider.registerInstance(new StubFacade());
        NopException ex = assertThrows(NopException.class,
                () -> TraceFacadeProvider.registerInstance(new StubFacade()));
        assertEquals(ApiErrors.ERR_TRACE_FACADE_ALREADY_INITIALIZED.getErrorCode(), ex.getErrorCode());
    }

    /**
     * no-op 路径零依赖约束的回归面：新接口的全部实现者（no-op + 测试 stub）不出现 OTel 类型。
     */
    @Test
    public void testStubFacadeImplementsContract() {
        TraceFacade facade = new StubFacade();
        StubFacade stub = (StubFacade) facade;
        assertEquals(0, stub.started);
        try (TraceScope scope = facade.startSpan("op")) {
            assertEquals(1, stub.started);
            assertEquals("stub-trace", scope.getTraceId());
        }
        assertEquals(1, stub.started);
    }

    private static final class StubFacade implements TraceFacade {
        int started;

        @Override
        public TraceScope startSpan(String name, java.util.Map<String, Object> attributes) {
            started++;
            return new StubScope();
        }

        @Override
        public String currentTraceId() {
            return "stub-trace";
        }
    }

    private static final class StubScope implements TraceScope {
        @Override
        public ITraceSpan getSpan() {
            return NoopTraceSpan.INSTANCE;
        }

        @Override
        public String getTraceId() {
            return "stub-trace";
        }

        @Override
        public void close() {
            // stub 无状态需要恢复
        }
    }
}
