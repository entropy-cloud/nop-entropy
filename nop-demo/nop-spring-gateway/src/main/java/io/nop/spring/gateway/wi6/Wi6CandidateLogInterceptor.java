package io.nop.spring.gateway.wi6;

import io.nop.api.core.beans.ApiRequest;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.interceptor.IGatewayInterceptor;
import io.nop.gateway.core.streaming.GatewayStreamingConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * plan 2674 WI6 E-2 矩阵 deployment-only evidence interceptor（nop-spring-gateway
 * 独立部署模块，非产品代码）：把 failover 链 sinkCandidate 下沉的候选事实
 * （provider/model/accountKey 尾 4 位/baseUrl 覆盖/attempt）落日志，作为「候选面含两
 * accountKey」「user 绑定路由到各自后端」的网关侧实测证据（评审 Major 可观测判定）。
 * 挂载序在 nopAiGatewayFailoverInterceptor 之后（onRequest 时序：failover 先 sink，本
 * 拦截器后读）。accountKey 只落尾 4 位（不落密钥本体）。
 */
public class Wi6CandidateLogInterceptor implements IGatewayInterceptor {

    private static final Logger LOG = LoggerFactory.getLogger(Wi6CandidateLogInterceptor.class);

    @Override
    public ApiRequest<?> onRequest(ApiRequest<?> request, IGatewayContext svcCtx) {
        String accountKey = request.getStringProperty("nop.ai.gateway.failover.accountKey");
        String masked = accountKey == null ? "main(null)" : "***" + tail(accountKey);
        LOG.info("wi6-candidate: provider={}, model={}, accountKey={}, baseUrlOverride={}, attempt={}",
                request.getStringProperty("nop.ai.gateway.failover.provider"),
                request.getStringProperty("nop.ai.gateway.failover.model"),
                masked,
                request.getStringProperty(GatewayStreamingConstants.PROP_BASE_URL),
                request.getStringProperty("nop.ai.gateway.failover.attempt"));
        return request;
    }

    private static String tail(String s) {
        return s.length() <= 4 ? s : s.substring(s.length() - 4);
    }
}
