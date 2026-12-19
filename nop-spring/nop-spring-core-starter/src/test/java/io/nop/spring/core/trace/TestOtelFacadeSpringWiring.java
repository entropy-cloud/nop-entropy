/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.spring.core.trace;

import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.observability.trace.OtelTraceFacade;
import io.nop.observability.trace.OtelTraceFacadeRegistrar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI2（Plan 2620）Spring 侧装配验证：Spring 容器托管 registrar bean
 * （init-method/destroy-method 真实生命周期）时，OTel 门面实现注册到
 * TraceFacadeProvider，且 bridge-otel 在测试类路径上可解析（starter optional 依赖生效）。
 *
 * <p>注：Boot 应用级 micrometer-tracing 自动装配 → 全局 OTel 的端到端验证需要
 * Boot 应用运行时测试台（仓内测试基建无 Boot app harness），裁定记录见 plan
 * Deferred But Adjudicated。</p>
 */
public class TestOtelFacadeSpringWiring {

    private GenericApplicationContext newContext() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        RootBeanDefinition def = new RootBeanDefinition(OtelTraceFacadeRegistrar.class);
        def.setInitMethodName("init");
        def.setDestroyMethodName("destroy");
        factory.registerBeanDefinition("otelTraceFacadeRegistrar", def);
        GenericApplicationContext context = new GenericApplicationContext(factory);
        context.refresh();
        return context;
    }

    @AfterEach
    void resetProvider() {
        TraceFacadeProvider.registerInstance(null);
    }

    @Test
    public void testRegistrarBeanRegistersOtelFacade() {
        GenericApplicationContext context = newContext();
        // registrar init 后：门面为 OTel 实现（而非 no-op 默认）
        assertTrue(TraceFacadeProvider.instance() instanceof OtelTraceFacade,
                "Spring 容器 init 后 TraceFacadeProvider 必须持有 OTel 实现");

        // Spring context 销毁（destroy 回调）后回到 no-op 默认
        context.close();
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());
    }

    /**
     * bridge-otel 在测试类路径可解析（starter optional 依赖面生效的证明）。
     */
    @Test
    public void testBridgeOtelOnClasspath() throws Exception {
        Class<?> bridge = Class.forName("io.micrometer.tracing.otel.bridge.OtelTracer");
        Class<?> tracerApi = Class.forName("io.micrometer.tracing.Tracer");
        assertTrue(tracerApi.isAssignableFrom(bridge));
    }

    /**
     * OTel 门面在 Spring 测试 JVM 下工作（自建 SDK 后备路径）：span 作用域内 traceId 可读。
     */
    @Test
    public void testOtelFacadeProducesTraceIdsInSpringJvm() {
        GenericApplicationContext context = newContext();
        OtelTraceFacadeRegistrar registrar = context.getBean("otelTraceFacadeRegistrar",
                OtelTraceFacadeRegistrar.class);
        try (TraceScope scope = registrar.startSpan("spring-op", null)) {
            assertEquals(32, scope.getTraceId().length());
            assertEquals(32, TraceFacadeProvider.instance().currentTraceId().length());
        }
        // scope 关闭后：OTel 无活动 span 且无局部状态 → 读序回落返回 null（与 no-op 默认语义一致）
        assertNull(TraceFacadeProvider.instance().currentTraceId());
        context.close();
    }
}
