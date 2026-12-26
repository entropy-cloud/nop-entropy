package io.nop.gateway.core.interceptor;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.exceptions.NopException;
import io.nop.gateway.GatewayRejectException;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.context.IGatewayContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * plan 2672 WI4 Phase 3：resolver 链判定单元测试——注册序尝试、第一个「适用且成功」
 * 胜出、「适用但失败」即拒绝不降级、链空/全 not-supported → 白名单兜底 → 401
 * fail-closed；userPrincipal attribute 写入断言。
 */
class AiAuthGatewayInterceptorChainTest {

    /** 计数 resolver：记录调用序，supports/resolve 行为可编程（接线/顺序断言用）。 */
    static final class CountingResolver implements IGatewayTokenResolver {
        final String name;
        final boolean supported;
        final GatewayTokenIdentity identity;
        final RuntimeException failure;
        int supportsCalls;
        int resolveCalls;

        CountingResolver(String name, boolean supported, GatewayTokenIdentity identity,
                         RuntimeException failure) {
            this.name = name;
            this.supported = supported;
            this.identity = identity;
            this.failure = failure;
        }

        @Override
        public boolean supports(String token) {
            supportsCalls++;
            return supported;
        }

        @Override
        public GatewayTokenIdentity resolve(String token) {
            resolveCalls++;
            if (failure != null) {
                throw failure;
            }
            return identity;
        }
    }

    private static GatewayTokenIdentity identity(String userId) {
        return new GatewayTokenIdentity(userId, List.of("role-a"), null, "group-a,big-model", 1000L, "hash-a");
    }

    private AiAuthGatewayInterceptor interceptor(IGatewayTokenResolver... resolvers) {
        AiAuthGatewayInterceptor interceptor = new AiAuthGatewayInterceptor();
        interceptor.setTokenResolvers(List.of(resolvers));
        return interceptor;
    }

    private ApiRequest<Map<String, String>> request(String token) {
        ApiRequest<Map<String, String>> request = ApiRequest.build(Map.of());
        request.setHeaders(Map.of("authorization", "Bearer " + token));
        return request;
    }

    private IGatewayContext context() {
        GatewayContextImpl ctx = new GatewayContextImpl();
        ctx.setRequestPath("/v1/chat/completions");
        ctx.setRequest(ApiRequest.build(Map.of()));
        return ctx;
    }

    @Test
    void firstApplicableAndSuccessfulResolver_wins() {
        CountingResolver second = new CountingResolver("second", true, identity("user-2"), null);
        AiAuthGatewayInterceptor interceptor = interceptor(
                new CountingResolver("first", false, null, null), second);

        assertDoesNotThrow(() -> interceptor.onRequest(request("tok-1"), context()));
        assertEquals(1, second.resolveCalls, "第二个 resolver 应被尝试并胜出");
        assertEquals(1, second.supportsCalls);
    }

    @Test
    void applicableButFailed_rejectsWithoutFallingThrough() {
        // 第一个 resolver 适用但失败（401 建议）→ 必须拒绝，第二个 resolver 与白名单都不得被尝试
        CountingResolver failing = new CountingResolver("failing", true, null,
                new NopException(io.nop.api.core.ApiErrors.ERR_CHECK_INVALID_ARGUMENT).status(401));
        CountingResolver succeeding = new CountingResolver("succeeding", true, identity("user-2"), null);
        AiAuthGatewayInterceptor interceptor = interceptor(failing, succeeding);
        interceptor.setValidKeys(List.of("tok-1"));

        GatewayRejectException e = assertThrows(GatewayRejectException.class,
                () -> interceptor.onRequest(request("tok-1"), context()));
        assertEquals(401, e.getRejectionResponse().getHttpStatus());
        assertEquals(1, failing.resolveCalls);
        assertEquals(0, succeeding.supportsCalls, "适用但失败不得降级到后续 resolver");
    }

    @Test
    void resolverSuggested403_convertedTo403Exit() {
        // Decision #6：本计划无 403 生产者，但建议状态码转换通道保留（03-design §3.2）
        CountingResolver forbidden = new CountingResolver("f", true, null,
                new NopException(io.nop.api.core.ApiErrors.ERR_CHECK_INVALID_ARGUMENT).status(403));
        GatewayRejectException e = assertThrows(GatewayRejectException.class,
                () -> interceptor(forbidden).onRequest(request("tok"), context()));
        assertEquals(403, e.getRejectionResponse().getHttpStatus());
    }

    @Test
    void resolverInfrastructureFailure_failsClosed401() {
        // 非 NopException（基础设施故障）同样 fail-closed，不静默放行（rule #24）
        CountingResolver broken = new CountingResolver("broken", true, null,
                new IllegalStateException("db down"));
        GatewayRejectException e = assertThrows(GatewayRejectException.class,
                () -> interceptor(broken).onRequest(request("tok"), context()));
        assertEquals(401, e.getRejectionResponse().getHttpStatus());
    }

    @Test
    void emptyIdentity_treatedAsFailure() {
        CountingResolver anonymous = new CountingResolver("anon", true,
                new GatewayTokenIdentity(null, null, null, null, null, null), null);
        assertThrows(GatewayRejectException.class,
                () -> interceptor(anonymous).onRequest(request("tok"), context()));
        CountingResolver nullIdentity = new CountingResolver("null", true, null, null);
        assertThrows(GatewayRejectException.class,
                () -> interceptor(nullIdentity).onRequest(request("tok"), context()));
    }

    @Test
    void success_writesUserPrincipalAttribute() {
        GatewayTokenIdentity identity = identity("user-1");
        CountingResolver resolver = new CountingResolver("r", true, identity, null);
        IGatewayContext ctx = context();
        interceptor(resolver).onRequest(request("tok"), ctx);
        assertSame(identity, ctx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL));
    }

    @Test
    void noResolverApplicable_whitelistFallback() {
        // 全 not-supported → 白名单兜底（Decision #2 链末位）；白名单命中 → 放行
        AiAuthGatewayInterceptor interceptor = interceptor(
                new CountingResolver("jwt-only", false, null, null));
        interceptor.setValidKeys(List.of("static-key"));
        assertDoesNotThrow(() -> interceptor.onRequest(request("static-key"), context()));
        // 白名单未命中 → 401
        assertThrows(GatewayRejectException.class,
                () -> interceptor.onRequest(request("other-key"), context()));
    }

    @Test
    void emptyResolverList_legacyWhitelistBehaviorUnchanged() {
        // 零回归钉子：未注入 resolver 时行为与迁移前逐字节一致
        AiAuthGatewayInterceptor interceptor = new AiAuthGatewayInterceptor();
        interceptor.setValidKeys(List.of("sk-test-key"));
        assertDoesNotThrow(() -> interceptor.onRequest(request("sk-test-key"), context()));
        assertThrows(GatewayRejectException.class,
                () -> interceptor.onRequest(request("sk-bad"), context()));
    }

    @Test
    void emptyValidKeysAndNoResolver_failsClosed() {
        AiAuthGatewayInterceptor interceptor = new AiAuthGatewayInterceptor();
        interceptor.setTokenResolvers(List.of());
        interceptor.setValidKeys(List.of());
        assertThrows(GatewayRejectException.class,
                () -> interceptor.onRequest(request("anything"), context()));
    }
}
