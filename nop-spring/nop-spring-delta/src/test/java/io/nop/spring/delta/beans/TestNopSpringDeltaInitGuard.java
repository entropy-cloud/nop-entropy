package io.nop.spring.delta.beans;

import io.nop.core.initialize.CoreInitialization;
import io.nop.core.module.ModuleManager;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.spring.delta.SpringDeltaVfsDiscovery;
import io.nop.spring.delta.mybatis.NopMybatisSessionFactoryCustomizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.SimpleBeanDefinitionRegistry;
import org.springframework.core.type.AnnotationMetadata;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C4-004（原 plan 2562 裁定 G 的 typed-guard 载体）现状：spring-delta 不再要求宿主
 * 预初始化平台，而是自行装配 VFS 并发现模块资源（复用 Nop 的 VFS 实现零件）。本类
 * 保留原载体文件名以便追溯，断言改为钉住"未初始化 CoreInit 时装配期发现仍有效"：
 * 两个 F3 孪生站点都必须能独立触发发现，且不再抛出
 * {@code nop.err.spring-delta.core-not-initialized}。
 *
 * <p>隔离：本模块只有这一个测试类，fork 内 CoreInitialization 静态状态天然未初始化；
 * VFS 由 {@link SpringDeltaVfsDiscovery#destroyOwned()} 逐用例回收（只回收本类装配的实例）。
 */
public class TestNopSpringDeltaInitGuard {

    @BeforeEach
    void resetVfs() {
        SpringDeltaVfsDiscovery.destroyOwned();
    }

    @AfterEach
    void cleanupVfs() {
        SpringDeltaVfsDiscovery.destroyOwned();
    }

    @Test
    void registrarDiscoversSpringBeansWithoutCoreInitialization() {
        assertFalse(CoreInitialization.isInitialized(), "isolation premise: no platform init");

        BeanDefinitionRegistry registry = new SimpleBeanDefinitionRegistry();
        new NopBeansAutoConfiguration.NopBeansRegistrar().registerBeanDefinitions(
                AnnotationMetadata.introspect(Object.class), registry);

        assertTrue(VirtualFileSystem.isInitialized(),
                "spring-delta must assemble its own VFS during refresh");
        assertFalse(ModuleManager.instance().getEnabledModules(false).isEmpty(),
                "module discovery must work without CoreInitialization");
        assertTrue(registry.containsBeanDefinition("nopBaseMapper"),
                "spring-*.beans.xml must be loaded into the Spring registry");
    }

    @Test
    void mybatisCustomizerDiscoversMappersWithoutCoreInitialization() {
        assertFalse(CoreInitialization.isInitialized(), "isolation premise: no platform init");

        new NopMybatisSessionFactoryCustomizer().customize(new SqlSessionFactoryBean());

        assertTrue(VirtualFileSystem.isInitialized(),
                "the mybatis twin must use the same independent VFS discovery");
        assertFalse(ModuleManager.instance().getEnabledModules(false).isEmpty(),
                "module discovery must work without CoreInitialization");
    }
}
