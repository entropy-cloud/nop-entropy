package io.nop.devtools.recorder.replay;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.graphql.GraphQLRequestBean;
import io.nop.api.core.rpc.IRpcServiceInvoker;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.IGraphQLExecutionContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 回放期四协议执行适配器（plan 2598 Phase 4）：graphql 与 rest 经 {@link IGraphQLEngine}，
 * rpc-proxy 经 {@link IRpcServiceInvoker}（不经 GraphQL 引擎），http-raw 由回放器显式拒绝。
 */
public class ReplayEngineAdapter {
    private final IGraphQLEngine graphQLEngine;
    private final IRpcServiceInvoker rpcInvoker;
    /** R2.3（plan 2717）：宿主 driver 可注入回放上下文定制（如携带调用方用户态）。 */
    private java.util.function.Consumer<IGraphQLExecutionContext> contextCustomizer;

    public ReplayEngineAdapter withContextCustomizer(java.util.function.Consumer<IGraphQLExecutionContext> customizer) {
        this.contextCustomizer = customizer;
        return this;
    }

    public ReplayEngineAdapter(IGraphQLEngine graphQLEngine, IRpcServiceInvoker rpcInvoker) {
        this.graphQLEngine = graphQLEngine;
        this.rpcInvoker = rpcInvoker;
    }

    /** graphql / rest（/r/*、/p/*）统一经 IGraphQLEngine 回放。 */
    public Object executeGraphqlOrRest(Map<String, Object> request) {
        return executeGraphqlOrRest(request, false);
    }

    /** rest 步骤传 unwrapOperationKey=true（录制侧响应已解包操作键）。 */
    public Object executeGraphqlOrRest(Map<String, Object> request, boolean unwrapOperationKey) {
        if (graphQLEngine == null)
            return null;
        String queryText = (String) request.get("query");
        // R3.2（plan 2720）：真实 ERP REST 录制是原始 HTTP 形态（path/method/headers/body），
        // 无规范化 query——走引擎的 Restful 单 operation 执行口（schema 解析 opType，
        // body→ApiRequest.data），响应形态（status/code/data）与录制侧解包形态对齐。
        if (queryText == null) {
            Object path = request.get("path");
            if (path == null)
                path = request.get("operationName");
            if (path instanceof String pathStr && pathStr.contains("/")) {
                String opName = pathStr.substring(pathStr.lastIndexOf('/') + 1);
                GraphQLRequestBean rpcBean = new GraphQLRequestBean();
                IGraphQLExecutionContext ctx = graphQLEngine.newGraphQLContext(rpcBean);
                if (contextCustomizer != null)
                    contextCustomizer.accept(ctx);
                ApiRequest<Object> apiRequest = new ApiRequest<>();
                apiRequest.setData(request.get("body"));
                graphQLEngine.initRpcContext(ctx, null, opName, apiRequest);
                ApiResponse<?> response = io.nop.api.core.util.FutureHelper
                        .syncGet(graphQLEngine.executeRpcAsync(ctx));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("status", response.getStatus());
                out.put("code", response.getCode());
                out.put("data", response.getData());
                return out;
            }
        }
        // R2.3（plan 2717）：/r/ REST 录制文档是普通化操作文本（无 $data 声明，载荷走
        // HTTP body→引擎 data 变量）。回放文档需显式携带：声明 $data 并在首个 biz 字段
        // 处注入 (data: $data)（JSON 类型实测可承接任意 map 载荷）
        Map<String, Object> vars = (Map<String, Object>) request.get("variables");
        if (queryText != null && !queryText.contains("$data") && vars != null && vars.containsKey("data")) {
            queryText = queryText.replaceFirst("(?s)(mutation\\s*)\\{",
                    "$1(" + java.util.regex.Matcher.quoteReplacement("$data") + ": JSON) {");
            queryText = queryText.replaceFirst("(?s)(\\w+__\\w+)\\s*\\{",
                    "$1(data: " + java.util.regex.Matcher.quoteReplacement("$data") + ") {");
        }
        GraphQLRequestBean bean = new GraphQLRequestBean();
        bean.setQuery(queryText);
        Object operationName = request.get("operationName");
        if (operationName instanceof String str && !str.isEmpty())
            bean.setOperationName(str);
        @SuppressWarnings("unchecked")
        Map<String, Object> variables = (Map<String, Object>) request.get("variables");
        if (variables != null)
            bean.setVariables(variables);

        IGraphQLExecutionContext context = graphQLEngine.newGraphQLContext(bean);
        if (contextCustomizer != null)
            contextCustomizer.accept(context);
        // plan 2598 Phase 5：graphql 步骤与录制侧响应形态对齐（GraphQLResponseBean.data 才是
        // 顶层字段名映射；executeRpc 的 ApiResponse 已解包顶层字段，模板形状不一致）
        io.nop.api.core.beans.graphql.GraphQLResponseBean gql = graphQLEngine.executeGraphQL(context);
        Object data = gql == null ? null : gql.getData();
        // R2.3（plan 2717）：REST 录制响应已解包操作键（data 即实体），回放引擎输出
        // 仍带 {operation:{...}}——单键且含 "__" 时解包对齐（血缘 data.id 提取依赖此形）
        if (unwrapOperationKey && data instanceof Map<?, ?> dataMap && dataMap.size() == 1) {
            Object key = dataMap.keySet().iterator().next();
            if (String.valueOf(key).contains("__"))
                data = dataMap.get(key);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", data);
        // 回放失败可观测：把引擎错误带出（响应模板为子集匹配，模板未声明 errors 键不影响匹配）
        if (gql != null && gql.getErrors() != null && !gql.getErrors().isEmpty())
            out.put("errors", gql.getErrors());
        return out;
    }

    /** rpc-proxy（/px/*）经 IRpcServiceInvoker 回放。 */
    public Object executeRpcProxy(Map<String, Object> request) {
        if (rpcInvoker == null)
            return null;
        String serviceName = String.valueOf(request.get("serviceName"));
        String serviceMethod = String.valueOf(request.get("serviceMethod"));
        ApiRequest<Object> apiRequest = new ApiRequest<>();
        apiRequest.setData(request.get("data"));
        try {
            ApiResponse<?> response = io.nop.api.core.util.FutureHelper.syncGet(
                    rpcInvoker.invokeAsync(serviceName, serviceMethod, apiRequest, null));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", response.getStatus());
            out.put("code", response.getCode());
            out.put("data", response.getData());
            return out;
        } catch (Exception e) {
            throw io.nop.api.core.exceptions.NopException.adapt(e);
        }
    }
}
