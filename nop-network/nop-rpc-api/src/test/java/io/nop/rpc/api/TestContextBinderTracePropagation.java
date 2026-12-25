/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.rpc.api;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.context.IContext;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.observability.trace.OtelTraceFacade;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI3（Plan 2621）RPC 边界传播验证：
 * (a) 入站 traceparent → ContextBinder 建立作用域，IContext.getTraceId()（视图）= 远端 traceId；
 * (b) 出站注入经 ClientContextRpcServiceInterceptor 同款门面调用（injectToHeaders 契约复用）；
 * (c) no-op 门面退化：视图回落 no-op 语义。
 */
public class TestContextBinderTracePropagation {

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * (a) 入站 traceparent：binder.init 后视图 traceId = 远端 traceId；close 后作用域结束。
     */
    @Test
    public void testInboundTraceparentView() {
        OtelTraceFacade facade = new OtelTraceFacade();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        String parentTraceparent;
        String parentTraceId;
        try (TraceScope parent = facade.startSpan("make-parent")) {
            parentTraceparent = facade.currentTraceparent();
            parentTraceId = parent.getTraceId();
        }

        ApiRequest<?> request = new ApiRequest<>();
        Map<String, Object> headers = new HashMap<>();
        headers.put("traceparent", parentTraceparent);
        request.setHeaders(headers);

        try (ContextBinder binder = new ContextBinder(request)) {
            IContext ctx = ContextBinderAccess.context(binder);
            assertEquals(parentTraceId, ctx.getTraceId());
        }
    }

    /**
     * (b) 出站注入契约：injectToHeaders 产出可解析 traceparent（interceptor 同款调用面）。
     */
    @Test
    public void testOutboundInjectContract() {
        OtelTraceFacade facade = new OtelTraceFacade();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        try (TraceScope scope = facade.startSpan("outbound")) {
            Map<String, java.util.List<String>> headers = new HashMap<>();
            TraceFacadeProvider.instance().injectToHeaders(headers);
            assertEquals(scope.getTraceId(), headers.get("traceparent").get(0).split("-")[1]);
        }
    }

    /**
     * (c) no-op 门面退化：extract 为局部生成器视图；出站注入为空操作。
     */
    @Test
    public void testNoopFacadeRpcFallback() {
        TraceFacadeProvider.registerInstance(null);
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());

        ApiRequest<?> request = new ApiRequest<>();
        Map<String, Object> headers = new HashMap<>();
        headers.put("traceparent", "00-abc-def-01");
        request.setHeaders(headers);

        try (ContextBinder binder = new ContextBinder(request)) {
            IContext ctx = ContextBinderAccess.context(binder);
            String traceId = ctx.getTraceId();
            assertTrue(traceId != null && traceId.length() == 32);
        }
        Map<String, java.util.List<String>> out = new HashMap<>();
        TraceFacadeProvider.instance().injectToHeaders(out);
        assertTrue(out.isEmpty());
        assertNull(NoopTraceFacade.peekTraceId());
    }

    /** 测试访问 binder 内部 context（同包受限——经反射规避 private）。 */
    static final class ContextBinderAccess {
        static IContext context(ContextBinder binder) {
            try {
                java.lang.reflect.Field f = ContextBinder.class.getDeclaredField("context");
                f.setAccessible(true);
                return (IContext) f.get(binder);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
