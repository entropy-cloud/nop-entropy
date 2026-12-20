/* Copyright (c) 2017-2026 Nop Platform. All rights reserved. */
package io.nop.devtools.recorder.ledger;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.ioc.loader.BeanContainerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * plan 2646 Phase 3（T-2）复现测试：{@code nop.devtools.recorder.touch-ledger.max-entries}
 * 配置键必须经 {@code @InjectValue} 注入
 * {@link TouchLedgerActionDecoratorCollector#getMaxEntries()}。
 *
 * <p>NopIoC {@code ClassModelBuilder.discoverDeclaredFields} 对 private 字段直接
 * {@code continue}，修复前 private 字段恒为初始化值 10000，配置键为死配置。</p>
 *
 * <p><b>beans 装配语义裁定</b>：生产 recorder-defaults.beans.xml 的
 * nopTouchLedgerActionDecoratorCollector bean 对 max-entries <b>无任何 property</b>——
 * 不存在「beans 显式 property vs 配置键默认值」的优先级冲突，{@code @InjectValue}
 * 是该字段的唯一注入路径。beans.xml 里的 {@code <constructor-arg value="10000"/>}
 * 属于另一个 bean（nopTouchLedgerStore 的每会话容量），与本配置键数值巧合、语义独立，
 * 本测试按同形态装配并保持其不变。</p>
 */
public class TestTouchLedgerCollectorCfgInjectValueWiring {

    private static final String CFG_MAX_ENTRIES = "nop.devtools.recorder.touch-ledger.max-entries";

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_MAX_ENTRIES, null);
        CoreInitialization.destroy();
    }

    private static IBeanContainer newContainerAndStart() {
        IResource resource = VirtualFileSystem.instance()
                .getResource("/nop/test/beans/touch-ledger-collector-injectvalue.beans.xml");
        IBeanContainer container = new BeanContainerBuilder((IBeanContainer) null)
                .addResource(resource)
                .build("test-touch-ledger-collector");
        container.start();
        return container;
    }

    /**
     * 配置键显式覆盖：容器装配的 bean 必须随配置变化（修复前红：恒为初始化值 10000）。
     */
    @Test
    public void testCfgOverrideInjectedIntoContainerBean() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_MAX_ENTRIES, 1234);
        IBeanContainer container = newContainerAndStart();
        try {
            TouchLedgerActionDecoratorCollector collector = (TouchLedgerActionDecoratorCollector) container
                    .getBean("testTouchLedgerActionDecoratorCollector");
            assertEquals(1234, collector.getMaxEntries(),
                    "nop.devtools.recorder.touch-ledger.max-entries must be injected via @InjectValue");
        } finally {
            container.stop();
        }
    }

    /**
     * 无配置：注入表达式行内默认 10000 生效（@InjectValue 是唯一注入路径，与生产装配一致）。
     */
    @Test
    public void testDefault10000() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_MAX_ENTRIES, null);
        IBeanContainer container = newContainerAndStart();
        try {
            TouchLedgerActionDecoratorCollector collector = (TouchLedgerActionDecoratorCollector) container
                    .getBean("testTouchLedgerActionDecoratorCollector");
            assertEquals(10_000, collector.getMaxEntries());
        } finally {
            container.stop();
        }
    }
}
