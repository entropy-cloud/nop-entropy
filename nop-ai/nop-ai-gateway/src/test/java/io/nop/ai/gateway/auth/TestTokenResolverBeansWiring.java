package io.nop.ai.gateway.auth;

import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.interceptor.AiAuthGatewayInterceptor;
import io.nop.ioc.loader.AppBeanContainerLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2672 WI4 Phase 4（E-3）live-defect 回归钉子：部署面 gateway-defaults.beans.xml 的
 * {@code ioc:collect-beans by-type} 装配必须能收集「仅声明 {@code ioc:type} 接口」的
 * resolver 实现 bean。
 *
 * <p>实测缺陷（2026-12-24，E-3 C1 用例捕获）：collect-beans 配置
 * {@code only-concrete-classes="true"} 时，{@code BeanDefinition.isConcreteClass()} 只看
 * beanTypes（ioc:type 覆盖后 = 接口，不含实现类）→ 接口类型判定 not concrete → 被过滤，
 * 部署面 resolver 链恒为空，auth 静默降级到 validKeys 白名单（fail-open 反契约）。
 * 修复 = 装配面去掉 only-concrete-classes；本测试导入真实 gateway-defaults.beans.xml +
 * ioc:type-only resolver bean 钉住该语义，防止回归。</p>
 */
public class TestTokenResolverBeansWiring {

    private static IBeanContainer container;

    @BeforeAll
    public static void setUp() {
        // REGISTER_COMPONENT 级初始化：同 TestFeishuConnectorIoC 先例（同 JVM 仅允许一个
        // OrmSessionFactoryBean 的全局约束下绕开 FULL 级初始化）
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
        IResource resource = VirtualFileSystem.instance()
                .getResource("/test/beans/test-token-resolver-wiring.beans.xml");
        container = new AppBeanContainerLoader().loadFromResource("test-token-resolver-wiring", resource);
        container.start();
    }

    @AfterAll
    public static void tearDown() {
        CoreInitialization.destroy();
    }

    @SuppressWarnings("unchecked")
    private static List<IGatewayTokenResolver> getTokenResolvers() throws Exception {
        Object interceptor = container.getBean("nopAiAuthGatewayInterceptor");
        assertNotNull(interceptor, "nopAiAuthGatewayInterceptor bean must exist");
        assertEquals(AiAuthGatewayInterceptor.class, interceptor.getClass());
        Field field = AiAuthGatewayInterceptor.class.getDeclaredField("tokenResolvers");
        field.setAccessible(true);
        return (List<IGatewayTokenResolver>) field.get(interceptor);
    }

    @Test
    void iocTypeOnlyResolverBeansMustBeCollected() throws Exception {
        List<IGatewayTokenResolver> resolvers = getTokenResolvers();
        assertEquals(2, resolvers.size(),
                "both ioc:type-only resolver beans must be collected (only-concrete-classes regression)");
    }

    @Test
    void resolverChainMustFollowIocSortOrder() throws Exception {
        List<IGatewayTokenResolver> resolvers = getTokenResolvers();
        assertEquals(TestResolverImpls.StubVirtualKeyResolver.class, resolvers.get(0).getClass(),
                "sort-order 100 (virtual key stub) must come first");
        assertEquals(TestResolverImpls.StubJwtResolver.class, resolvers.get(1).getClass(),
                "sort-order 200 (jwt stub) must come second");
    }

    @Test
    void jwtFormTokenMustBeSupportedByJwtResolver() {
        IGatewayTokenResolver jwtResolver = (IGatewayTokenResolver) container.getBean("testJwtTokenResolver");
        assertNotNull(jwtResolver);
        assertTrue(jwtResolver.supports("aaa.bbb.ccc"), "JWT-form token must be supported by the jwt resolver");
    }
}
