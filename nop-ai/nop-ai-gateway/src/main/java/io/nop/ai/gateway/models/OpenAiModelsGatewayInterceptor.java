package io.nop.ai.gateway.models;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.util.FutureHelper;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.auth.GatewayTokenIdentity;
import io.nop.gateway.core.auth.IGatewayTokenResolver;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import io.nop.gateway.core.interceptor.IGatewayInvocation;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * {@code /v1/models} 聚合服务的网关挂接（plan 2671 WI3 Phase 2）。
 *
 * <p><b>机制说明（执行偏差记录）</b>：route 级 {@code <invoke><source>} xpl-fn 与
 * {@code <match><when>} 同为带类型标注的 xpl-fn 签名（request:ApiRequest），xlang 类型
 * 解析对 ApiRequest fail（nop.err.xlang.unresolved-type——scope 无该 import 注册，平台
 * 既有缺口）；改为 interceptor invoke() 短路挂接：bean 注入聚合组件，挂载于
 * {@code /v1/models}（MOUNT CONTRACT 显式挂载），invoke 阶段短路返回聚合 wire、不调用
 * {@code invocation.proceedInvoke}（路由无 invoke 元素 → 永不触达 NO_RPC_SUPPORT）。
 * GET 请求无 body → failover 拦截器 hasRoutingGroup=false 直通，短路点即聚合出口。</p>
 *
 * <p> wire 形态（D4）：{@code ApiResponse.success(listModels())} + 路由
 * {@code unwrapResponse="true"} → 客户端收到裸 {@code {"object":"list","data":[...]}}；
 * 空态 = 200 + {@code {"object":"list","data":[]}}；无 entitlement 过滤（WI5 预留，
 * AllowAll 缺省，D4）。</p>
 */
public class OpenAiModelsGatewayInterceptor implements IGatewayInterceptor {

    private OpenAiModelsAggregator aggregator;
    private String modelsPath = "/v1/models";

    public void setAggregator(OpenAiModelsAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public OpenAiModelsAggregator getAggregator() {
        return aggregator;
    }

    public void setModelsPath(String modelsPath) {
        this.modelsPath = modelsPath;
    }

    public String getModelsPath() {
        return modelsPath;
    }

    @Override
    public CompletionStage<ApiResponse<?>> invoke(IGatewayInvocation invocation, ApiRequest<?> request,
                                                  IGatewayContext svcCtx) {
        if (!modelsPath.equals(svcCtx.getRequestPath())) {
            return invocation.proceedInvoke(request, svcCtx);
        }
        if (aggregator == null) {
            // fail-loud（Minimum Rules #24）：聚合组件缺失显式异常，不静默返回空列表
            throw new IllegalStateException(
                    "OpenAiModelsGatewayInterceptor requires an injected OpenAiModelsAggregator");
        }
        Map<String, Object> wire = aggregator.listModels(userIdOf(svcCtx));
        return FutureHelper.success(ApiResponse.success(wire));
    }

    /**
     * userId 来源（§3.4 契约）：请求 context 的 userPrincipal attribute；缺失（auth 未接管）
     * = null = 不过滤（AllowAll 形态零回归）。plan 2673 WI5 Phase 2。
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
}
