/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceScope;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI3（Plan 2621）传播语义验证：W3C traceparent roundtrip、
 * baggage 白名单与 4KiB 上限、header 大小写/List 解包、no-op 退化路径。
 */
public class TestOtelTracePropagation {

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

    private OtelTraceFacade newFacade(InMemoryExporter exporter) {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        return OtelTraceFacade.forTesting(sdk);
    }

    @AfterEach
    void clearLocalState() {
        try (TraceScope ignored = NoopTraceFacade.INSTANCE.startSpan("cleanup")) {
            // 清理线程局部状态
        }
        assertNull(NoopTraceFacade.peekTraceId());
    }

    /**
     * 全量 OTel Context 捕获/恢复：worker 的 child 必须挂在被捕获的真实 span 上，
     * 不能以随机 spanId 伪装 parent。
     */
    @Test
    public void testCaptureAndResumeKeepsRealParent() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            String childParent;
            try (TraceScope parent = facade.startSpan("real-parent")) {
                String parentSpanId = parent.getSpan().getSpanId();
                TraceScope captured = facade.captureScope();
                parent.detach();

                childParent = worker.submit(() -> {
                    try (TraceScope resumed = facade.resumeScope(captured)) {
                        try (TraceScope child = facade.startSpan("real-child")) {
                            return child.getSpan().getSpanId();
                        }
                    }
                }).get(5, TimeUnit.SECONDS);

                assertEquals(parentSpanId, exporter.spans.stream()
                        .filter(s -> "real-child".equals(s.getName()))
                        .findFirst().orElseThrow().getParentSpanId());
                assertNotEquals(childParent, parentSpanId);
            }
        } finally {
            worker.shutdownNow();
            worker.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    /**
     * Roundtrip：父 scope 产出 traceparent → extractFromHeaders 建立 child →
     * child 与父同 traceId、parentSpanId 指向父；child span 进入 exporter。
     */
    @Test
    public void testExtractRoundtrip() {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);

        String parentTraceparent;
        String parentSpanId;
        try (TraceScope parent = facade.startSpan("parent")) {
            parentTraceparent = facade.currentTraceparent();
            parentSpanId = parent.getSpan().getSpanId();
        }
        assertNotNull(parentTraceparent);
        assertTrue(parentTraceparent.startsWith("00-"));

        // 模拟独立请求线程：extract 建立远端 parent 的 child
        Map<String, Object> headers = new HashMap<>();
        headers.put("traceparent", parentTraceparent);
        try (TraceScope child = facade.extractFromHeaders(headers)) {
            assertEquals(parentTraceparent.split("-")[1], child.getTraceId());
            assertEquals(child.getTraceId(), facade.currentTraceId());
        }
        assertEquals(2, exporter.spans.size());
        // 本测试中 parent scope 先关闭（child 在其外提取）→ get(0)=parent(root)、get(1)=child
        SpanData childData = exporter.spans.get(1);
        assertEquals(parentTraceparent.split("-")[1], childData.getTraceId());
        assertEquals(parentSpanId, childData.getParentSpanId());
    }

    /**
     * header 大小写不敏感 + List 值解包。
     */
    @Test
    public void testHeaderCaseInsensitiveAndListValues() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        String parentTraceparent;
        try (TraceScope parent = facade.startSpan("parent")) {
            parentTraceparent = facade.currentTraceparent();
        }
        Map<String, Object> headers = new HashMap<>();
        headers.put("TraceParent", java.util.Collections.singletonList(parentTraceparent));
        try (TraceScope child = facade.extractFromHeaders(headers)) {
            assertEquals(parentTraceparent.split("-")[1], child.getTraceId());
        }
    }

    /**
     * 多个 traceparent 值 → 按 W3C 规则非法 → 新 root（traceId 与父不同）。
     */
    @Test
    public void testMultipleTraceparentValuesInvalidNewRoot() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        String parentTraceparent;
        try (TraceScope parent = facade.startSpan("parent")) {
            parentTraceparent = facade.currentTraceparent();
        }
        Map<String, Object> headers = new HashMap<>();
        headers.put("traceparent", List.of(parentTraceparent, parentTraceparent));
        try (TraceScope child = facade.extractFromHeaders(headers)) {
            assertNotEquals(parentTraceparent.split("-")[1], child.getTraceId());
        }
    }

    /**
     * 单个畸形 traceparent 与缺失入站头同样只新建一个 root，不能留下半解析的父上下文。
     */
    @Test
    public void testMalformedTraceparentCreatesSingleRoot() {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);
        Map<String, Object> headers = new HashMap<>();
        headers.put("traceparent", "00-not-a-valid-traceparent");
        String traceId;
        try (TraceScope root = facade.extractFromHeaders(headers)) {
            traceId = root.getTraceId();
            assertNotNull(traceId);
            assertEquals(traceId, facade.currentTraceId());
        }
        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertEquals(traceId, span.getTraceId());
        assertFalse(span.getParentSpanContext().isValid(), "malformed header must not create a parent");
    }

    /**
     * 出站注入：traceparent 写入 + baggage 白名单（tenantId 通过、外来键被滤除）。
     */
    @Test
    public void testInjectTraceparentAndBaggageWhitelist() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        try (TraceScope scope = facade.startSpan("op")) {
            Baggage baggage = Baggage.builder()
                    .put("tenantId", "t1")
                    .put("foreignSecret", "leak")
                    .build();
            Map<String, List<String>> headers = new HashMap<>();
            try (Scope baggageScope = baggage.storeInContext(Context.current()).makeCurrent()) {
                facade.injectToHeaders(headers);
            }
            List<String> tp = headers.get("traceparent");
            assertNotNull(tp);
            assertEquals(scope.getTraceId(), tp.get(0).split("-")[1]);
            List<String> baggageHeaders = headers.get("baggage");
            assertNotNull(baggageHeaders);
            String baggageValue = String.join(",", baggageHeaders);
            assertTrue(baggageValue.contains("tenantId=t1"));
            assertFalse(baggageValue.contains("foreignSecret"));
        }
    }

    /**
     * baggage 超过 4KiB 上限：整段丢弃、traceparent 保留。
     */
    @Test
    public void testBaggageSizeCapDropsBaggageKeepsTraceparent() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        try (TraceScope scope = facade.startSpan("op")) {
            io.opentelemetry.api.baggage.BaggageBuilder builder = Baggage.builder();
            for (int i = 0; i < 40; i++) {
                builder.put("tenantId", "v".repeat(200) + i);
            }
            Baggage baggage = builder.build();
            Map<String, List<String>> headers = new HashMap<>();
            try (Scope baggageScope = baggage.storeInContext(Context.current()).makeCurrent()) {
                facade.injectToHeaders(headers);
            }
            assertNotNull(headers.get("traceparent"));
            // 上限契约 = 最终序列化 baggage 头不超过 4KiB（同键去重后单键很小则保留）；
            // traceparent 恒保留
            List<String> bh = headers.get("baggage");
            assertTrue(bh == null
                    || String.join(",", bh).length() <= OtelTraceFacade.MAX_PROPAGATION_HEADERS_BYTES);
            assertEquals(55, String.join(",", headers.get("traceparent")).length());
        }
    }

    /**
     * 契约裁定（plan 2651 Phase 1）：纯外来键（白名单外）baggage → 出站不注入任何
     * baggage 头（仅保留 traceparent）。修复前兜底分支 return current 全量注入 → 红。
     */
    @Test
    public void testForeignKeysOnlyNoBaggageInjected() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        try (TraceScope scope = facade.startSpan("op")) {
            Baggage baggage = Baggage.builder()
                    .put("foreignSecret", "leak")
                    .put("sessionToken", "abc")
                    .build();
            Map<String, List<String>> headers = new HashMap<>();
            try (Scope baggageScope = baggage.storeInContext(Context.current()).makeCurrent()) {
                facade.injectToHeaders(headers);
            }
            assertNotNull(headers.get("traceparent"));
            assertNull(headers.get("baggage"), "白名单外 baggage 不得注入出站头");
        }
    }

    /**
     * 契约裁定（plan 2651 Phase 1）：白名单配置为空 = 不允许任何键出站 → 不注入
     * baggage 头（非「空白名单放行全部」）。修复前 return current 全量注入 → 红。
     */
    @Test
    public void testEmptyAllowedKeysNoBaggageInjected() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        AppConfig.getConfigProvider().assignConfigValue(OtelTraceFacade.CFG_BAGGAGE_ALLOWED_KEYS, "");
        try {
            try (TraceScope scope = facade.startSpan("op")) {
                Baggage baggage = Baggage.builder()
                        .put("tenantId", "t1")
                        .put("userId", "u1")
                        .build();
                Map<String, List<String>> headers = new HashMap<>();
                try (Scope baggageScope = baggage.storeInContext(Context.current()).makeCurrent()) {
                    facade.injectToHeaders(headers);
                }
                assertNotNull(headers.get("traceparent"));
                assertNull(headers.get("baggage"), "空白名单 = 拒绝注入全部 baggage");
            }
        } finally {
            AppConfig.getConfigProvider().assignConfigValue(OtelTraceFacade.CFG_BAGGAGE_ALLOWED_KEYS, null);
        }
    }

    /**
     * 契约裁定（plan 2651 Phase 1）：白名单内键合计超 4KiB 上限 → 整段丢弃 baggage、
     * 保留 traceparent（非「超限原样保留」）。修复前 return current 全量注入 → 红。
     */
    @Test
    public void testOverCapDropsBaggageKeepsTraceparent() {
        OtelTraceFacade facade = newFacade(new InMemoryExporter());
        try (TraceScope scope = facade.startSpan("op")) {
            Baggage baggage = Baggage.builder()
                    .put("tenantId", "t".repeat(3000))
                    .put("userId", "u".repeat(3000))
                    .build();
            Map<String, List<String>> headers = new HashMap<>();
            try (Scope baggageScope = baggage.storeInContext(Context.current()).makeCurrent()) {
                facade.injectToHeaders(headers);
            }
            assertNotNull(headers.get("traceparent"));
            assertNull(headers.get("baggage"), "超限 baggage 必须整段丢弃");
            assertEquals(55, String.join(",", headers.get("traceparent")).length());
        }
    }

    /**
     * no-op 门面退化路径：extract 产生局部 traceId（视图可读）、inject 空操作、
     * currentTraceparent 恒 null（不跨进程传播——有意语义，不低于现状：进程内关联保留）。
     */
    @Test
    public void testNoopFacadePropagationFallback() {
        NoopTraceFacade facade = NoopTraceFacade.INSTANCE;
        Map<String, Object> headers = Map.of("traceparent", "00-abc-def-01");
        try (TraceScope scope = facade.extractFromHeaders(headers)) {
            // 不解析远端头：使用局部生成器 traceId（32-hex）
            assertEquals(32, scope.getTraceId().length());
            assertEquals(scope.getTraceId(), facade.currentTraceId());
            Map<String, List<String>> out = new HashMap<>();
            facade.injectToHeaders(out);
            assertTrue(out.isEmpty());
            assertNull(facade.currentTraceparent());
        }
        assertNull(facade.currentTraceId());
    }
}
