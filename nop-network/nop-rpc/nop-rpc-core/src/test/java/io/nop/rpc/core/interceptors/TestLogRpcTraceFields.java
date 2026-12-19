/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.rpc.core.interceptors;

import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI8（Plan 2626）：RPC 拦截器日志 trace 字段验证——确定性 helper 断言
 * （ListAppender 在共享 fork 环境下并发重置导致空捕获，裁定改用 helper 直测 +
 * no-op 门面取值语义；SQL 同款 message-tail 模式的运行时行为由 nop-dao
 * TestSqlLogTraceFields 端到端证明）。
 */
public class TestLogRpcTraceFields {

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * traceSuffix：no-op 门面（请求作用域内）→ 非空局部生成器值。
     */
    @Test
    public void testTraceSuffixFromNoopFacade() {
        TraceFacadeProvider.registerInstance(null);
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());

        try (TraceScope ignored = NoopTraceFacade.INSTANCE.startSpan("rpc-probe")) {
            String suffix = LogRpcServiceInterceptor.traceSuffix(
                    TraceFacadeProvider.instance().currentTraceId(),
                    TraceFacadeProvider.instance().currentSpanId());
            assertTrue(suffix.startsWith("traceId=") && suffix.contains(",spanId="), suffix);
            assertTrue(!suffix.contains("null"), suffix);
        }
    }

    /**
     * traceSuffix：无活动 trace（null 值）→ 仍是合法字段形式（键存在、值为 null 字面）。
     */
    @Test
    public void testTraceSuffixNullTolerant() {
        String suffix = LogRpcServiceInterceptor.traceSuffix(null, null);
        assertEquals("traceId=null,spanId=null", suffix);
    }
}
