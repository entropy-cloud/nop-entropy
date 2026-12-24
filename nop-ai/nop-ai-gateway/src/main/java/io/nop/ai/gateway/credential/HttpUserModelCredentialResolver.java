package io.nop.ai.gateway.credential;

import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.json.JSON;
import io.nop.commons.util.StringHelper;
import io.nop.http.api.client.HttpRequest;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.client.IHttpResponse;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 外部发证接口 HTTP 适配器（plan 2673 WI5 Phase 2，IUserModelCredentialResolver 第二实现，
 * 评审 Minor 契约）：POST JSON（userId/modelClass/model）→ 响应
 * （accountKey / accountBaseUrl? / validUntilMs?）。
 *
 * <p><b>fail-closed（裁定）</b>：超时 / HTTP 非 2xx / 响应非合法 JSON / 缺 accountKey →
 * 抛 {@code nop.err.ai.gateway.credential-service-failed}（建议 httpStatus 403），绝不降级放行。
 * 结果写进程内缓存（键 = (userId, provider, modelClass, model)，provider 入键防同类同名跨 provider 串号；TTL = cacheTtlMs，
 * 响应 validUntilMs 更小则取响应值）。
 *
 * <p><b>装配契约</b>：仅在部署显式把本 bean 接入消费方（failover 拦截器 credentialResolver
 * 注入点）且 {@code nop.gateway.ai-auth.credential-service.url} 非空时生效；url 为空即调用
 * = fail-closed 抛错（不静默直通）。无列表能力 → {@link #checkAccess(String)} 契约 = 直通
 * （per-candidate fail-closed 由 resolve 在游走期执行，见接口 javadoc）。
 */
public class HttpUserModelCredentialResolver implements IUserModelCredentialResolver {

    private static final Logger LOG = LoggerFactory.getLogger(HttpUserModelCredentialResolver.class);

    private String url;
    private int timeoutMs = 3000;
    private long cacheTtlMs = 60000L;
    @Inject
    protected IHttpClient httpClient;

    private final ConcurrentMap<String, UserModelCredential> cache = new ConcurrentHashMap<>();

    /**
     * {@code @Inject} 按类型注入（NopIoC，VirtualKeyTokenResolver 同款）；setter 供测试
     * stub 注入。容器无 IHttpClient 时 resolve 走 fail-closed（http client not configured）。
     */
    public void setHttpClient(IHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUrl() {
        return url;
    }

    public void setTimeoutMs(int timeoutMs) {
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("HttpUserModelCredentialResolver timeoutMs must be > 0: " + timeoutMs);
        }
        this.timeoutMs = timeoutMs;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setCacheTtlMs(long cacheTtlMs) {
        if (cacheTtlMs < 0) {
            throw new IllegalArgumentException(
                    "HttpUserModelCredentialResolver cacheTtlMs must be >= 0: " + cacheTtlMs);
        }
        this.cacheTtlMs = cacheTtlMs;
    }

    public long getCacheTtlMs() {
        return cacheTtlMs;
    }

    public IHttpClient getHttpClient() {
        return httpClient;
    }

    @Override
    public UserModelCredential resolve(String userId, String provider, String model, String modelClass) {
        if (StringHelper.isEmpty(userId)) {
            return null;
        }
        long now = System.currentTimeMillis();
        String cacheKey = userId + "|" + provider + "|" + modelClass + "|" + model;
        UserModelCredential cached = cache.get(cacheKey);
        if (cached != null && cached.getValidUntilMs() > now) {
            return cached;
        }
        UserModelCredential credential = issueCredential(userId, modelClass, model, now);
        if (credential == null) {
            // fail-closed：响应缺 accountKey 等拒绝形态统一抛错，不返回 null 放行
            // （Minimum Rules #24）；发证调用失败路径已在 issueCredential 内抛错。
            throw reject(userId, "credential service response missing accountKey");
        }
        cache.put(cacheKey, credential);
        return credential;
    }

    @Override
    public void checkAccess(String userId) {
        if (StringHelper.isEmpty(userId)) {
            return;
        }
        // 无列表能力（接口契约）：预检直通，per-candidate fail-closed 由 resolve 游走期执行。
        LOG.debug("nop.ai.gateway.credential-service.check-access-pass-through:userId={}", userId);
    }

    private UserModelCredential issueCredential(String userId, String modelClass, String model, long now) {
        if (httpClient == null) {
            throw reject(userId, "http client not configured");
        }
        if (StringHelper.isEmpty(url)) {
            throw reject(userId, "credential-service.url not configured");
        }
        Map<String, Object> payload = Map.of(
                "userId", userId,
                "modelClass", modelClass == null ? "" : modelClass,
                "model", model == null ? "" : model);
        HttpRequest request = new HttpRequest();
        request.setUrl(url);
        request.setMethod("POST");
        request.header("content-type", "application/json");
        request.setBody(JSON.stringify(payload).getBytes(StandardCharsets.UTF_8));
        IHttpResponse response;
        try {
            response = httpClient.fetchAsync(request, null)
                    .toCompletableFuture().get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw reject(userId, "credential service call interrupted");
        } catch (Exception e) {
            throw reject(userId, "credential service call failed/timeout: " + e.getMessage());
        }
        if (response == null || response.getHttpStatus() < 200 || response.getHttpStatus() >= 300) {
            throw reject(userId, "credential service returned non-2xx: "
                    + (response == null ? "null" : response.getHttpStatus()));
        }
        String body = response.getBodyAsString();
        Object parsed;
        try {
            parsed = JSON.parseNonStrict(body);
        } catch (Exception e) {
            throw reject(userId, "credential service returned invalid JSON");
        }
        if (!(parsed instanceof Map)) {
            throw reject(userId, "credential service response is not a JSON object");
        }
        Object accountKey = ((Map<?, ?>) parsed).get("accountKey");
        if (!(accountKey instanceof String) || StringHelper.isEmpty((String) accountKey)) {
            return null;
        }
        Object baseUrl = ((Map<?, ?>) parsed).get("accountBaseUrl");
        Object validUntil = ((Map<?, ?>) parsed).get("validUntilMs");
        long validUntilMs = now + cacheTtlMs;
        if (validUntil instanceof Number) {
            long fromResponse = ((Number) validUntil).longValue();
            if (fromResponse > 0 && fromResponse < validUntilMs) {
                validUntilMs = fromResponse;
            }
        }
        String accountBaseUrl = baseUrl instanceof String && !StringHelper.isEmpty((String) baseUrl)
                ? (String) baseUrl : null;
        return new UserModelCredential(null, (String) accountKey, accountBaseUrl, validUntilMs);
    }

    private static NopException reject(String userId, String msg) {
        return new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_CREDENTIAL_SERVICE_FAILED)
                .param(NopAiGatewayErrors.ARG_USER_ID, userId)
                .param(NopAiGatewayErrors.ARG_MSG, msg);
    }
}
