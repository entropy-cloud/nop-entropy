/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.trace.ITraceSpan;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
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
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 接线验证（guide 规则 23）+ span 语义验证：OtelTraceFacade 注册到 TraceFacadeProvider 后，
 * 门面消费点产生的 span 被同一内存 exporter 捕获（运行时调用连通，非仅类型存在）。
 */
public class TestOtelTraceFacade {

    /** 内存采集 exporter：捕获已结束 span，供断言。 */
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

    /** 构造注入确定性 OTel 实例的 facade（同包测试注入，见 OtelTraceFacade 测试构造器）。 */
    private OtelTraceFacade newFacade(InMemoryExporter exporter) {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        return OtelTraceFacade.forTesting(sdk);
    }

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * plan 2646 T-1 守卫单测（OTel 路径）：detach 在开启线程解除 current-scope（current
     * 回到进入前状态）但不结束 span；随后的 close 在任意线程安全（仅 end span、span 落入
     * exporter），不再触碰 current-scope。
     */
    @Test
    public void testDetachRestoresCurrentScopeAndCloseEndsSpanOnly() {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);

        io.opentelemetry.api.trace.Span before = io.opentelemetry.api.trace.Span.current();
        TraceScope scope = facade.startSpan("detach-op", null);
        assertEquals(scope.getTraceId(), facade.currentTraceId());
        // span 保持 recording（detach 不结束 span：尚未导出、current 有效）
        assertTrue(io.opentelemetry.api.trace.Span.current().getSpanContext().isValid());
        assertEquals(0, exporter.spans.size());

        scope.detach();
        // 开启线程 current 已回到进入前（no-op span），trace 状态恢复
        assertSame(before.getClass(), io.opentelemetry.api.trace.Span.current().getClass());

        scope.close(); // detach 后 close：仅 end span
        assertEquals(1, exporter.spans.size());
        assertEquals("detach-op", exporter.spans.get(0).getName());
        // detach 后 close 不改变线程状态
        assertSame(before.getClass(), io.opentelemetry.api.trace.Span.current().getClass());
    }

    /**
     * 接线验证（规则 23）：注册 OTel facade 后，经 TraceFacadeProvider.instance() 消费点
     * 开启的 span 被同一内存 exporter 捕获——运行时调用连通，非仅类型存在。
     */
    @Test
    public void testWiringThroughProviderCapturesSpans() {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);
        assertSame(facade, TraceFacadeProvider.instance());

        try (TraceScope scope = TraceFacadeProvider.instance().startSpan("wired-op", Map.of("tenantId", "t1"))) {
            assertEquals(32, scope.getTraceId().length());
            assertEquals(scope.getTraceId(), TraceFacadeProvider.instance().currentTraceId());
            ITraceSpan span = scope.getSpan();
            assertEquals("wired-op", span.getName());
            assertEquals("t1", span.getAttributes().get("tenantId"));
        }
        assertEquals(1, exporter.spans.size());
        SpanData data = exporter.spans.get(0);
        assertEquals("wired-op", data.getName());
        assertEquals("t1", data.getAttributes().get(stringKey("tenantId")));
    }

    /**
     * 父子链：嵌套 startSpan 的两个 span 共享 traceId、spanId 不同（W3C 语义经 OTel 保证）。
     */
    @Test
    public void testParentChildLinking() {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);
        try (TraceScope outer = facade.startSpan("outer");
             TraceScope inner = facade.startSpan("inner")) {
            assertEquals(outer.getTraceId(), inner.getTraceId());
            assertNotEquals(outer.getSpan().getSpanId(), inner.getSpan().getSpanId());
        }
        assertEquals(2, exporter.spans.size());
        // SimpleSpanProcessor 立即导出：inner（后开先关）先导出
        SpanData child = exporter.spans.get(0);
        SpanData parent = exporter.spans.get(1);
        assertEquals(parent.getSpanId(), child.getParentSpanId());
        assertEquals(parent.getTraceId(), child.getTraceId());
    }

    /**
     * error 标注：recordError 后导出的 span 状态为 ERROR。
     */
    @Test
    public void testRecordErrorMarksSpanError() {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);
        try (TraceScope scope = facade.startSpan("err-op")) {
            scope.getSpan().recordError(new IllegalStateException("boom"));
        }
        assertEquals(1, exporter.spans.size());
        assertEquals(StatusCode.ERROR, exporter.spans.get(0).getStatus().getStatusCode());
    }

    /**
     * 采样配置映射：ratio 解析容错与 sampler 构造。
     */
    @Test
    public void testSamplerConfigMapping() {
        assertEquals(0.0, OtelTraceFacade.parseRatio("0"), 1e-9);
        assertEquals(1.0, OtelTraceFacade.parseRatio("1"), 1e-9);
        assertEquals(1.0, OtelTraceFacade.parseRatio("bogus"), 1e-9);
        assertTrue(OtelTraceFacade.buildSampler() != null);
    }

    /**
     * 读序回落：OTel 无活动 span 时 currentTraceId 读到门面局部生成器当前值（设计 §3.2 读序）。
     */
    @Test
    public void testReadOrderFallsBackToLocalGenerator() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        assertNull(facade.currentTraceId());
        try (TraceScope ignored = NoopTraceFacade.INSTANCE.startSpan("local")) {
            assertEquals(NoopTraceFacade.peekTraceId(), facade.currentTraceId());
        }
        assertNull(facade.currentTraceId());
    }

    /**
     * 失败隔离（plan 2651 Phase 1，F-02）：OTLP exporter 阻塞（collector 不可达）时
     * 业务 span end 必须在宽上限（2s）内返回——BatchSpanProcessor 异步化后 end 不在
     * 业务线程同步 export。修复前 SimpleSpanProcessor 在调用线程同步 export，阻塞
     * 直到 exporter 放行 → 红。
     */
    @Test
    public void testBlockingExporterDoesNotBlockBusinessSpanEnd() throws Exception {
        BlockingExporter exporter = new BlockingExporter();
        OtelTraceFacade facade = newFacade(exporter);
        try {
            long begin = System.nanoTime();
            try (TraceScope scope = facade.startSpan("blocked-op")) {
                // 业务线程仅结束 span，不等待远端导出
            }
            long elapsedMs = (System.nanoTime() - begin) / 1_000_000;
            assertTrue(elapsedMs < 2000, "span end 被导出阻塞 " + elapsedMs + "ms（超出宽上限）");
            // 异步批处理最终到达 exporter（关闭门面触发 flush/shutdown）
            facade.close();
            assertTrue(exporter.exportStarted.await(10, TimeUnit.SECONDS), "导出批次未到达 exporter");
        } finally {
            exporter.block.countDown();
        }
    }

    /**
     * destroy 语义（plan 2651 Phase 1，F-02）：自建 SDK 的门面 close() 时 shutdown
     * provider/exporter（Exporter.shutdown 被调用），不泄漏 gRPC/批处理线程。
     */
    @Test
    public void testCloseShutsDownOwnedProviderAndExporter() throws Exception {
        BlockingExporter exporter = new BlockingExporter();
        OtelTraceFacade facade = newFacade(exporter);
        try (TraceScope ignored = facade.startSpan("close-op")) {
            // 产生一个待导出 span
        }
        // 提前放行，让 shutdown flush 顺利完成
        exporter.block.countDown();
        facade.close();
        assertTrue(exporter.exportStarted.await(10, TimeUnit.SECONDS), "导出批次未到达 exporter");
        assertTrue(exporter.shutdownCalled.await(10, TimeUnit.SECONDS), "close 后 exporter 未 shutdown");
    }

    /** 自建 SDK 路径（含测试注入 exporter）：close() 必须 shutdown provider/exporter。 */
    private static OtelTraceFacade newFacade(SpanExporter otlpExporter) {
        OtelTraceFacade facade = new OtelTraceFacade();
        facade.buildSdkForTesting(otlpExporter);
        return facade;
    }

    /** 测试假 exporter：export 阻塞在 latch 上，记录 shutdown 调用。 */
    static final class BlockingExporter implements SpanExporter {
        final CountDownLatch exportStarted = new CountDownLatch(1);
        final CountDownLatch block = new CountDownLatch(1);
        final CountDownLatch shutdownCalled = new CountDownLatch(1);

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            exportStarted.countDown();
            try {
                block.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            shutdownCalled.countDown();
            return CompletableResultCode.ofSuccess();
        }
    }
}
