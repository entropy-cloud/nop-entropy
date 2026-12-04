/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.graphql.GraphQLRequestBean;
import io.nop.api.core.rpc.IRpcServiceInvoker;
import io.nop.graphql.core.engine.IGraphQLEngine;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 测试用本地 rpc 分派桩（plan 2604 FT2.3 Proof）：IRpcServiceInvoker 契约真实
 * （player → adapter → invoker 分派链），后端委托真实 IGraphQLEngine 执行真实业务
 * 操作（真实 H2 + 真实 biz service）——query 模板由测试装配按 op 显式声明，
 * 变量取自 ApiRequest.data（与 runProxy 请求体语义一致）。
 *
 * <p>平台当前无本地 IRpcServiceInvoker 实现（仅 cluster/HTTP 远程形态，
 * `nopProxyRpcServiceInvoker` 由应用装配）——本桩即 E2E 宿主的"应用侧装配"。
 */
public class TestLocalRpcInvoker implements IRpcServiceInvoker {
    private IGraphQLEngine graphqlEngine;
    /** opName → GraphQL 查询模板（变量名与 data 键一致）。 */
    private Map<String, String> queryTemplates;

    public void setGraphqlEngine(IGraphQLEngine graphqlEngine) {
        this.graphqlEngine = graphqlEngine;
    }

    public void setQueryTemplates(Map<String, String> queryTemplates) {
        this.queryTemplates = queryTemplates;
    }

    @Override
    public CompletionStage<ApiResponse<?>> invokeAsync(String serviceName, String serviceMethod,
                                                       ApiRequest<?> request, io.nop.api.core.util.ICancelToken cancelToken) {
        String template = queryTemplates == null ? null : queryTemplates.get(serviceMethod);
        if (template == null || graphqlEngine == null)
            return CompletableFuture.failedFuture(
                    new IllegalStateException("no local rpc dispatch for " + serviceName + "/" + serviceMethod));
        GraphQLRequestBean bean = new GraphQLRequestBean();
        bean.setQuery(template);
        if (request != null && request.getData() instanceof Map<?, ?> data && !data.isEmpty())
            bean.setVariables(new java.util.LinkedHashMap<>((Map<String, Object>) data));

        // 同步在调用线程执行（回放线程持有上下文窗口；异步线程会丢失 nop 上下文）
        io.nop.api.core.beans.graphql.GraphQLResponseBean gql =
                graphqlEngine.executeGraphQL(graphqlEngine.newGraphQLContext(bean));
        ApiResponse<Object> response = new ApiResponse<>();
        response.setStatus(0);
        response.setData(gql == null ? null : gql.getData());
        if (gql != null && gql.getErrors() != null && !gql.getErrors().isEmpty())
            response.setStatus(-1);
        return CompletableFuture.completedFuture(response);
    }
}
