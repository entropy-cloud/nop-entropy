package io.nop.ai.gateway.audit;

import io.nop.ai.gateway.cost.CostCalculator;
import io.nop.ai.gateway.usage.UsageQuotaManager;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.time.CoreMetrics;
import io.nop.commons.util.StringHelper;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import io.nop.gateway.core.interceptor.IGatewayInvocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * AI 路由请求审计拦截器（plan 2675 WI7 Phase 2，Decision D5）。
 *
 * <p><b>D5 落点裁定（按实现面最小化）</b>：选<b>新拦截器</b>而非扩展 nop-gateway
 * {@code LoggingInterceptor} AI 分支——nop-gateway 不依赖 nop-ai-*（03-design §四.4 既定
 * 边界），tokenHash/userPrincipal 消费面全部在 nop-ai-gateway；独立拦截器零改动既有
 * logging 语义，挂载点由部署侧 gateway.xml 控制（MOUNT CONTRACT：bean 注册 ≠ 生效）。</p>
 *
 * <p><b>日志字段</b>：userId / model / backend accountKey(masked) / tokenHash(masked) /
 * 结果（状态码或 error 类名）/ 耗时 ms / 用量摘要（p/c/t，usage 缺失 = 0/0/0）。</p>
 *
 * <p><b>脱敏纪律（03-design §3.6，防泄漏测试钉子 = {@code AiAuditGatewayInterceptorTest}）</b>：
 * token / 真实 apiKey / Authorization 头绝不落日志——accountKey 与 tokenHash 只按
 * {@link #maskSecret}（前 4 位 + 长度，{@code AiAuthGatewayInterceptor.maskKey} 同款语义，
 * 本地复制避免 nop-gateway 面 Hard Stop 扩面）形态输出；本拦截器从不读取 Authorization 头。</p>
 *
 * <p><b>身份缺失（rule #24）</b>：userPrincipal null（本地适配器/直通形态）→
 * userId 与 tokenHash 记 {@code null} 显式落日志，不跳过审计。</p>
 */
public class AiAuditGatewayInterceptor implements IGatewayInterceptor {

    /**
     * 审计日志 logger 名（独立于请求日志，便于采集侧单独消费）。
     */
    public static final String AUDIT_LOGGER_NAME = "nop.ai.gateway.audit";

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger(AUDIT_LOGGER_NAME);

    private static final String ATTR_START_NANOS = "nop.ai.gateway.audit.startNanos";
    private static final String ATTR_AUDITED = "nop.ai.gateway.audit.done";

    @Override
    public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
        svcCtx.setAttribute(ATTR_START_NANOS, CoreMetrics.nanoTime());
        return request;
    }

    @Override
    public CompletionStage<ApiResponse<?>> invoke(IGatewayInvocation invocation, ApiRequest<?> request,
                                                  IGatewayContext svcCtx) {
        return invocation.proceedInvoke(request, svcCtx).whenComplete((resp, err) ->
                auditOnce(svcCtx, request, err != null ? null : resp,
                        err != null ? err.getClass().getSimpleName() : null));
    }

    @Override
    public ApiResponse<?> onResponse(ApiResponse<?> response, IGatewayContext svcCtx) {
        // invoke 的 whenComplete 已覆盖非流式出口；onResponse 兜底（部分路由形态不经
        // invoke 包装时保证审计可见），auditOnce 幂等去重。
        auditOnce(svcCtx, svcCtx != null ? svcCtx.getRequest() : null, response, null);
        return response;
    }

    @Override
    public ApiResponse<?> onError(Throwable exception, IGatewayContext svcCtx) {
        auditOnce(svcCtx, svcCtx != null ? svcCtx.getRequest() : null, null,
                exception != null ? exception.getClass().getSimpleName() : "error");
        // 纯观测 rethrow：不改错误出口语义（B-17/B-18 契约不变）
        throw io.nop.api.core.exceptions.NopException.adapt(exception);
    }

    @Override
    public void onStreamComplete(IGatewayContext svcCtx) {
        auditOnce(svcCtx, svcCtx != null ? svcCtx.getRequest() : null, null, null);
    }

    @Override
    public Object onStreamError(Throwable exception, IGatewayContext svcCtx) {
        auditOnce(svcCtx, svcCtx != null ? svcCtx.getRequest() : null, null,
                exception != null ? exception.getClass().getSimpleName() : "error");
        throw io.nop.api.core.exceptions.NopException.adapt(exception);
    }

    /**
     * 幂等审计出口：一次请求只落一条审计记录（invoke / onResponse / onError /
     * onStreamComplete / onStreamError 多出口竞达时首达者胜）。
     */
    private void auditOnce(IGatewayContext svcCtx, ApiRequest<?> request, ApiResponse<?> resp,
                           String errorName) {
        if (svcCtx == null) {
            return;
        }
        if (svcCtx.getAttribute(ATTR_AUDITED) != null) {
            return;
        }
        svcCtx.setAttribute(ATTR_AUDITED, Boolean.TRUE);
        try {
            writeAudit(svcCtx, request, resp, errorName);
        } catch (Exception e) {
            // 审计失败不影响响应路径（log-and-continue；审计缺口经 WARN 可观测）
            LoggerFactory.getLogger(AiAuditGatewayInterceptor.class)
                    .warn("nop.ai.gateway.audit-write-failed", e);
        }
    }

    private void writeAudit(IGatewayContext svcCtx, ApiRequest<?> request, ApiResponse<?> resp,
                            String errorName) {
        GatewayTokenIdentity identity = identityOf(svcCtx);
        String userId = identity != null ? identity.getUserId() : null;
        String tokenHash = identity != null && !StringHelper.isEmpty(identity.getTokenHash())
                ? maskSecret(identity.getTokenHash()) : "null";
        String accountKey = request != null
                ? maskSecret(request.getStringProperty(io.nop.ai.gateway.failover.FailoverConstants.PROP_ACCOUNT_KEY))
                : "***";
        String model = modelOf(request);
        long elapsedMs = elapsedMs(svcCtx);
        String result;
        if (errorName != null) {
            result = "error:" + errorName;
        } else if (resp != null) {
            result = String.valueOf(resp.getHttpStatus());
        } else {
            result = "stream";
        }
        long[] usage = UsageQuotaManager.extractUsageTotals(resp != null ? resp.getData() : null);
        if (usage == null) {
            Object stash = svcCtx.getAttribute(UsageQuotaManager.ATTR_STREAM_USAGE_TOTALS);
            if (stash instanceof long[]) {
                usage = (long[]) stash;
            }
        }
        String usageSummary = usage != null
                ? usage[UsageQuotaManager.IDX_PROMPT] + "/" + usage[UsageQuotaManager.IDX_COMPLETION]
                + "/" + usage[UsageQuotaManager.IDX_TOTAL]
                : "0/0/0";

        // plan 2683 Phase 2（方案 B 裁定，review Minor 修复）：审计处复用单点折算函数
        // {@link CostCalculator#computeCostCredit} 同口径重折算，而非复用记账侧 attr——
        // failover 非流式记账发生在 whenCompleteBody 异步回调，与 audit 首达 auditOnce 的
        // 先后由部署链序决定、编码期不可核实，attr 方案存在真实竞态窗口；重折算输入
        // （provider/model/usage）与记账完全同源，口径由单点函数保证不漂移。
        // 无定价视图 → 输出 none（缺表直通 D1；输出 none 而非省略，保持行格式稳定可解析）。
        String costProvider = request != null
                ? request.getStringProperty(io.nop.ai.gateway.failover.FailoverConstants.PROP_PROVIDER)
                : null;
        long costPrompt = usage != null ? usage[UsageQuotaManager.IDX_PROMPT] : 0L;
        long costCompletion = usage != null ? usage[UsageQuotaManager.IDX_COMPLETION] : 0L;
        Long costCredit = CostCalculator.computeCostCredit(costProvider, model, costPrompt, costCompletion);

        AUDIT_LOG.info("ai-audit: userId={}, model={}, accountKey={}, tokenHash={}, result={}, "
                        + "elapsedMs={}, usage(prompt/completion/total)={}, costCredit={}",
                userId, model, accountKey, tokenHash, result, elapsedMs, usageSummary,
                costCredit != null ? costCredit : "none");
    }

    private static long elapsedMs(IGatewayContext svcCtx) {
        Object start = svcCtx.getAttribute(ATTR_START_NANOS);
        if (!(start instanceof Long)) {
            return -1L;
        }
        return (CoreMetrics.nanoTime() - (Long) start) / 1_000_000L;
    }

    private static String modelOf(ApiRequest<?> request) {
        if (request == null) {
            return null;
        }
        String prop = request.getStringProperty(io.nop.ai.gateway.failover.FailoverConstants.PROP_MODEL);
        if (!StringHelper.isEmpty(prop)) {
            return prop;
        }
        if (request.getData() instanceof Map) {
            Object model = ((Map<?, ?>) request.getData()).get("model");
            if (model != null) {
                return model.toString();
            }
        }
        return null;
    }

    private static GatewayTokenIdentity identityOf(IGatewayContext svcCtx) {
        Object principal = svcCtx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        return principal instanceof GatewayTokenIdentity ? (GatewayTokenIdentity) principal : null;
    }

    /**
     * 凭据脱敏（{@code AiAuthGatewayInterceptor.maskKey} 同款语义：前 4 位 + 长度；
     * 本地复制避免 nop-gateway Hard Stop 扩面）。
     */
    static String maskSecret(String secret) {
        if (StringHelper.isEmpty(secret)) {
            return "***";
        }
        if (secret.length() <= 8) {
            return "***len=" + secret.length();
        }
        return secret.substring(0, 4) + "***len=" + secret.length();
    }
}
