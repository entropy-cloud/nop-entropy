/**
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.http.api.support;

import io.nop.api.core.ApiConstants;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.util.ICancelToken;
import io.nop.http.api.client.HttpRequest;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.client.IHttpClientEnhancer;

import java.util.List;
import java.util.Map;

/**
 * plan 2598 Phase 1：出站 HTTP 客户端 trace/录制头透传增强器。
 *
 * <p>经 {@code http-api.beans.xml} 既有 {@code <ioc:collect-beans
 * name-prefix="nopHttpClientEnhancer_"/>} 自动装配。行为：
 * <ul>
 * <li>observability WI3（Plan 2621）：经门面 injectToHeaders 注入 W3C traceparent/baggage
 * （baggage 白名单与 4KiB 上限由门面承载）；旧 nop-trace 私有头已删除（无兼容期）；</li>
 * <li>活跃录制头（nop-record-session / nop-interaction-id / nop-client-seq）
 * 从 {@code IContext.getPropagateRpcHeaders()} 白名单集合中透传——保持
 * CFG_RPC_PROPAGATE_HEADERS 白名单语义，未配置白名单时不外泄。</li>
 * </ul>
 *
 * <p>无 context 时零分配快速返回。
 */
public class TraceContextHttpClientEnhancer implements IHttpClientEnhancer {
    @Override
    public IHttpClient enhance(IHttpClient client) {
        return new TraceContextHttpClient(client);
    }

    static class TraceContextHttpClient extends DelegateHttpClient {
        TraceContextHttpClient(IHttpClient httpClient) {
            super(httpClient);
        }

        @Override
        protected void onRequestBegin(HttpRequest request, ICancelToken cancelToken) {
            propagate(request);
            super.onRequestBegin(request, cancelToken);
        }

        private void propagate(HttpRequest request) {
            IContext ctx = ContextProvider.currentContext();
            if (ctx == null)
                return;

            // W3C 传播注入：经门面写 traceparent/baggage（Map<String,Object> 单值语义适配）
            Map<String, List<String>> propagated = new java.util.HashMap<>();
            io.nop.api.core.trace.TraceFacadeProvider.instance().injectToHeaders(propagated);
            for (Map.Entry<String, List<String>> entry : propagated.entrySet()) {
                if (request.getHeader(entry.getKey()) == null && !entry.getValue().isEmpty())
                    request.header(entry.getKey(), entry.getValue().get(0));
            }

            Map<String, Object> propagateHeaders = ctx.getPropagateRpcHeaders();
            if (propagateHeaders == null || propagateHeaders.isEmpty())
                return;

            propagateHeader(request, propagateHeaders, ApiConstants.HEADER_RECORD_SESSION);
            propagateHeader(request, propagateHeaders, ApiConstants.HEADER_INTERACTION_ID);
            propagateHeader(request, propagateHeaders, ApiConstants.HEADER_CLIENT_SEQ);
        }

        private void propagateHeader(HttpRequest request, Map<String, Object> propagateHeaders, String name) {
            if (request.getHeader(name) != null)
                return;
            Object value = propagateHeaders.get(name);
            if (value != null)
                request.header(name, value);
        }
    }
}
