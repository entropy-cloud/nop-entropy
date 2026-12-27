package io.nop.ai.gateway.failover;

import io.nop.api.core.time.CoreMetrics;
import io.nop.ai.core.model.ModelClassModel;
import io.nop.ai.api.chat.ErrorClassification;
import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.core.NopAiCoreException;
import io.nop.ai.core.dialect.ILlmDialect;
import io.nop.ai.core.dialect.LlmDialectFactory;
import io.nop.ai.core.model.ApiStyle;
import io.nop.ai.core.model.LlmModel;
import io.nop.ai.core.reliability.ThresholdBreaker;
import io.nop.ai.gateway.routing.ConcurrencyRegistry;
import io.nop.ai.gateway.routing.IUserModelEntitlement;
import io.nop.ai.gateway.credential.IUserModelCredentialResolver;
import io.nop.ai.gateway.credential.UserModelCredential;
import io.nop.ai.gateway.routing.ISelectionStrategy;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.routing.ModelClassRouter;
import io.nop.ai.gateway.error.NopAiGatewayErrors;
import io.nop.ai.gateway.routing.NopAiRoutingErrors;
import io.nop.ai.gateway.usage.UsageQuotaManager;
import io.nop.ai.core.service.LlmConfigHelper;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.FutureHelper;
import io.nop.commons.util.StringHelper;
import io.nop.gateway.conversion.IBackendMessageConverter;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import io.nop.gateway.core.interceptor.IGatewayInvocation;
import io.nop.gateway.core.streaming.GatewayStreamingConstants;
import io.nop.gateway.model.GatewayRouteModel;
import io.nop.gateway.model.GatewayStreamingModel;
import io.nop.http.api.client.HttpRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static io.nop.ai.gateway.failover.FailoverConstants.ATTR_ROUTER;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_CLIENT_ERROR_MAX;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_CLIENT_ERROR_MIN;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_FORBIDDEN;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_SERVER_ERROR_MAX;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_SERVER_ERROR_MIN;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_TOO_MANY_REQUESTS;
import static io.nop.ai.gateway.failover.FailoverConstants.HTTP_UNAUTHORIZED;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_ACCOUNT_KEY;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_ACTIVE;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_API_STYLE;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_ATTEMPT;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_MODEL;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_PROVIDER;
import static io.nop.ai.gateway.failover.FailoverConstants.PROP_STREAM;

/**
 * 网关形态透明账号 failover 拦截器（W7，plan 2026-08-15-1116-3，GW-01）。
 *
 * <p>实现 {@link IGatewayInterceptor}，编排语义与 W6 本地适配器一致（选择/切换/重试/记账/预算/
 * fail-loud，复用 W5 游走原语 + W2 可靠性机制），消费 per-request properties 通道
 * （Phase 1 GW-A4/B-9，@JsonIgnore 不序列化/不可注入/不转发）。
 *
 * <p><b>接线分工（B-8，无双重转换）</b>：
 * <ul>
 *   <li><b>流式路径</b>：{@link #onRequest} 做首次候选选择 + converter 请求体转换（stream=true）
 *       + properties 下沉 + 重执行回调/生命周期监听器经 context attribute 注入（B-12）；
 *       判定条件与 {@code RouteExecutor:76} 同构（F2：{@code getStreaming() != null &&
 *       isStreamingEnabled}）。</li>
 *   <li><b>非流式路径</b>：{@link #invoke} 内包装选择/切换/重试（每次 attempt 下沉 properties，
 *       供 converter 动态 dialect 与 route URL 表达式 baseUrl 覆盖消费——F3/F5）；
 *       <b>不</b>在 invoke 内调 converter（保留 {@code executeRouteLogic} 既有调用，防双转）。</li>
 * </ul>
 *
 * <p><b>{@code onError} 契约（B-17/B-18）</b>：流式路径只做重试性分类——可重试（
 * QUOTA/AUTH/RATE_LIMITED/TRANSIENT）与 CACHE_STATE_LOST（回调原地重发）一律 rethrow
 * （纯观测，重试决策唯一归属缓冲层/重执行回调）；仅 NON_TRANSIENT 族返回降级终止响应；
 * 窗口内外判定唯一归属缓冲层。生效前提：链上无先返回非空响应的吞错者（B-18，测试路由遵守）。
 *
 * <p><b>并发计数</b>：流式经生命周期监听器（fetch 发起 +1/终止 -1，缓冲关闭仍计数）；
 * 非流式在 invoke 内 acquire 后复查（W6 D7/M-6a）；double-booking 竞态 = 预检语义（B-13）。
 *
 * <p><b>无静默跳过</b>：预算耗尽/全池饱和/不可切换分类显式失败（错误响应或抛错）；
 * 无路由组直通零回归（不转换、不计数、不挂载）。
 */
public class AiGatewayFailoverInterceptor implements IGatewayInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(AiGatewayFailoverInterceptor.class);

    private ISelectionStrategy strategy;
    private ThresholdBreaker breaker;
    private ConcurrencyRegistry registry;
    private IBackendMessageConverter converter;
    private IFailoverMetrics metrics;
    private int retryBudget = ChatServiceFailoverAdapter.DEFAULT_RETRY_BUDGET;
    private String primaryProvider;
    private IUserModelCredentialResolver credentialResolver;
    private IUserModelEntitlement entitlement;

    /**
     * per-user 用量记账 + 配额预检（plan 2675 WI7；null = 未装配 → 整条用量/配额路径
     * 零改动，既有链路零回归。标准部署经 ai-gateway-defaults.beans.xml 装配）。
     */
    private UsageQuotaManager usageQuotaManager;

    public void setUsageQuotaManager(UsageQuotaManager usageQuotaManager) {
        this.usageQuotaManager = usageQuotaManager;
    }

    public UsageQuotaManager getUsageQuotaManager() {
        return usageQuotaManager;
    }

    /**
     * 订阅钱包记账/闸（plan 2684/2685 C3/C4；null = 未装配 → 钱包路径零改动直通）。
     */
    private io.nop.ai.gateway.wallet.QuotaWalletManager quotaWalletManager;

    public void setQuotaWalletManager(io.nop.ai.gateway.wallet.QuotaWalletManager quotaWalletManager) {
        this.quotaWalletManager = quotaWalletManager;
    }

    /**
     * 成本指标（plan 2685 C4；null = 未装配 → cost 指标不打，观测面独立控制面）。
     */
    private io.nop.ai.gateway.cost.ICostMetrics costMetrics;

    public void setCostMetrics(io.nop.ai.gateway.cost.ICostMetrics costMetrics) {
        this.costMetrics = costMetrics;
    }

    /**
     * 可选：选择策略（null = 默认策略 {@code DefaultSelectionStrategy}，经 ModelClassRouter）。
     */
    public void setStrategy(ISelectionStrategy strategy) {
        this.strategy = strategy;
    }

    /**
     * 进程共享熔断器（Phase 1 D8/M-5 同 W6：必须注入单例，不得按 router 缺省构造）。
     */
    public void setBreaker(ThresholdBreaker breaker) {
        this.breaker = breaker;
    }

    /**
     * 进程共享并发注册表（Phase 1 D8/M-5 同 W6）。
     */
    public void setRegistry(ConcurrencyRegistry registry) {
        this.registry = registry;
    }

    /**
     * 前后端格式转换器（bean {@code nopBackendMessageConverter_AI_DIALECT} 同源——流式路径
     * 转换 + onStreamElement 反向转换；非流式路径由路由配置的 converter 经 executeRouteLogic
     * 调用，两处须为同一 bean，Phase 4 落档）。
     */
    public void setConverter(IBackendMessageConverter converter) {
        this.converter = converter;
    }

    /**
     * 可观测性指标服务（W8 OBS-01；null = 观测 no-op——Phase 1 null-object/fail-fast
     * 裁定：标准部署经 beans.xml 非 optional ref fail-fast，null 仅测试/手工构造形态）。
     */
    public void setMetrics(IFailoverMetrics metrics) {
        this.metrics = metrics;
    }

    /**
     * 重试预算（初始 attempt 之后最多重试次数；W6 D3 同值默认 2，@cfg 可配置）。
     */
    public void setRetryBudget(int retryBudget) {
        if (retryBudget < 0) {
            throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG,
                            "AiGatewayFailoverInterceptor retryBudget must be >= 0: " + retryBudget);
        }
        this.retryBudget = retryBudget;
    }

    /**
     * 主 provider（provider 链扩展 primary 键；缺省 = {@code nop.ai.service.default-llm}）。
     */
    public void setPrimaryProvider(String primaryProvider) {
        this.primaryProvider = primaryProvider;
    }

    /**
     * user 维度凭证解析器（plan 2673 WI5 Phase 3；null = 未装配 → 整条 user 凭证路径
     * 零改动，既有 candidate.accountKey → resolveApiKey 回退链不变）。
     */
    public void setCredentialResolver(IUserModelCredentialResolver credentialResolver) {
        this.credentialResolver = credentialResolver;
    }

    public IUserModelCredentialResolver getCredentialResolver() {
        return credentialResolver;
    }

    /**
     * user 维度候选授权过滤（plan 2673 WI5 Phase 2；null = AllowAll 形态零回归）。
     */
    public void setEntitlement(IUserModelEntitlement entitlement) {
        this.entitlement = entitlement;
    }

    public IUserModelEntitlement getEntitlement() {
        return entitlement;
    }

    public ISelectionStrategy getStrategy() {
        return strategy;
    }

    public ThresholdBreaker getBreaker() {
        return breaker;
    }

    public ConcurrencyRegistry getRegistry() {
        return registry;
    }

    public IBackendMessageConverter getConverter() {
        return converter;
    }

    public IFailoverMetrics getMetrics() {
        return metrics;
    }

    public int getRetryBudget() {
        return retryBudget;
    }

    public String getPrimaryProvider() {
        return primaryProvider;
    }

    // ======================= onRequest（流式路径，B-8/F2） =======================

    @Override
    public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
        GatewayRouteModel route = svcCtx.getCurrentRoute();
        if (route == null || route.getStreaming() == null || !isStreamingEnabled(route, svcCtx)) {
            // 非流式路径：不转换（B-8——executeRouteLogic 既有 converter 调用负责；invoke 内
            // 每次 attempt 下沉 properties 供其消费）。判定与 RouteExecutor:76 同构（F2）。
            return request;
        }
        ModelClassRouter router = routerFor(request, svcCtx);
        if (!router.hasRoutingGroup()) {
            // 无路由组：直通零回归（不转换、不计数、不挂载）。
            return request;
        }
        ModelClassCandidate candidate = selectCoveredCandidate(router, true, svcCtx);
        UserModelCredential credential = resolveCredential(svcCtx, router.getModelClassId(), candidate);
        sinkCandidate(request, candidate, 1, credential);
        if (metrics != null) {
            // 接管计数（流式首次候选下沉）。
            metrics.onTakeover(candidate.getProvider(), candidate.getModel(), candidate.getAccountKey());
        }
        request.setProperty(PROP_STREAM, true);
        // 请求体转换（仅流式路径——RouteExecutor:74 返回的 request 传入 executeStreaming）
        ApiRequest<?> converted = requireConverter().toBackendRequest(request);
        asObjectRequest(request).setData(converted.getData());
        // 注入重执行回调 + 生命周期监听器（B-12 context attribute 通道；StreamingProcessor
        // 缓冲层从 context 读取，缺省 null = 不重订阅/不计数，零回归）。
        svcCtx.setAttribute(GatewayStreamingConstants.ATTR_RETRY_CALLBACK,
                new GatewayStreamingRetryCallback(this));
        svcCtx.setAttribute(GatewayStreamingConstants.ATTR_LIFECYCLE_LISTENER,
                new GatewayStreamingLifecycleListener(registry, request, metrics));
        svcCtx.setAttribute(ATTR_ROUTER, router);
        // F1：原地修改并返回同一实例（流式 failover 路由不配置 requestMapping/onRequest xpl）。
        return request;
    }

    // ======================= invoke（非流式路径，选择/切换/重试编排） =======================

    @Override
    public CompletionStage<ApiResponse<?>> invoke(IGatewayInvocation invocation, ApiRequest<?> request,
                                                  IGatewayContext svcCtx) {
        GatewayRouteModel route = svcCtx.getCurrentRoute();
        if (route != null && route.getStreaming() != null && isStreamingEnabled(route, svcCtx)) {
            // 流式路径不走 invoke（RouteExecutor:76-77 直接 executeStreaming）；防御性直通。
            return invocation.proceedInvoke(request, svcCtx);
        }
        ModelClassRouter router = routerFor(request, svcCtx);
        if (!router.hasRoutingGroup()) {
            // 无路由组：直通零回归（不选择、不计数、不重试）。
            return invocation.proceedInvoke(request, svcCtx);
        }
        request.setProperty(PROP_ACTIVE, true);
        return invokeNonStreamingAttempt(invocation, request, svcCtx, router, 0, null, null);
    }

    private CompletionStage<ApiResponse<?>> invokeNonStreamingAttempt(IGatewayInvocation invocation,
                                                                      ApiRequest<?> request, IGatewayContext svcCtx,
                                                                      ModelClassRouter router, int attempt,
                                                                      ModelClassCandidate fixedCandidate,
                                                                      Throwable priorFailure) {
        ModelClassCandidate candidate;
        if (fixedCandidate != null) {
            candidate = fixedCandidate;
        } else {
            try {
                candidate = selectCoveredCandidate(router, attempt == 0, svcCtx);
            } catch (NopException e) {
                // 全池饱和 fail-loud（主动路径不记熔断、不耗预算——W6 D5b/D6）。
                // plan 2691 可观测性：attempt>0 的重选饱和不得掩蔽触发切换的原始错误——
                // priorError 参数随 saturated 异常透出（单候选池重选场景 attempt-0 错误
                // 曾被「No candidate is currently available」完全吞没，诊断盲区）。
                if (priorFailure != null
                        && NopAiRoutingErrors.ERR_AI_MODEL_CLASS_SATURATED.getErrorCode()
                                .equals(e.getErrorCode())) {
                    e.param("priorError", priorFailure.toString());
                }
                return FutureHelper.reject(e);
            }
        }
        // 并发计数 acquire（发起时）+ 复查（M-6a）：超限 → release + 视为饱和跳过 → 重选。
        int count = registry.acquire(candidate.getProvider(), candidate.getAccountKey());
        if (metrics != null) {
            metrics.onConcurrencyAcquire(candidate.getProvider(), candidate.getAccountKey());
        }
        if (FailoverProbeSupport.isConcurrencySaturated(registry, candidate)) {
            registry.release(candidate.getProvider(), candidate.getAccountKey());
            if (metrics != null) {
                metrics.onConcurrencyRelease(candidate.getProvider(), candidate.getAccountKey());
            }
            return invokeNonStreamingAttempt(invocation, request, svcCtx, router, attempt, null, priorFailure);
        }
        if (attempt > 0 && fixedCandidate == null && metrics != null) {
            // attempt > 0 且非 CACHE_STATE_LOST 原地重发（fixedCandidate 非 null）→ 已切换至新候选。
            metrics.onSwitchAttempt(candidate.getProvider(), candidate.getModel(), candidate.getAccountKey());
        }
        UserModelCredential credential = resolveCredential(svcCtx, router.getModelClassId(), candidate);
        sinkCandidate(request, candidate, attempt + 1, credential);
        long startNanos = CoreMetrics.nanoTime();
        CompletionStage<ApiResponse<?>> stage;
        try {
            stage = invocation.proceedInvoke(request, svcCtx);
        } catch (Throwable t) {
            registry.release(candidate.getProvider(), candidate.getAccountKey());
            if (metrics != null) {
                metrics.onConcurrencyRelease(candidate.getProvider(), candidate.getAccountKey());
            }
            CompletableFuture<ApiResponse<?>> future = new CompletableFuture<>();
            decideNonStreamFailure(future, invocation, request, svcCtx, router, attempt, candidate, null, t,
                    startNanos, priorFailure);
            return future;
        }
        CompletableFuture<ApiResponse<?>> future = new CompletableFuture<>();
        stage.whenComplete((resp, err) -> {
            try {
                whenCompleteBody(future, invocation, request, svcCtx, router, attempt, candidate, resp, err,
                        startNanos, priorFailure);
            } catch (Throwable t) {
                // MA-05 护栏（裁定⑦(c)）：回调体内异常不得吞入无人消费的从属 stage——
                // future 必达异常终态。
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    /**
     * {@code invokeNonStreamingAttempt} 的 whenComplete 回调体（MA-05 护栏外提，调用方
     * try/catch (Throwable) 兜底）：全终止路径 release + 成功/失败分支决策。
     */
    private void whenCompleteBody(CompletableFuture<ApiResponse<?>> future, IGatewayInvocation invocation,
                                  ApiRequest<?> request, IGatewayContext svcCtx, ModelClassRouter router,
                                  int attempt, ModelClassCandidate candidate,
                                  ApiResponse<?> resp, Throwable err, long startNanos,
                                  Throwable priorFailure) {
        // 全终止路径 release（M-2）：成功、失败切换、NON_TRANSIENT、async 异常。
        registry.release(candidate.getProvider(), candidate.getAccountKey());
        if (metrics != null) {
            metrics.onConcurrencyRelease(candidate.getProvider(), candidate.getAccountKey());
        }
        if (err != null) {
            decideNonStreamFailure(future, invocation, request, svcCtx, router, attempt, candidate, null, err,
                    startNanos, priorFailure);
        } else if (resp != null && resp.isOk()) {
            // 成功路径：recordSuccess（D6；HALF_OPEN 探活成功 → CLOSED 恢复）。
            CircuitObservation.recordSuccess(metrics, breaker, candidate.getProvider(), candidate.getModel(),
                    candidate.getModelKey());
            if (metrics != null) {
                metrics.onRequestSuccess(candidate.getProvider(), candidate.getModel(), candidate.getAccountKey(),
                        (CoreMetrics.nanoTime() - startNanos) / 1_000_000L);
            }
            // plan 2675 WI7 D1：非流式记账点（recordSuccess 同位出口）——usage 缺失按 0 记
            // （请求计数仍 +1，显式裁定 rule #24）；失败请求不记（无 usage，仅审计日志）。
            recordUsage(svcCtx, candidate, resp == null ? null : resp.getData(), null);
            future.complete(resp);
        } else if (resp != null) {
            decideNonStreamFailure(future, invocation, request, svcCtx, router, attempt, candidate, resp, null,
                    startNanos, priorFailure);
        } else {
            future.completeExceptionally(new NopAiCoreException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG,
                            "proceedInvoke returned null response for route: " + routeId(svcCtx)));
        }
    }

    /**
     * 非流式失败决策（W6 动作表同款）：NON_TRANSIENT → 不切换直接失败（不耗预算）；
     * CACHE_STATE_LOST → 原地重发同一候选一次（预算计数）；切换类 → 熔断记账 + 预算检查 +
     * 重选（被动路径，含 provider 链扩展）。
     */
    private void decideNonStreamFailure(CompletableFuture<ApiResponse<?>> future, IGatewayInvocation invocation,
                                        ApiRequest<?> request, IGatewayContext svcCtx, ModelClassRouter router,
                                        int attempt, ModelClassCandidate candidate,
                                        ApiResponse<?> response, Throwable error, long startNanos,
                                        Throwable priorFailure) {
        // C3-003 取消短路（裁定⑦(d)，interceptor 无 cancelToken——cause 链判定路径）：
        // 取消不记账、不耗预算、不重试 → completeExceptionally。
        if (error != null && hasCancellationInCauseChain(error)) {
            future.completeExceptionally(error instanceof CancellationException
                    ? error : new CancellationException("call cancelled"));
            return;
        }
        if (metrics != null) {
            // 每次 attempt 失败均计数（切换类 / NON_TRANSIENT / CACHE_STATE_LOST / 预算耗尽）。
            metrics.onRequestFailure(candidate.getProvider(), candidate.getModel(), candidate.getAccountKey(),
                    (CoreMetrics.nanoTime() - startNanos) / 1_000_000L);
        }
        ErrorClassification cls = error != null
                ? ChatServiceFailoverAdapter.classifyStreamError(error, candidate)
                : classifyResponseStatus(response);
        if (cls == ErrorClassification.CACHE_STATE_LOST) {
            if (attempt + 1 <= retryBudget) {
                invokeNonStreamingAttempt(invocation, request, svcCtx, router, attempt + 1, candidate,
                        error != null ? error : priorFailure)
                        .whenComplete((r, e) -> completeRelay(future, r, e));
            } else {
                completeNonStreamFailure(future, response, error);
            }
            return;
        }
        if (!ChatServiceFailoverAdapter.isSwitchable(cls)) {
            completeNonStreamFailure(future, response, error);
            return;
        }
        CircuitObservation.recordFailure(metrics, breaker, candidate.getProvider(), candidate.getModel(),
                candidate.getModelKey());
        if (attempt + 1 > retryBudget) {
            completeNonStreamFailure(future, response, error);
            return;
        }
        invokeNonStreamingAttempt(invocation, request, svcCtx, router, attempt + 1, null,
                error != null ? error : priorFailure)
                .whenComplete((r, e) -> completeRelay(future, r, e));
    }

    /**
     * 非流式响应路径分类（网关形态启发式，Phase 4 落档）：InvokeProcessor 对非 2xx 仅对
     * 429/5xx 抛异常（异常路径经 classifyStreamError 恢复响应级分类）；其余状态码（401/403/400
     * 等）作为响应返回且原始 body 已被解析丢失——按 httpStatus 启发式：429 → RATE_LIMITED、
     * 401/403 → AUTH_INVALID（需求 §3.1 动作表）、5xx → TRANSIENT、其他 4xx → NON_TRANSIENT。
     */
    private static ErrorClassification classifyResponseStatus(ApiResponse<?> response) {
        if (response == null) {
            return ErrorClassification.NON_TRANSIENT;
        }
        int status = response.getHttpStatus();
        if (status == HTTP_TOO_MANY_REQUESTS) {
            return ErrorClassification.RATE_LIMITED;
        }
        if (status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN) {
            return ErrorClassification.AUTH_INVALID;
        }
        if (status >= HTTP_SERVER_ERROR_MIN && status < HTTP_SERVER_ERROR_MAX) {
            return ErrorClassification.TRANSIENT;
        }
        if (status >= HTTP_CLIENT_ERROR_MIN && status < HTTP_CLIENT_ERROR_MAX) {
            return ErrorClassification.NON_TRANSIENT;
        }
        return ErrorClassification.NON_TRANSIENT;
    }

    private static boolean hasCancellationInCauseChain(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof CancellationException) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private static void completeRelay(CompletableFuture<ApiResponse<?>> future,
                                      ApiResponse<?> response, Throwable error) {
        try {
            if (error != null) {
                future.completeExceptionally(error);
            } else {
                future.complete(response);
            }
        } catch (Throwable t) {
            // MA-05 护栏（裁定⑦(c)）：relay 兜底必达终态，不留未完成 future。
            future.completeExceptionally(t);
        }
    }

    private static void completeNonStreamFailure(CompletableFuture<ApiResponse<?>> future,
                                                 ApiResponse<?> response, Throwable error) {
        if (error != null) {
            future.completeExceptionally(error);
        } else if (response != null) {
            future.complete(response);
        } else {
            future.completeExceptionally(new NopAiCoreException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG, "unclassified non-stream failure without response or error"));
        }
    }

    // ======================= onError / onStreamElement（B-17） =======================

    @Override
    public ApiResponse<?> onError(Throwable exception, IGatewayContext svcCtx) {
        if (!isActive(svcCtx)) {
            // 未接管（无路由组直通/onRequest 期失败）：纯观测 rethrow（零回归）。
            throw NopException.adapt(exception);
        }
        if (!svcCtx.isStreamingMode()) {
            // 非流式：invoke 已做终止/重试决策；纯观测 rethrow（错误经 RouteExecutor
            // exceptionally → ErrorMessageManager 通道，与 W6 一致）。
            throw NopException.adapt(exception);
        }
        // 流式路径（B-17 契约）：可重试（QUOTA/AUTH/RATE_LIMITED/TRANSIENT）与 CACHE_STATE_LOST
        // （回调原地重发）一律 rethrow（重试决策唯一归属缓冲层/重执行回调）；
        // 仅 NON_TRANSIENT 族返回降级终止响应。
        ModelClassCandidate candidate = GatewayStreamingRetryCallback.currentCandidate(requestOf(svcCtx));
        ErrorClassification cls = ChatServiceFailoverAdapter.classifyStreamError(exception, candidate);
        if (ChatServiceFailoverAdapter.isSwitchable(cls) || cls == ErrorClassification.CACHE_STATE_LOST) {
            throw NopException.adapt(exception);
        }
        if (metrics != null) {
            // 降级终止计数（流式 NON_TRANSIENT 族 → 降级响应，不重试不切换）。
            metrics.onDegradedTermination(candidate.getProvider(), candidate.getModel(), candidate.getAccountKey());
        }
        return degradedErrorResponse(exception);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object onStreamElement(Object element, IGatewayContext svcCtx) {
        ApiRequest<?> request = svcCtx.getRequest();
        if (request == null || !isActive(request)) {
            // 未接管：原样透传（零回归）。
            return element;
        }
        if (!(element instanceof Map)) {
            return element;
        }
        // per-attempt 反向转换（B-10）：每次从 svcCtx.getRequest() 读当前 properties——
        // attempt 2 用 attempt 2 的 backend dialect（重执行回调已同步更新）。
        if (metrics != null) {
            metrics.onStreamElementConverted(request.getStringProperty(PROP_PROVIDER),
                    request.getStringProperty(PROP_MODEL), request.getStringProperty(PROP_ACCOUNT_KEY));
        }
        Object converted = requireConverter().toFrontendStreamChunk((Map<String, Object>) element, request);
        // plan 2675 WI7 D1 流式 usage 捕获（评审 Minor-6 核实结论）：终端 usage 帧（空
        // choices + usage，include_usage 已强制开启）经转换链存活为前端 chunk 的 usage map
        // → 暂存 context attribute，onStreamComplete（recordSuccess 同位出口）消费记账。
        if (usageQuotaManager != null) {
            UsageQuotaManager.captureStreamUsage(svcCtx, converted);
        }
        return converted;
    }

    /**
     * 流式成功路径熔断恢复（W8 OBS-02 补缺——probe 恢复契约 §3.3 在网关流式路径的缺口）：
     * 缓冲层正常终止（onComplete）时对当前 attempt 候选 {@code recordSuccess}——HALF_OPEN
     * 探活放行的流成功 → CLOSED 恢复（与本地形态 {@code FailoverStreamFlow.handleStreamComplete}
     * 对齐）。仅接管请求生效（未接管零回归）；不记录 request-success 指标——OBS-01 契约表
     * 明确网关流式成功路径不在指标触发事件内（与既有指标测试断言一致）。
     */
    @Override
    public void onStreamComplete(IGatewayContext svcCtx) {
        ApiRequest<?> request = svcCtx != null ? svcCtx.getRequest() : null;
        if (request == null || !isActive(request)) {
            return;
        }
        ModelClassCandidate candidate = GatewayStreamingRetryCallback.currentCandidate(request);
        CircuitObservation.recordSuccess(metrics, breaker, candidate.getProvider(), candidate.getModel(),
                candidate.getModelKey());
        // plan 2675 WI7 D1：流式记账点（recordSuccess 同位出口）——消费 onStreamElement
        // 暂存的终端 usage 帧；usage 缺失按 0 记（请求计数仍 +1，rule #24 显式裁定）。
        Object totals = svcCtx.getAttribute(UsageQuotaManager.ATTR_STREAM_USAGE_TOTALS);
        if (usageQuotaManager != null && totals instanceof long[]) {
            long[] u = (long[]) totals;
            recordUsage(svcCtx, candidate, null, u);
        }
    }

    /**
     * 用量记账统一入口（plan 2675 D1）：usage 三元组来自非流式响应 data 或流式暂存帧；
     * 两者皆缺失 → 按 0 记（请求计数 +1）。usageQuotaManager 未装配 → 显式跳过（零回归）。
     */
    private void recordUsage(IGatewayContext svcCtx, ModelClassCandidate candidate,
                             Object responseData, long[] streamTotals) {
        if (usageQuotaManager == null) {
            return;
        }
        long[] totals = streamTotals != null ? streamTotals : UsageQuotaManager.extractUsageTotals(responseData);
        long prompt = totals != null ? totals[UsageQuotaManager.IDX_PROMPT] : 0L;
        long completion = totals != null ? totals[UsageQuotaManager.IDX_COMPLETION] : 0L;
        long total = totals != null ? totals[UsageQuotaManager.IDX_TOTAL] : 0L;
        usageQuotaManager.record(svcCtx, candidate.getProvider(), candidate.getAccountKey(),
                candidate.getModel(), prompt, completion, total);
    }

    // ======================= 共享辅助 =======================

    /**
     * 目标候选信息下沉（properties 通道，B-9）：provider/model/accountKey/apiStyle/attempt +
     * baseUrl 覆盖（nop-gateway 键，首次尝试 base 替换消费——B-14）+ 接管标记。
     */
    void sinkCandidate(ApiRequest<?> request, ModelClassCandidate candidate, int attempt) {
        sinkCandidate(request, candidate, attempt, null);
    }

    /**
     * 目标候选信息下沉（properties 通道，B-9）+ per-attempt 凭据（plan 2673 WI5 Phase 3）：
     * credential 仅消费于 accountBaseUrl 覆盖（baseUrl 非记账键，评审 Major 裁定）与
     * {@link #sinkAuthHeader} 认证头；PROP_ACCOUNT_KEY 恒为 candidate 键（禁覆写裁定）。
     */
    void sinkCandidate(ApiRequest<?> request, ModelClassCandidate candidate, int attempt,
                       UserModelCredential credential) {
        request.setProperty(PROP_PROVIDER, candidate.getProvider());
        request.setProperty(PROP_MODEL, candidate.getModel());
        request.setProperty(PROP_ACCOUNT_KEY, candidate.getAccountKey());
        request.setProperty(PROP_ATTEMPT, attempt);
        request.setProperty(PROP_ACTIVE, true);
        String accountBaseUrl = candidate.getAccountBaseUrl();
        if (credential != null && credential.getAccountBaseUrl() != null) {
            // accountBaseUrl 允许 resolver 输出覆盖（baseUrl 非记账键，评审 Major 裁定）。
            accountBaseUrl = credential.getAccountBaseUrl();
        }
        if (accountBaseUrl != null) {
            request.setProperty(GatewayStreamingConstants.PROP_BASE_URL, accountBaseUrl);
        } else {
            request.removeProperty(GatewayStreamingConstants.PROP_BASE_URL);
        }
        LlmModel config = loadLlmConfigOrNull(candidate.getProvider());
        ApiStyle apiStyle = config != null ? config.getApiStyle() : null;
        if (apiStyle != null) {
            request.setProperty(PROP_API_STYLE, apiStyle.name());
        } else {
            request.removeProperty(PROP_API_STYLE);
        }
        sinkAuthHeader(request, candidate, credential);
    }

    /**
     * 容错加载 provider 配置（P2 round-4 裁定 A）：provider 无 {@code .llm.xml} 或加载失败
     * （缺失/解析错误）→ 返回 null + WARN（可观测，非静默），与 {@code sinkCandidate}
     * :480-481 既有 config==null 容错先例姿态一致。调用方按 null = "无配置可用" 处理：
     * 认证头不下沉（保持客户端头）或流式重试中止（断流报错）。
     */
    static LlmModel loadLlmConfigOrNull(String provider) {
        try {
            return LlmConfigHelper.loadConfig(provider);
        } catch (NopException e) {
            LOG.warn("nop.ai.gateway.failover.llm-config-unavailable:provider={},treated-as-no-config",
                    provider, e);
            return null;
        }
    }

    /**
     * 目标账号认证头下沉（Phase 4 落档）：备用账号 apiKey 直沉 accountKey（W6 语义），
     * 主账号经 {@code resolveApiKey}；经 {@code dialect.setHeaders} 写入 request headers
     * （InvokeProcessor/buildStreamingHttpRequest 复制转发）。无可用 key = 保持客户端头
     * （零回归——客户端自持认证基线）；provider 无配置（config==null，P2 round-4 裁定 A）
     * 同样保持客户端头 + WARN（可观测，非静默）。
     */
    private void sinkAuthHeader(ApiRequest<?> request, ModelClassCandidate candidate) {
        sinkAuthHeader(request, candidate, null);
    }

    private void sinkAuthHeader(ApiRequest<?> request, ModelClassCandidate candidate,
                                UserModelCredential credential) {
        LlmModel config = loadLlmConfigOrNull(candidate.getProvider());
        if (config == null) {
            LOG.warn("nop.ai.gateway.failover.llm-config-unavailable:provider={},sink-auth-header-skipped",
                    candidate.getProvider());
            return;
        }
        // resolver 输出仅为 per-attempt 认证凭据源（评审 Major 裁定）：优先消费 credential，
        // 未产出时维持既有 candidate.accountKey → resolveApiKey 回退链不变（零回归）。
        String apiKey = credential != null ? credential.getAccountKey() : null;
        if (StringHelper.isEmpty(apiKey)) {
            apiKey = candidate.getAccountKey();
        }
        if (StringHelper.isEmpty(apiKey)) {
            apiKey = LlmConfigHelper.resolveApiKey(candidate.getProvider());
        }
        if (StringHelper.isEmpty(apiKey)) {
            return;
        }
        ILlmDialect dialect = LlmDialectFactory.getDialect(config.getApiStyle());
        HttpRequest tmp = new HttpRequest();
        dialect.setHeaders(tmp, apiKey, config.getApiKeyHeader());
        if (tmp.getHeaders() != null) {
            for (Map.Entry<String, Object> entry : tmp.getHeaders().entrySet()) {
                request.setHeader(entry.getKey(), entry.getValue());
            }
        }
    }

    ModelClassRouter routerFor(ApiRequest<?> request, IGatewayContext svcCtx) {
        if (breaker == null || registry == null) {
            // D8 契约：必须注入进程共享单例（缺省构造会静默退化为 per-call 局部状态）。
            throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG,
                            "AiGatewayFailoverInterceptor requires injected breaker and registry (process-shared singletons)");
        }
        String model = bodyModel(request);
        ChatOptionsBuilder options = new ChatOptionsBuilder();
        options.provider = resolvePrimaryProvider();
        options.model = model;
        // plan 2686 C5（R3 装配三要素①）：cost-aware 健康视图装饰器构造点（生产点 1/2）——
        // userId 来源 userIdOf(svcCtx)；wallet ioc:optional 注入；estIn = D5.1 输入折算
        // （入口 messages 序列化字符数 / chars-per-token）。enabled=false 或 wallet 未装配
        // → 装饰器视图恒 null（退化声明序，R6）。装饰器转发 healthOf+allowCall 两方法
        // （review r2 Major-1：allowCall 承载 OPEN→HALF_OPEN 迁移，不可只覆写 healthOf）。
        io.nop.ai.gateway.routing.IModelClassHealth health =
                costAwareHealthView(userIdOf(svcCtx), messagesOf(svcCtx));
        ModelClassRouter router = ModelClassRouter.forRequest(null, options.build(), strategy,
                breaker, registry, health);
        // 403 抛出层裁定（评审 Blocker）：绑定/entitlement 预检在 attempt 循环之前的
        // non-switchable 快路径执行（构造 router 后、首次 selection 前的公共位置）；异常为
        // NopException + 建议 httpStatus 403，直出 WI3 error mapper 出口，不经
        // ErrorClassification（不进 selection/attempt 分类机制，零 attempt 消费）。
        if (router.hasRoutingGroup()) {
            precheckMultiUserAccess(svcCtx, router);
        }
        return router;
    }

    /**
     * 绑定/entitlement 预检（non-switchable 快路径）：userId 来自请求 context 的
     * userPrincipal attribute（§3.4 契约）；userId null（本地适配器形态 / auth 未接管）
     * = 全部直通零回归。
     */
    void precheckMultiUserAccess(IGatewayContext svcCtx, ModelClassRouter router) {
        String userId = userIdOf(svcCtx);
        if (userId == null) {
            return;
        }
        try {
            if (usageQuotaManager != null) {
                // plan 2675 WI7 D2：配额预检（auth 解析后、路由前的快路径，零 attempt 消费；
                // identity null / quotaLimit null / tokenHash null 各自显式直通，见 manager）。
                // D4 双闸顺序钉：token 闸先于钱包闸（Phase 2 测试断言）。
                usageQuotaManager.checkQuota(identityOf(svcCtx));
            }
            if (credentialResolver != null) {
                // 多用户模式无绑定 / 全停用 → 403（fail-closed；实现内部按部署模式判别，
                // 单用户模式直通零回归）。
                credentialResolver.checkAccess(userId);
            }
            List<ModelClassCandidate> gateCandidates = router.getInClassCandidates();
            if (entitlement != null) {
                List<ModelClassCandidate> filtered = entitlement.filter(userId, gateCandidates);
                if (filtered.isEmpty()) {
                    // 过滤后候选为空 → 403 拒绝不静默放行（§3.2）。
                    throw new NopException(NopAiGatewayErrors.ERR_AI_GATEWAY_ENTITLEMENT_EMPTY)
                            .param(NopAiGatewayErrors.ARG_USER_ID, userId)
                            .param(NopAiGatewayErrors.ARG_MODEL_CLASS, router.getModelClassId());
                }
                gateCandidates = filtered;
            }
            // plan 2685 C4（review F3 修复）：钱包闸插入点 = entitlement.filter 之后
            // （候选已按该用户授权过滤，预估价不掺他人后端；仍在零 attempt 快路径内）。
            // 开关关闭 / 未装配钱包管理器 → 直通零回归（D10 enabled 缺省 false）。
            if (quotaWalletManager != null && io.nop.ai.gateway.cost.CostMetricsImpl.costEnabled()) {
                Long estCredit = io.nop.ai.gateway.cost.CostCalculator.estimateMaxCredit(
                        messagesOf(svcCtx), gateCandidates);
                quotaWalletManager.checkCredit(userId, estCredit);
            }
        } catch (NopException e) {
            // plan 2685 C4（review F8 钉死）：rejected.total 单点覆盖双闸——预检 catch
            // NopException → 按错误码匹配 reason=quota|credit → 打点后原样重抛；
            // 403 entitlement 等其它码不计数原样重抛。观测面异常不外泄（record WARN 契约）。
            if (costMetrics != null && io.nop.ai.gateway.cost.CostMetricsImpl.costEnabled()) {
                String code = e.getCode();
                String reason = null;
                if (NopAiGatewayErrors.ERR_AI_GATEWAY_QUOTA_EXCEEDED.getErrorCode().equals(code)) {
                    reason = "quota";
                } else if (NopAiGatewayErrors.ERR_AI_GATEWAY_CREDIT_EXCEEDED.getErrorCode().equals(code)) {
                    reason = "credit";
                }
                if (reason != null) {
                    io.nop.ai.gateway.cost.ICostMetrics m = costMetrics;
                    String u = userId;
                    try {
                        m.onRejected(u, reason);
                    } catch (Throwable t) {
                        LoggerFactory.getLogger(AiGatewayFailoverInterceptor.class)
                                .warn("nop.ai.gateway.cost metric recording failed, ignored", t);
                    }
                }
            }
            throw e;
        }
    }

    /**
     * cost-aware 健康视图装配（plan 2686 C5 R3）：wallet 未装配 / enabled=false → null
     * （router 内部缺省 CandidateHealthProvider，逐位不变）。
     */
    io.nop.ai.gateway.routing.IModelClassHealth costAwareHealthView(String userId, Object messages) {
        if (quotaWalletManager == null || !io.nop.ai.gateway.cost.CostMetricsImpl.costEnabled()) {
            return null;
        }
        long estIn = io.nop.ai.gateway.cost.CostCalculator.estimateInputTokens(messages);
        return new io.nop.ai.gateway.routing.CostAwareHealthView(
                new io.nop.ai.gateway.routing.CandidateHealthProvider(breaker, registry),
                userId, quotaWalletManager, estIn);
    }

    /**
     * 入口请求 messages（OpenAI 入口 dialect Map 形态，{@code data.get("messages")} 为
     * List&lt;Map&gt;；requestOf 先例取请求）。D5.1 预估粗判输入。
     */
    private static Object messagesOf(IGatewayContext svcCtx) {
        ApiRequest<?> request = svcCtx != null ? svcCtx.getRequest() : null;
        if (request != null && request.getData() instanceof Map) {
            Map<?, ?> data = (Map<?, ?>) request.getData();
            Object messages = data.get("messages");
            if (messages != null) {
                return messages;
            }
            // plan 2690 /v1/responses 入口（design 05 D5 review Blocker 配套）：responses
            // 请求体是 input items（无 messages）——回退读取 input 序列化，使 precheck
            // 估算与 cost-aware health estIn 对 responses 入口非 0（否则钱包信用闸预检
            // 恒按 0 输入估算，超额请求可过预检事后透支）。chat 形态 messages 优先、
            // responses 形态 input 兜底，互不误读（单测钉双形态）。
            return data.get("input");
        }
        return null;
    }

    /**
     * 覆盖感知选择（评审 Major 裁定）：多用户模式下 resolver 未覆盖的候选 = 从候选集排除
     * 继续游走（{@code router.getAttempted()} 标记 + 重选；DefaultSelectionStrategy 跳过
     * 已尝试集）。排除不触达后端、不耗 attempt 预算、不记熔断失败。全部候选未覆盖 →
     * router 饱和 fail-loud（ERR_AI_MODEL_CLASS_SATURATED——「完全无绑定」的 403 由
     * 预检快路径承担，游走耗尽属饱和语义）。
     */
    ModelClassCandidate selectCoveredCandidate(ModelClassRouter router, boolean active, IGatewayContext svcCtx) {
        String userId = userIdOf(svcCtx);
        if (userId == null || credentialResolver == null) {
            return FailoverProbeSupport.selectNextWithProbe(breaker, registry, router, active,
                    resolvePrimaryProvider(), metrics);
        }
        int maxWalks = router.getInClassCandidates().size();
        String primaryProvider = resolvePrimaryProvider();
        if (primaryProvider != null) {
            maxWalks += LlmConfigHelper.resolveProviderChainCandidates(primaryProvider).size();
        }
        for (int walk = 0; walk <= maxWalks; walk++) {
            ModelClassCandidate candidate = FailoverProbeSupport.selectNextWithProbe(breaker, registry, router,
                    active, resolvePrimaryProvider(), metrics);
            if (resolveCredential(svcCtx, router.getModelClassId(), candidate) != null) {
                return candidate;
            }
            // 未覆盖候选：排除并继续游走。
            router.getAttempted().add(candidate);
        }
        // 防御边界（正常路径不可达：全未覆盖时 selectNext 先抛饱和）：fail-loud 不静默。
        throw new NopException(NopAiRoutingErrors.ERR_AI_MODEL_CLASS_SATURATED)
                .param(NopAiRoutingErrors.ARG_MODEL_CLASS, router.getModelClassId());
    }

    /**
     * per-attempt 凭据解析（Phase 3）：仅产出认证凭据源（消费点 = sinkAuthHeader）；
     * userId 缺失 / resolver 未装配 = null（既有回退链零回归）。
     */
    UserModelCredential resolveCredential(IGatewayContext svcCtx, String modelClassId,
                                         ModelClassCandidate candidate) {
        String userId = userIdOf(svcCtx);
        if (userId == null || credentialResolver == null) {
            return null;
        }
        return credentialResolver.resolve(userId, candidate.getProvider(), candidate.getModel(),
                effectiveModelClass(candidate.getModel(), modelClassId));
    }

    /**
     * per-attempt resolver 键（评审 Major）：modelClass = 对候选 model 经 resolveModelClass
     * 重算；重算失败（候选 model 不归属任何类）沿用原始请求 modelClass。
     */
    static String effectiveModelClass(String candidateModel, String originalModelClass) {
        ModelClassModel recomputed = LlmConfigHelper.resolveModelClass(candidateModel);
        return recomputed != null ? recomputed.getId() : originalModelClass;
    }

    /**
     * identity 来源（§3.4 契约，与 userIdOf 同源 attribute）：缺失 = null。
     */
    static GatewayTokenIdentity identityOf(IGatewayContext svcCtx) {
        if (svcCtx == null) {
            return null;
        }
        Object principal = svcCtx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        return principal instanceof GatewayTokenIdentity ? (GatewayTokenIdentity) principal : null;
    }

    /**
     * userId 来源（§3.4 契约）：请求 context 的 {@code nop.gateway.ai-auth.userPrincipal}
     * attribute（IGatewayTokenResolver.ATTR_USER_PRINCIPAL，WI4 写入点）；缺失 = null。
     */
    static String userIdOf(IGatewayContext svcCtx) {
        if (svcCtx == null) {
            return null;
        }
        Object principal = svcCtx.getAttribute(IGatewayTokenResolver.ATTR_USER_PRINCIPAL);
        if (principal instanceof GatewayTokenIdentity) {
            return ((GatewayTokenIdentity) principal).getUserId();
        }
        return null;
    }

    String resolvePrimaryProvider() {
        if (primaryProvider != null && !primaryProvider.isEmpty()) {
            return primaryProvider;
        }
        String def = io.nop.ai.core.AiCoreConfigs.CFG_AI_SERVICE_DEFAULT_LLM.get();
        return def != null ? def : null;
    }

    private static String bodyModel(ApiRequest<?> request) {
        Object data = request != null ? request.getData() : null;
        if (data instanceof Map) {
            Object model = ((Map<?, ?>) data).get("model");
            return model != null ? model.toString() : null;
        }
        return null;
    }

    private IBackendMessageConverter requireConverter() {
        if (converter == null) {
            throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG,
                            "AiGatewayFailoverInterceptor requires an injected IBackendMessageConverter (nopBackendMessageConverter_AI_DIALECT)");
        }
        return converter;
    }

    static boolean isStreamingEnabled(GatewayRouteModel route, IGatewayContext svcCtx) {
        GatewayStreamingModel streaming = route.getStreaming();
        if (streaming == null) {
            return false;
        }
        if (streaming.getEnabled() != null) {
            Object result = streaming.getEnabled().invoke(svcCtx.getEvalScope());
            return ConvertHelper.toBoolean(result);
        }
        return true;
    }

    private static boolean isActive(IGatewayContext svcCtx) {
        ApiRequest<?> request = svcCtx.getRequest();
        return request != null && isActive(request);
    }

    /**
     * getBooleanProperty 对缺失属性返回 null（ConvertHelper.toBoolean(null) = null）——
     * 统一 Boolean.TRUE.equals 判空（防 NPE）。
     */
    private static boolean isActive(ApiRequest<?> request) {
        return Boolean.TRUE.equals(request.getBooleanProperty(PROP_ACTIVE));
    }

    private static ApiRequest<?> requestOf(IGatewayContext svcCtx) {
        return svcCtx.getRequest();
    }

    @SuppressWarnings("unchecked")
    private static ApiRequest<Object> asObjectRequest(ApiRequest<?> request) {
        return (ApiRequest<Object>) request;
    }

    private static String routeId(IGatewayContext svcCtx) {
        GatewayRouteModel route = svcCtx.getCurrentRoute();
        return route != null ? route.getId() : null;
    }

    private static ApiResponse<?> degradedErrorResponse(Throwable exception) {
        ApiResponse<Object> response = new ApiResponse<>();
        response.setWrapper(true);
        Integer status = extractHttpStatus(exception);
        if (status != null) {
            response.setHttpStatus(status);
        }
        response.setMsg(exception != null && exception.getMessage() != null
                ? exception.getMessage() : "stream failed");
        return response;
    }

    private static Integer extractHttpStatus(Throwable throwable) {
        Throwable cause = throwable;
        while (cause != null) {
            if (cause instanceof NopException) {
                Object status = ((NopException) cause).getParam(NopAiCoreErrors.ARG_HTTP_STATUS);
                if (status instanceof Number) {
                    return ((Number) status).intValue();
                }
            }
            cause = cause.getCause();
        }
        return null;
    }

    /**
     * 轻量 ChatOptions 构造（ModelClassRouter 仅消费 provider/model，无需完整 builder 链）。
     */
    private static final class ChatOptionsBuilder {
        String provider;
        String model;

        io.nop.ai.api.chat.ChatOptions build() {
            io.nop.ai.api.chat.ChatOptions options = new io.nop.ai.api.chat.ChatOptions();
            options.setProvider(provider);
            options.setModel(model);
            return options;
        }
    }
}
