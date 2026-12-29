/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.http.api.server;

import io.nop.api.core.ApiConstants;
import io.nop.api.core.context.BaseContext;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.observability.trace.OtelTraceFacade;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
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

    static final class InMemoryExporter implements SpanExporter {
        final List<SpanData> spans = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }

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
        MDC.remove(ApiConstants.MDC_SPAN_ID);
        MDC.remove(ApiConstants.MDC_REQUEST_ID);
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

        httpContext.headers.put("nop-id", "req-cross");
        String[] workerMdc = new String[3];
        String[] requestTrace = new String[2];
        new ContextHttpServerFilter().filterAsync(httpContext, () -> {
            IContext ctx = ContextProvider.currentContext();
            ctxFuture.complete(ctx);
            requestTrace[0] = ctx.getTraceId();
            requestTrace[1] = facade.currentSpanId();
            // 工作线程经 executeWithContext 读取（阻塞直至完成，保证仍在 scope 内）
            CompletableFuture.runAsync(() -> {
                try {
                    workerTraceId.complete(ctx.executeWithContext(() -> {
                        workerMdc[0] = MDC.get(ApiConstants.MDC_TRACE_ID);
                        workerMdc[1] = MDC.get(ApiConstants.MDC_SPAN_ID);
                        workerMdc[2] = MDC.get(ApiConstants.MDC_REQUEST_ID);
                        return ctx.getTraceId();
                    }));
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

        assertEquals(requestTrace[0],
                ctxFuture.get(2, TimeUnit.SECONDS).getCapturedTraceContext().getTraceId(),
                "request context must retain the captured thread-independent trace snapshot");
        assertTrue(requestTrace[0] != null, "request traceId must exist");
        assertTrue(requestTrace[1] != null, "request spanId must exist");
        assertEquals(requestTrace[0], workerTraceId.get(5, TimeUnit.SECONDS));
        assertEquals(workerTraceId.get(), workerMdc[0], "worker default-pattern traceId MDC");
        assertEquals(requestTrace[1], workerMdc[1], "worker spanId MDC");
        assertEquals("req-cross", workerMdc[2], "worker requestId MDC");
        assertNull(MDC.get(ApiConstants.MDC_REQUEST_ID), "worker MDC must not leak to caller");
    }

    /**
     * runOnContext 使用独立工作线程时必须恢复完整 OTel Context 与三项 MDC，新建 child 的
     * parent 指向捕获的真实 span；恢复 scope 只解除线程绑定，不能结束被借用的 parent。
     */
    @Test
    public void testRunOnContextRestoresRealParentAndMdc() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OtelTraceFacade facade = OtelTraceFacade.forTesting(
                OpenTelemetrySdk.builder().setTracerProvider(provider).build());
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        BaseContext ctx = new BaseContext();
        ctx.setRequestId("req-run-on");
        try (TraceScope parent = facade.startSpan("run-on-parent")) {
            String parentTraceId = parent.getTraceId();
            String parentSpanId = parent.getSpan().getSpanId();
            ctx.captureTraceContext();

            CompletableFuture<String[]> seen = new CompletableFuture<>();
            Thread worker = new Thread(() -> ctx.runOnContext(() -> {
                String traceId = ctx.getTraceId();
                String resumedSpanId = facade.currentSpanId();
                String traceMdc = MDC.get(ApiConstants.MDC_TRACE_ID);
                String spanMdc = MDC.get(ApiConstants.MDC_SPAN_ID);
                String requestIdMdc = MDC.get(ApiConstants.MDC_REQUEST_ID);
                try (TraceScope child = facade.startSpan("run-on-child")) {
                    seen.complete(new String[]{traceId, resumedSpanId, traceMdc, spanMdc,
                            requestIdMdc, child.getSpan().getSpanId(), child.getSpan().getTraceId()});
                } catch (Throwable e) {
                    seen.completeExceptionally(e);
                }
            }), "r11-run-on-worker");
            worker.setDaemon(true);
            worker.start();
            worker.join(5000);
            assertTrue(!worker.isAlive(), "runOnContext worker must finish");

            String[] values = seen.get(5, TimeUnit.SECONDS);
            assertEquals(parentTraceId, values[0], "worker IContext traceId");
            assertEquals(parentSpanId, values[1], "worker restored the real parent span");
            assertEquals(parentTraceId, values[2], "worker traceId MDC");
            assertEquals(parentSpanId, values[3], "worker spanId MDC");
            assertEquals("req-run-on", values[4], "worker requestId MDC");
            assertEquals(parentTraceId, values[6], "worker child traceId");
            assertTrue(!parentSpanId.equals(values[5]), "worker child got a new spanId");

            SpanData child = exporter.spans.stream()
                    .filter(s -> "run-on-child".equals(s.getName()))
                    .findFirst().orElseThrow();
            assertEquals(parentTraceId, child.getTraceId());
            assertEquals(parentSpanId, child.getParentSpanId());
            assertEquals(1, exporter.spans.size(), "worker must not end the borrowed parent span");
        } finally {
            ctx.close();
        }
        assertEquals(2, exporter.spans.size());
    }

    /**
     * 既有宿主 SERVER span 必须被复用而不是另起平级 trace；requestId 要写进该宿主 span；
     * 请求 filter 的 close/detach 是借用的，不能结束宿主 span。
     */
    @Test
    public void testBorrowedServerSpanReusedWithRequestId() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        OtelTraceFacade facade = OtelTraceFacade.forTesting(
                OpenTelemetrySdk.builder().setTracerProvider(provider).build());
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        RecordingFakeContext httpContext = new RecordingFakeContext();
        httpContext.headers.put("nop-id", "req-host");
        try (TraceScope host = facade.startSpan("GET /real")) {
            String hostTraceId = host.getTraceId();
            String hostSpanId = host.getSpan().getSpanId();
            httpContext.headers.put("traceparent", facade.currentTraceparent());

            CompletableFuture<Void> done = new CompletableFuture<>();
            new ContextHttpServerFilter().filterAsync(httpContext, () -> {
                assertEquals(hostTraceId, ContextProvider.currentContext().getTraceId());
                assertEquals(hostSpanId, facade.currentSpanId());
                assertEquals(hostSpanId, MDC.get(ApiConstants.MDC_SPAN_ID));
                assertEquals("req-host", MDC.get(ApiConstants.MDC_REQUEST_ID));
                return CompletableFuture.completedFuture(null);
            }).whenComplete((r, e) -> done.complete(null));
            done.get(5, TimeUnit.SECONDS);

            assertTrue(exporter.spans.isEmpty(), "borrowed SERVER span must stay open after filter");
            assertEquals(hostSpanId, facade.currentSpanId(), "host span remains current after filter");
        }

        assertEquals(1, exporter.spans.size(), "no parallel trace-context span may be created");
        SpanData only = exporter.spans.get(0);
        assertEquals("GET /real", only.getName());
        assertEquals("req-host", only.getAttributes().get(stringKey("requestId")));
    }

    /**
     * 异步返回的 future 完成后请求线程不能残留 trace/MDC scope；worker 完成也不得污染调用线程。
     */
    @Test
    public void testAsyncFilterDetachesAndClearsMdc() throws Exception {
        TraceFacadeProvider.registerInstance(null);
        RecordingFakeContext httpContext = new RecordingFakeContext();
        httpContext.headers.put("nop-id", "req-async");
        CompletableFuture<Void> upstream = new CompletableFuture<>();
        String[] inside = new String[3];

        CompletableFuture<Void> stage = new ContextHttpServerFilter().filterAsync(httpContext, () -> {
            inside[0] = NoopTraceFacade.peekTraceId();
            inside[1] = MDC.get(ApiConstants.MDC_TRACE_ID);
            inside[2] = MDC.get(ApiConstants.MDC_REQUEST_ID);
            return upstream;
        }).toCompletableFuture();

        assertTrue(inside[0] != null && inside[1] != null);
        assertEquals("req-async", inside[2]);
        assertNull(NoopTraceFacade.peekTraceId(), "filter must detach before returning pending future");
        assertNull(MDC.get(ApiConstants.MDC_TRACE_ID));
        assertNull(MDC.get(ApiConstants.MDC_REQUEST_ID));

        upstream.completeAsync(() -> null);
        stage.get(5, TimeUnit.SECONDS);
        assertNull(NoopTraceFacade.peekTraceId());
        assertNull(MDC.get(ApiConstants.MDC_REQUEST_ID));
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
