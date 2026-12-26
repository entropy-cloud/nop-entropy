package io.nop.spring.gateway.e3;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * plan 2672 WI4 Phase 4（E-3）deployment-only evidence interceptor（nop-spring-gateway
 * 独立部署模块，非产品代码）：把 auth resolver 链写入 IGatewayContext attribute
 * {@code nop.gateway.ai-auth.userPrincipal} 的身份事实落日志，作为「身份解析成功」的
 * 网关侧实测证据。挂载序在 nopAiAuthGatewayInterceptor 之后。
 */
public class UserPrincipalLogInterceptor implements IGatewayInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(UserPrincipalLogInterceptor.class);

    @Override
    public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
        Object principal = svcCtx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        if (principal instanceof GatewayTokenIdentity) {
            GatewayTokenIdentity identity = (GatewayTokenIdentity) principal;
            LOG.info("e3-userPrincipal: userId={}, roles={}, expireTime={}, scope={}",
                    identity.getUserId(), identity.getRoles(), identity.getExpireTime(),
                    identity.getScope());
        } else {
            LOG.info("e3-userPrincipal: absent (static whitelist path or skip path)");
        }
        return request;
    }
}
