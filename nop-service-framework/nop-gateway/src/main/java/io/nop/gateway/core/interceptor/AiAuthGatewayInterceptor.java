package io.nop.gateway.core.interceptor;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.ApiHeaders;
import io.nop.gateway.GatewayRejectException;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.http.api.HttpStatus;
import io.nop.http.api.server.IHttpServerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * AI 路由鉴权拦截器（plan 2672 WI4）：token 判定改为按序 resolver 链
 * （03-multi-user-access-design.md §3.1/§3.3）。
 *
 * <p>解析顺序契约：按注册序尝试 resolver，第一个「适用且成功」的 resolver 胜出；
 * 「适用但失败」（resolver 抛 {@link NopException}）即拒绝，不继续尝试后续
 * resolver（防止降级绕过）。链空或全部 not-supported → 白名单兜底 → 仍不适用
 * 则 401 fail-closed。</p>
 *
 * <p>过渡期白名单（Decision #2）：既有 {@code validKeys} 配置保留为等价内置静态
 * resolver，位于链末位兜底；仅当 validKeys 非空时适用（空集合 = not-supported，
 * 维持 fail-closed 空集合拒绝现状）。未注入任何 resolver 时行为与迁移前逐字节
 * 一致（单用户零回归钉子）。</p>
 *
 * <p>401/403 出口：resolver 建议状态码（NopException.getStatus()）→ 拒绝响应
 * status → 经 route 级错误映射扩展点（{@code nopGatewayErrorResponseMapper_<routeId>}，
 * plan 2671 WI3）统一转 OpenAI AUTH_INVALID error wire，统一文案防枚举。</p>
 */
public class AiAuthGatewayInterceptor implements IGatewayInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(AiAuthGatewayInterceptor.class);

    private List<String> validKeys = new ArrayList<>();
    private List<String> skipPathPatterns = new ArrayList<>();
    /**
     * resolver 链（注册序）。null/空 = 未注入任何 resolver → 纯白名单行为（零回归）。
     */
    private List<IGatewayTokenResolver> tokenResolvers = Collections.emptyList();

    public void setValidKeys(List<String> validKeys) {
        // null 归一为空集合：空集合 = 拒绝所有请求（fail-closed），避免 onRequest 中 NPE
        this.validKeys = validKeys == null ? new ArrayList<>() : validKeys;
    }

    public void setSkipPathPatterns(List<String> skipPathPatterns) {
        this.skipPathPatterns = skipPathPatterns;
    }

    public void setTokenResolvers(List<IGatewayTokenResolver> tokenResolvers) {
        this.tokenResolvers = tokenResolvers == null ? Collections.emptyList() : tokenResolvers;
    }

    @Override
    public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
        // 白名单路径跳过认证
        if (isSkipPath(svcCtx.getRequestPath())) {
            return request;
        }

        // header key 必须用小写读取：生产链路上 Vertx/Servlet 实现均已把 header key
        // 统一小写化（见 IHttpServerContext.HEADER_AUTHORIZATION 平台约定），混合大小写
        // 读取永远取到 null，会导致启用即全量 401
        String authHeader = ApiHeaders.getStringHeader(request.getHeaders(),
                IHttpServerContext.HEADER_AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            LOG.warn("Missing or invalid Authorization header");
            throw reject(HttpStatus.SC_UNAUTHORIZED);
        }

        String token = authHeader.substring(IHttpServerContext.BEARER_PREFIX.length()).trim();

        // resolver 链：按注册序，第一个「适用且成功」胜出；「适用但失败」即拒绝
        for (IGatewayTokenResolver resolver : tokenResolvers) {
            if (!resolver.supports(token)) {
                continue;
            }
            GatewayTokenIdentity identity = resolveOrReject(resolver, token);
            // 身份写入 IGatewayContext attribute（03-design §3.4），后端组件不重复解析 token
            svcCtx.setAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL, identity);
            return request;
        }

        // 白名单兜底（Decision #2，链末位）：仅 validKeys 非空时适用
        if (!validKeys.contains(token)) {
            // 凭证不得明文落日志：只记录前 4 位 + 长度，防日志聚合系统泄漏可用凭证
            LOG.warn("Invalid API key: {}", maskKey(token));
            throw reject(HttpStatus.SC_UNAUTHORIZED);
        }

        return request;
    }

    private GatewayTokenIdentity resolveOrReject(IGatewayTokenResolver resolver, String token) {
        try {
            GatewayTokenIdentity identity = resolver.resolve(token);
            if (identity == null || identity.getUserId() == null || identity.getUserId().isEmpty()) {
                // 解析结果为空按失败处理，不产生匿名用户（03-design §3.2）
                LOG.warn("Token resolver [{}] returned empty identity for key: {}",
                        resolver.getClass().getSimpleName(), maskKey(token));
                throw reject(HttpStatus.SC_UNAUTHORIZED);
            }
            return identity;
        } catch (GatewayRejectException e) {
            throw e;
        } catch (NopException e) {
            // 适用但失败即拒绝，不降级到后续 resolver/白名单；出口取建议状态码
            //（缺省 401），经错误映射扩展点统一 AUTH_INVALID wire，防枚举
            int status = e.getStatus() > 0 ? e.getStatus() : HttpStatus.SC_UNAUTHORIZED;
            LOG.warn("Token resolver [{}] rejected key: {}", resolver.getClass().getSimpleName(),
                    maskKey(token));
            throw reject(status);
        } catch (Exception e) {
            // 实现抛非 NopException（基础设施故障等）同样 fail-closed，不静默放行
            LOG.warn("Token resolver [{}] failed, rejecting: {}", resolver.getClass().getSimpleName(),
                    e.toString());
            throw reject(HttpStatus.SC_UNAUTHORIZED);
        }
    }

    private static GatewayRejectException reject(int status) {
        ApiResponse<?> rejected = ApiResponse.buildSuccess(null);
        rejected.setHttpStatus(status);
        return new GatewayRejectException(rejected);
    }

    static String maskKey(String token) {
        if (token == null || token.isEmpty()) {
            return "***";
        }
        if (token.length() <= 8) {
            return "***len=" + token.length();
        }
        return token.substring(0, 4) + "***len=" + token.length();
    }

    private boolean isSkipPath(String path) {
        if (skipPathPatterns == null || path == null) {
            return false;
        }
        for (String pattern : skipPathPatterns) {
            if (path.startsWith(pattern) || path.equals(pattern)) {
                return true;
            }
        }
        return false;
    }
}
