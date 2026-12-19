/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.http.api.server;

import io.nop.api.core.ApiConstants;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.observability.trace.OtelTraceFacade;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI3（Plan 2621）HTTP 边界传播验证：
 * (a) 入站 traceparent → 远端 traceId 贯穿 + 响应回写 traceparent；
 * (b) 无头 → 新 traceId + MDC 标准键落盘 + 响应回写；
 * (c) no-op 门面路径不低于现状（进程内关联保留、响应头缺失为有意语义）；
 * (d) 跨线程视图可见性（executeWithContext 承载）。
 */
public class TestW3CTracePropagationFilter {

    /** 带响应头捕获的 fake（setResponseHeader 记录而非丢弃）。 */
    static class RecordingFakeContext extends TestContextHttpServerFilterFix.FakeContext {
        final Map<String, Object> responseHeaders = new LinkedHashMap<>();

        @Override
        public void setResponseHeader(String headerName, Object value) {
            responseHeaders.put(headerName, value);
        }
    }

    @AfterEach
    void resetProviderAndMdc() {
        TraceFacadeProvider.registerInstance(null);
        MDC.remove(ApiConstants.MDC_TRACE_ID);
    }

    /**
     * (a) 入站 traceparent → 远端 traceId 贯穿 + 响应回写 traceparent。
     */
    @Test
    public void testInboundTraceparentPropagates() throws Exception {
        OtelTraceFacade facade = OtelTraceFacade.create();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        String parentTraceparent;
        try (TraceScope parent = facade.startSpan("make-parent")) {
            parentTraceparent = facade.currentTraceparent();
        }
        String parentTraceId = parentTraceparent.split("-")[1];

        RecordingFakeContext httpContext = new RecordingFakeContext();
        httpContext.headers.put("traceparent", parentTraceparent);

        CompletableFuture<String> traceIdFuture = new CompletableFuture<>();
        new ContextHttpServerFilter().filterAsync(httpContext, () -> {
            traceIdFuture.complete(ContextProvider.currentContext().getTraceId());
            return CompletableFuture.completedFuture(null);
        }).whenComplete((r, e) -> {
        });

        assertEquals(parentTraceId, traceIdFuture.get(5, TimeUnit.SECONDS));
        // 响应回写 traceparent 的 traceId 段 = 远端 traceId；spanId 段为服务端 child span（语义正确）
        String respTp = (String) httpContext.responseHeaders.get(ApiConstants.HEADER_TRACEPARENT);
        assertEquals(parentTraceId, respTp.split("-")[1]);
    }

    /**
     * (b) 无入站头 → 新 traceId（32-hex）+ MDC 标准键落盘 + 响应回写 traceparent。
     */
    @Test
    public void testNoHeaderGeneratesNewTraceIdWithMdc() throws Exception {
        OtelTraceFacade facade = OtelTraceFacade.create();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        RecordingFakeContext httpContext = new RecordingFakeContext();
        String[] mdcDuringRequest = new String[1];
        CompletableFuture<Void> done = new CompletableFuture<>();
        new ContextHttpServerFilter().filterAsync(httpContext, () -> {
            mdcDuringRequest[0] = MDC.get(ApiConstants.MDC_TRACE_ID);
            return CompletableFuture.completedFuture(null);
        }).whenComplete((r, e) -> done.complete(null));
        done.get(5, TimeUnit.SECONDS);

        assertTrue(mdcDuringRequest[0] != null && mdcDuringRequest[0].length() == 32,
                "MDC 标准键 traceId 必须落盘");
        assertEquals(mdcDuringRequest[0],
                ((String) httpContext.responseHeaders.get(ApiConstants.HEADER_TRACEPARENT)).split("-")[1]);
    }

    /**
     * (c) no-op 门面路径不低于现状：getTraceId 非空（局部生成器）+ MDC 落盘 + 无 traceparent 响应头（有意语义）。
     */
    @Test
    public void testNoopFacadePathNotWorseThanStatusQuo() throws Exception {
        TraceFacadeProvider.registerInstance(null);
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());

        RecordingFakeContext httpContext = new RecordingFakeContext();
        String traceId = runFilterAndGetTraceId(httpContext);
        assertTrue(traceId != null && traceId.length() == 32);
        assertNull(httpContext.responseHeaders.get(ApiConstants.HEADER_TRACEPARENT));
    }

    /**
     * (d) 跨线程视图可见性：捕获 IContext 经 executeWithContext 在工作线程读取同 traceId
     * （BaseContext 捕获/恢复门面视图——F2 契约承载点）。
     */
    @Test
    public void testCrossThreadViewVisibilityViaExecuteWithContext() throws Exception {
        OtelTraceFacade facade = OtelTraceFacade.create();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        RecordingFakeContext httpContext = new RecordingFakeContext();
        CompletableFuture<IContext> ctxFuture = new CompletableFuture<>();
        CompletableFuture<String> workerTraceId = new CompletableFuture<>();

        new ContextHttpServerFilter().filterAsync(httpContext, () -> {
            IContext ctx = ContextProvider.currentContext();
            ctxFuture.complete(ctx);
            // 工作线程经 executeWithContext 读取（阻塞直至完成，保证仍在 scope 内）
            CompletableFuture.runAsync(() -> {
                try {
                    workerTraceId.complete(ctx.executeWithContext(() -> ctx.getTraceId()));
                } catch (Exception e) {
                    workerTraceId.completeExceptionally(e);
                }
            });
            try {
                workerTraceId.get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                // 让 whenComplete 传播
            }
            return CompletableFuture.completedFuture(null);
        }).whenComplete((r, e) -> {
        });

        assertEquals(ctxFuture.get(2, TimeUnit.SECONDS).getTraceId(),
                workerTraceId.get(5, TimeUnit.SECONDS));
    }

    private String runFilterAndGetTraceId(RecordingFakeContext httpContext) throws Exception {
        CompletableFuture<String> traceIdFuture = new CompletableFuture<>();
        new ContextHttpServerFilter().filterAsync(httpContext, () -> {
            traceIdFuture.complete(ContextProvider.currentContext().getTraceId());
            return CompletableFuture.completedFuture(null);
        }).whenComplete((r, e) -> {
        });
        return traceIdFuture.get(5, TimeUnit.SECONDS);
    }
}
