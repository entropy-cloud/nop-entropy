/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.core.context.action.IServiceAction;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI2（Plan 2634）装饰器单测：span 属性三键、
 * 异常路 recordError+close、async 路径 close、moduleId 口径。
 */
public class TestTraceBizActionDecorator {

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

    private void registerFacade(InMemoryExporter exporter) {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(OtelTraceFacade.forTesting(sdk));
    }

    private static IServiceAction okAction() {
        return (req, sel, ctx) -> "ok";
    }

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * 成功路：span 名 {bizObj}__{action}，属性 bizMethod/moduleId/tenantId 三键。
     */
    @Test
    public void testSuccessSpanAttributes() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        IServiceAction decorated = new TraceBizActionDecorator("MyObject", "get").decorate(okAction());
        assertEquals("ok", decorated.invoke(null, null, null));

        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertEquals("MyObject__get", span.getName());
        assertEquals("MyObject__get", span.getAttributes().get(stringAttr("bizMethod")));
        assertEquals("MyObject", span.getAttributes().get(stringAttr("bizObject")));
        assertEquals("get", span.getAttributes().get(stringAttr("method")));
        assertEquals("MyObject__get", span.getAttributes().get(stringAttr("operationName")));
        assertEquals("MyObject", span.getAttributes().get(stringAttr("moduleId")));
        // 无 IContext 时 tenantId 为 null，属性缺省不写入
        assertNull(span.getAttributes().get(stringAttr("tenantId")));
    }

    /**
     * bizObj 含双下划线（如 Demo__main）时 moduleId 取首个 __ 前段（TraceAttributes 口径）。
     */
    @Test
    public void testModuleIdFromNestedBizObj() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        IServiceAction decorated = new TraceBizActionDecorator("Demo__main", "getX").decorate(okAction());
        decorated.invoke(null, null, null);

        SpanData span = exporter.spans.get(0);
        assertEquals("Demo__main__getX", span.getName());
        assertEquals("Demo", span.getAttributes().get(stringAttr("moduleId")));
    }

    /**
     * 异常路：recordError + close 后异常向上传播，span 仍结束（不悬挂）。
     */
    @Test
    public void testErrorPathRecordsAndCloses() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        IServiceAction fail = (req, sel, ctx) -> {
            throw new IllegalStateException("biz-fail");
        };
        IServiceAction decorated = new TraceBizActionDecorator("MyObject", "del").decorate(fail);

        try {
            decorated.invoke(null, null, null);
            org.junit.jupiter.api.Assertions.fail("must rethrow");
        } catch (IllegalStateException e) {
            // 只断言异常类型与传播，不取 message（避免丢失堆栈形态的断言习惯）
            assertTrue(e.getCause() == null);
        }

        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertTrue(span.getEvents().stream().anyMatch(ev -> "exception".equals(ev.getName())),
                "error event must be recorded");
    }

    /**
     * async：CompletionStage 结果在完成回调中 close，span 落入 exporter。
     */
    @Test
    public void testAsyncCloseOnComplete() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        IServiceAction asyncAction = (req, sel, ctx) -> CompletableFuture.completedFuture("async-ok");
        IServiceAction decorated = new TraceBizActionDecorator("MyObject", "load").decorate(asyncAction);

        Object ret = decorated.invoke(null, null, null);
        assertTrue(ret instanceof CompletionStage, "async action must return CompletionStage");
        assertEquals("async-ok", ((CompletionStage<?>) ret).toCompletableFuture().get());

        assertEquals(1, exporter.spans.size());
        assertEquals("MyObject__load", exporter.spans.get(0).getName());
    }

    /**
     * async 异常路：failedFuture 同样 recordError + close。
     */
    @Test
    public void testAsyncErrorPathCloses() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        IServiceAction asyncFail = (req, sel, ctx) -> CompletableFuture.failedFuture(new IllegalStateException("a-fail"));
        IServiceAction decorated = new TraceBizActionDecorator("MyObject", "load").decorate(asyncFail);

        CompletionStage<?> stage = (CompletionStage<?>) decorated.invoke(null, null, null);
        try {
            stage.toCompletableFuture().get();
            org.junit.jupiter.api.Assertions.fail("must fail");
        } catch (Exception e) {
            assertNotNull(e.getCause());
        }

        assertEquals(1, exporter.spans.size());
        assertTrue(exporter.spans.get(0).getEvents().stream().anyMatch(ev -> "exception".equals(ev.getName())));
    }

    /**
     * plan 2646 T-1 红测试：异步在另一线程完成时，调用线程（请求线程）的 trace 状态必须
     * 恢复到进入前状态——close 不得跨线程改写 ThreadLocal（Noop 门面 ThreadLocal 语义）。
     */
    @Test
    public void testAsyncCompletionOnOtherThreadRestoresCallerTraceState() throws Exception {
        TraceFacadeProvider.registerInstance(null); // no-op 门面（ThreadLocal 语义可断言）

        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            // 先 attach 后完成：用未完成 future 保证 whenComplete 回调跑在 worker 线程
            java.util.concurrent.CompletableFuture<Object> upstream = new java.util.concurrent.CompletableFuture<>();
            IServiceAction asyncAction = (req, sel, ctx) -> upstream;
            IServiceAction decorated = new TraceBizActionDecorator("MyObject", "load").decorate(asyncAction);

            assertNull(NoopTraceFacade.peekTraceId(), "precondition: caller thread clean");
            Object ret = decorated.invoke(null, null, null);
            worker.execute(() -> upstream.complete("async-ok"));
            assertEquals("async-ok", ((CompletionStage<?>) ret).toCompletableFuture().get());
            worker.shutdown();
            assertTrue(worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));

            // 请求线程 trace 状态必须恢复到进入前状态
            assertNull(NoopTraceFacade.peekTraceId(),
                    "caller thread trace state must be restored after async completion");
        } finally {
            worker.shutdownNow();
        }
    }

    /**
     * no-op 门面（未注册适配实现）：调用不报错、结果原样（WI1 契约：no-op 路径不低于现状）。
     */
    @Test
    public void testNoopFacadeTransparent() throws Exception {
        TraceFacadeProvider.registerInstance(null);
        IServiceAction decorated = new TraceBizActionDecorator("MyObject", "get").decorate(okAction());
        assertEquals("ok", decorated.invoke(null, null, null));
    }

    /**
     * F-nop-code-cli-biz-graphql-09：门面 startSpan 自身抛异常（如 OTel 构造失败未被
     * 适配层吞掉）时，业务 action 必须照常执行、结果原样返回——追踪故障不阻断业务。
     */
    @Test
    public void testFacadeFailureDoesNotBlockBusinessAction() throws Exception {
        TraceFacadeProvider.registerInstance(new io.nop.api.core.trace.TraceFacade() {
            @Override
            public io.nop.api.core.trace.TraceScope startSpan(String name, java.util.Map<String, Object> attributes) {
                throw new IllegalStateException("otel-construction-failed");
            }

            @Override
            public String currentTraceId() {
                return null;
            }
        });

        IServiceAction decorated = new TraceBizActionDecorator("MyObject", "get").decorate(okAction());
        assertEquals("ok", decorated.invoke(null, null, null),
                "startSpan 抛异常时业务结果必须原样返回");
    }

    private static io.opentelemetry.api.common.AttributeKey<String> stringAttr(String key) {
        return io.opentelemetry.api.common.AttributeKey.stringKey(key);
    }
}
