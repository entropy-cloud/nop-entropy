/* Copyright (c) 2017-2026 Nop Platform. All rights reserved. */
package io.nop.biz.decorator;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.ioc.loader.BeanContainerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2646 Phase 3（T-2）复现测试：{@code nop.trace.biz-span.enabled} 配置键必须经
 * {@code @InjectValue} 注入 {@link TraceBizActionDecoratorCollector#isEnabled()}。
 *
 * <p>NopIoC {@code ClassModelBuilder.discoverDeclaredFields} 对 private 字段直接
 * {@code continue}，因此修复前 private 字段永不被注入，值恒为初始化值 true——
 * 配置键为死配置。生产 biz-defaults.beans.xml 对该 bean 亦无 enabled 的 property，
 * {@code @InjectValue} 是唯一注入路径（非 property vs 注解的优先级问题）。</p>
 */
public class TestTraceCollectorCfgInjectValueWiring {

    private static final String CFG_ENABLED = "nop.trace.biz-span.enabled";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_ENABLED, null);
        CoreInitialization.destroy();
    }

    private static IBeanContainer newContainerAndStart() {
        IResource resource = VirtualFileSystem.instance()
                .getResource("/nop/test/beans/trace-collector-injectvalue.beans.xml");
        IBeanContainer container = new BeanContainerBuilder((IBeanContainer) null)
                .addResource(resource)
                .build("test-trace-collector");
        container.start();
        return container;
    }

    /**
     * 配置键显式关闭：容器装配的 bean 必须随配置变化（修复前红：private 字段不被注入，恒 true）。
     */
    @Test
    public void testCfgFalseInjectedIntoContainerBean() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_ENABLED, false);
        IBeanContainer container = newContainerAndStart();
        try {
            TraceBizActionDecoratorCollector collector = (TraceBizActionDecoratorCollector) container
                    .getBean("testTraceBizActionDecoratorCollector");
            assertNotNull(collector);
            assertFalse(collector.isEnabled(),
                    "nop.trace.biz-span.enabled=false must be injected via @InjectValue");
        } finally {
            container.stop();
        }
    }

    /**
     * 无配置：注入表达式的行内默认值 true 生效（与字段初始化值一致，钉住默认语义）。
     */
    @Test
    public void testDefaultTrue() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_ENABLED, null);
        IBeanContainer container = newContainerAndStart();
        try {
            TraceBizActionDecoratorCollector collector = (TraceBizActionDecoratorCollector) container
                    .getBean("testTraceBizActionDecoratorCollector");
            assertTrue(collector.isEnabled());
        } finally {
            container.stop();
        }
    }
}
