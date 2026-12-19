/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.impl;

import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.biz.decorator.TraceBizActionDecoratorCollector;
import io.nop.biz.api.IBizObject;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.context.action.IServiceAction;
import io.nop.observability.trace.OtelTraceFacade;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability-analysis-fusion WI2（Plan 2634）运行时实证：从真实
 * {@link BizObjectManager} 装配链（bean collect → build 期 decoration → 运行期
 * {@code method_invoke}）到 span 落入内存 exporter 的端到端路径。
 *
 * <p>覆盖：本地调用（非 RPC 暴露路径）span 三键、@BizModel bean 路径覆盖、
 * 开关 off 装配态不产 span。去重边界：RPC 入站调用形态为两个可区分 span——入站
 * 边界 span 在 {@code TraceRpcServiceOnGraphQLInterceptor} 拦截器链、action span
 * 在本装饰器层（父子嵌套，属性可区分），不视为缺陷（Plan 2634 裁定，见测试注释）。</p>
 */
public class TestBizTouchSpanRuntime {

    static final class InMemoryExporter implements SpanExporter {
        final List<SpanData> spans = Collections.synchronizedList(new java.util.ArrayList<>());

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

    static InMemoryExporter exporter;

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    /**
     * 每个测试方法内注册 exporter-backed 门面：JunitBaseTestCase 的 initBeans 在每个
     * 方法前（重）启容器，app-observability 的 OtelTraceFacadeRegistrar 会在容器启动时
     * 覆盖全局门面（两段式注册契约），因此必须在方法体内、容器启动之后注册。
     */
    private void registerExporterFacade() {
        exporter = new InMemoryExporter();
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(OtelTraceFacade.forTesting(sdk));
    }

    @AfterAll
    public static void reset() {
        TraceFacadeProvider.registerInstance(null);
    }

    @AfterEach
    public void clearSpans() {
        exporter.spans.clear();
    }

    private static BizObjectManager newManager(TraceBizActionDecoratorCollector collector) {
        BizObjectManager manager = new BizObjectManager();
        manager.setAutoRegisterGlobalCache(false);
        manager.setBizModelBeans(Arrays.asList(new MyObjectBizModel()));
        manager.setActionDecoratorCollectors(Collections.singletonList(collector));
        manager.init();
        return manager;
    }

    /**
     * 本地调用路径（method_invoke，不经 GraphQL/RPC 入站链）：真实装配链触发装饰器，
     * span 名与 bizMethod/moduleId 三键断言——本计划核心目标（触达假阴性缺口闭合）。
     */
    @Test
    public void testLocalInvokeProducesTouchSpan() throws Exception {
        registerExporterFacade();
        BizObjectManager manager = newManager(new TraceBizActionDecoratorCollector());
        try {
            BizObjectImpl bizObj = (BizObjectImpl) manager.getBizObject("MyObject");
            Object ret = bizObj.method_invoke("get", new Object[]{Collections.singletonMap("id", "1"), null,
                    TestBizObjectImplMethodInvoke.serviceContext()}, null);
            assertTrue(ret != null, "local invoke must succeed");

            assertEquals(1, exporter.spans.size(), "one action span per local call");
            SpanData span = exporter.spans.get(0);
            assertEquals("MyObject__get", span.getName());
            assertEquals("MyObject__get", span.getAttributes().get(
                    io.opentelemetry.api.common.AttributeKey.stringKey("bizMethod")));
            assertEquals("MyObject", span.getAttributes().get(
                    io.opentelemetry.api.common.AttributeKey.stringKey("moduleId")));
        } finally {
            manager.destroy();
        }
    }

    /**
     * @BizModel bean 路径：MyObjectBizModel 即注解 bean——其 query/mutation action
     * 与 xbiz action 同链覆盖（Current Baseline 问题 (a) 的实证）。
     */
    @Test
    public void testBizModelBeanPathCovered() throws Exception {
        registerExporterFacade();
        BizObjectManager manager = newManager(new TraceBizActionDecoratorCollector());
        try {
            BizObjectImpl bizObj = (BizObjectImpl) manager.getBizObject("MyObject");
            Object ret = bizObj.method_invoke("sensitiveMutation", new Object[]{Collections.singletonMap("id", "2"),
                    null, TestBizObjectImplMethodInvoke.serviceContext()}, null);
            assertEquals("sensitive_2", ret);

            assertEquals(1, exporter.spans.size());
            assertEquals("MyObject__sensitiveMutation", exporter.spans.get(0).getName());
        } finally {
            manager.destroy();
        }
    }

    /**
     * 开关 off（装配态）：collector 显式关闭时不产生 span（配置语义生效，非仅单测构造）。
     */
    @Test
    public void testSwitchOffProducesNoSpan() throws Exception {
        registerExporterFacade();
        TraceBizActionDecoratorCollector collector = new TraceBizActionDecoratorCollector();
        collector.setEnabled(false);
        BizObjectManager manager = newManager(collector);
        try {
            BizObjectImpl bizObj = (BizObjectImpl) manager.getBizObject("MyObject");
            bizObj.method_invoke("get", new Object[]{Collections.singletonMap("id", "3"), null,
                    TestBizObjectImplMethodInvoke.serviceContext()}, null);

            assertEquals(0, exporter.spans.size(), "switch off must not create spans");
        } finally {
            manager.destroy();
        }
    }

    /**
     * 同一 action 上的装饰器只包一层（无重复包装）：build 链一次 decoration，
     * GraphQL fetcher / 本地 method_invoke 共用同一装饰后实例。
     */
    @Test
    public void testDecorationNotDoubleWrapped() throws Exception {
        registerExporterFacade();
        BizObjectManager manager = newManager(new TraceBizActionDecoratorCollector());
        try {
            IServiceAction localAction = ((BizObjectImpl) manager.getBizObject("MyObject")).getAction("get");
            localAction.invoke(Collections.singletonMap("id", "4"), null,
                    TestBizObjectImplMethodInvoke.serviceContext());

            assertEquals(1, exporter.spans.size(), "shared decorated action must not double-span");
        } finally {
            manager.destroy();
        }
    }
}
