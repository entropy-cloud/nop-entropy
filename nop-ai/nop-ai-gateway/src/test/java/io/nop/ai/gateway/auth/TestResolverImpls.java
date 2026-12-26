package io.nop.ai.gateway.auth;

import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.GatewayTokenShapes;
import io.nop.gateway.core.auth.IGatewayTokenResolver;

import java.util.Collections;
import java.util.List;

/**
 * Test-only resolver impls（plan 2672 WI4 E-3 回归钉子）：本测试钉的是
 * gateway-defaults.beans.xml 真实 collect-beans 装配对「仅声明 ioc:type 接口」bean 的
 * 收集语义，不依赖 DAO/ORM 运行时（真实 VirtualKeyTokenResolver 的 DAO 行为由
 * TestVirtualKeyTokenResolver 覆盖）。
 */
public class TestResolverImpls {

    public static class StubVirtualKeyResolver implements IGatewayTokenResolver {
        @Override
        public boolean supports(String token) {
            return token != null && !token.isEmpty() && !GatewayTokenShapes.isJwtForm(token);
        }

        @Override
        public GatewayTokenIdentity resolve(String token) {
            return new GatewayTokenIdentity("stub-vk", Collections.emptyList(), null, null, null, "stub-hash");
        }
    }

    public static class StubJwtResolver implements IGatewayTokenResolver {
        @Override
        public boolean supports(String token) {
            return GatewayTokenShapes.isJwtForm(token);
        }

        @Override
        public GatewayTokenIdentity resolve(String token) {
            List<String> roles = Collections.singletonList("stub-role");
            return new GatewayTokenIdentity("stub-jwt", roles, null, null, null, "stub-jwt-hash");
        }
    }

    private TestResolverImpls() {
    }
}
