/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.rpc.IRpcServiceInvocation;
import io.nop.api.core.trace.TraceFacadeProvider;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI4（Plan 2622）拦截器单测：成功/异常两路 span 捕获、
 * 属性断言（tenantId/moduleId/bizMethod/rpc.*）、no-op 门面零影响。
 */
public class TestTraceRpcServiceOnGraphQLInterceptor {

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

    private IRpcServiceInvocation mockInvocation(String serviceMethod, boolean fail) {
        return new IRpcServiceInvocation() {
            @Override
            public String getServiceName() {
                return "ROOT";
            }

            @Override
            public String getServiceMethod() {
                return serviceMethod;
            }

            @Override
            public ApiRequest<?> getRequest() {
                return new ApiRequest<>();
            }

            @Override
            public io.nop.api.core.util.ICancelToken getCancelToken() {
                return null;
            }

            @Override
            public CompletionStage<ApiResponse<?>> proceedAsync() {
                if (fail)
                    return CompletableFuture.failedFuture(new IllegalStateException("biz-fail"));
                return CompletableFuture.completedFuture(ApiResponse.success("ok"));
            }

            @Override
            public boolean isInbound() {
                return true;
            }
        };
    }

    /**
     * 下游同步构建的 span 必须挂在边界 span 下，不能因提前 detach 而丢失 parent。
     */
    @Test
    public void testDownstreamSpanParentedToBoundary() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        OtelTraceFacade facade = newFacade(exporter);
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);
        try {
            IRpcServiceInvocation inv = new IRpcServiceInvocation() {
                @Override
                public String getServiceName() {
                    return "ROOT";
                }

                @Override
                public String getServiceMethod() {
                    return "MyObject__get";
                }

                @Override
                public ApiRequest<?> getRequest() {
                    return new ApiRequest<>();
                }

                @Override
                public io.nop.api.core.util.ICancelToken getCancelToken() {
                    return null;
                }

                @Override
                public CompletionStage<ApiResponse<?>> proceedAsync() {
                    try (io.nop.api.core.trace.TraceScope child = facade.startSpan("biz-child")) {
                        // child ends before proceedAsync returns
                    }
                    return CompletableFuture.completedFuture(ApiResponse.success("ok"));
                }

                @Override
                public boolean isInbound() {
                    return true;
                }
            };

            TraceRpcServiceOnGraphQLInterceptor.INSTANCE.interceptAsync(inv).toCompletableFuture().get();
            SpanData boundary = exporter.spans.stream()
                    .filter(s -> "MyObject__get".equals(s.getName())).findFirst().orElseThrow();
            SpanData child = exporter.spans.stream()
                    .filter(s -> "biz-child".equals(s.getName())).findFirst().orElseThrow();
            assertEquals(boundary.getSpanId(), child.getParentSpanId());
        } finally {
            TraceFacadeProvider.registerInstance(null);
        }
    }

    /**
     * plan 2646 T-1 红测试：异步在另一线程完成时，调用线程（请求线程）的 trace 状态必须
     * 恢复到进入前状态——close 不得跨线程改写 ThreadLocal（Noop 门面 ThreadLocal 语义）。
     */
    @Test
    public void testAsyncCompletionOnOtherThreadRestoresCallerTraceState() throws Exception {
        TraceFacadeProvider.registerInstance(null); // no-op 门面

        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.CompletableFuture<ApiResponse<?>> upstream =
                    new java.util.concurrent.CompletableFuture<>();
            IRpcServiceInvocation inv = new IRpcServiceInvocation() {
                @Override
                public String getServiceName() {
                    return "ROOT";
                }

                @Override
                public String getServiceMethod() {
                    return "MyObject__get";
                }

                @Override
                public ApiRequest<?> getRequest() {
                    return new ApiRequest<>();
                }

                @Override
                public io.nop.api.core.util.ICancelToken getCancelToken() {
                    return null;
                }

                @Override
                public CompletionStage<ApiResponse<?>> proceedAsync() {
                    // 先 attach 后完成：由测试在 interceptAsync 返回后再于 worker 完成
                    return upstream;
                }

                @Override
                public boolean isInbound() {
                    return true;
                }
            };

            assertNull(io.nop.api.core.trace.NoopTraceFacade.peekTraceId(),
                    "precondition: caller thread clean");
            CompletionStage<ApiResponse<?>> stage = TraceRpcServiceOnGraphQLInterceptor.INSTANCE.interceptAsync(inv);
            worker.execute(() -> upstream.complete(ApiResponse.success("ok")));
            stage.toCompletableFuture().get();
            worker.shutdown();
            assertTrue(worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));

            assertNull(io.nop.api.core.trace.NoopTraceFacade.peekTraceId(),
                    "caller thread trace state must be restored after async completion");
        } finally {
            worker.shutdownNow();
        }
    }

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * 成功路：span 捕获 + 属性断言（moduleId=首个 __ 前段、bizMethod 原样、tenantId 可空容忍）。
     */
    @Test
    public void testSuccessSpanWithAttributes() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(newFacade(exporter));

        TraceRpcServiceOnGraphQLInterceptor.INSTANCE
                .interceptAsync(mockInvocation("MyObject__get", false)).toCompletableFuture().get();

        assertEquals(1, exporter.spans.size());
        SpanData span = exporter.spans.get(0);
        assertEquals("MyObject__get", span.getName());
        assertEquals("MyObject", span.getAttributes().get(stringKey(TraceAttributes.ATTR_MODULE_ID)));
        assertEquals("MyObject__get", span.getAttributes().get(stringKey(TraceAttributes.ATTR_BIZ_METHOD)));
        assertEquals("ROOT", span.getAttributes().get(stringKey(TraceAttributes.ATTR_RPC_SERVICE)));
        assertEquals("MyObject__get", span.getAttributes().get(stringKey(TraceAttributes.ATTR_RPC_METHOD)));
    }

    /**
     * bizObj 含 __：moduleId 取首个 __ 前段。
     */
    @Test
    public void testModuleIdWithNestedBizObj() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(newFacade(exporter));

        TraceRpcServiceOnGraphQLInterceptor.INSTANCE
                .interceptAsync(mockInvocation("Demo__main__getX", false)).toCompletableFuture().get();

        SpanData span = exporter.spans.get(0);
        assertEquals("Demo", span.getAttributes().get(stringKey(TraceAttributes.ATTR_MODULE_ID)));
        assertEquals("Demo__main__getX", span.getAttributes().get(stringKey(TraceAttributes.ATTR_BIZ_METHOD)));
    }

    /**
     * 异常路：recordError 标注 + span 仍然结束（导出）。
     */
    @Test
    public void testErrorPathMarksAndEndsSpan() throws Exception {
        InMemoryExporter exporter = new InMemoryExporter();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(newFacade(exporter));

        CompletableFuture<ApiResponse<?>> future =
                TraceRpcServiceOnGraphQLInterceptor.INSTANCE
                        .interceptAsync(mockInvocation("Demo__fail", true)).toCompletableFuture();

        // 异常透传给上游
        try {
            future.get();
            org.junit.jupiter.api.Assertions.fail("should throw");
        } catch (Exception expected) {
            // 透传面
        }
        assertEquals(1, exporter.spans.size());
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR,
                exporter.spans.get(0).getStatus().getStatusCode());
    }

    /**
     * no-op 门面：零异常零导出（退化路径不影响调用）。
     */
    @Test
    public void testNoopFacadeZeroImpact() throws Exception {
        TraceFacadeProvider.registerInstance(null);
        ApiResponse<?> ret = TraceRpcServiceOnGraphQLInterceptor.INSTANCE
                .interceptAsync(mockInvocation("MyObject__get", false)).toCompletableFuture().get();
        assertEquals("ok", ret.getData());
    }

    /**
     * helper 形态覆盖。
     */
    @Test
    public void testModuleIdParsingShapes() {
        assertEquals("MyObject", TraceAttributes.moduleIdFromServiceMethod("MyObject__get"));
        assertEquals("Demo", TraceAttributes.moduleIdFromServiceMethod("Demo__main__getX"));
        assertEquals("plain", TraceAttributes.moduleIdFromServiceMethod("plain"));
        assertEquals("", TraceAttributes.moduleIdFromServiceMethod(""));
        assertTrue(TraceAttributes.moduleIdFromServiceMethod(null) == null);
    }
}
