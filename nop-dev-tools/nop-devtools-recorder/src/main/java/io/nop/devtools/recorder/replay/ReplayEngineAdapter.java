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
                // newGraphQLContext 需要非空 query（仅用于解析建上下文，实际文档由
                // initRpcContext→initForReturnType 重建）
                GraphQLRequestBean rpcBean = new GraphQLRequestBean();
                rpcBean.setQuery("query{PageProvider__getPage}");
                IGraphQLExecutionContext ctx = graphQLEngine.newGraphQLContext(rpcBean);
                if (contextCustomizer != null)
                    contextCustomizer.accept(ctx);
                Object body = request.get("body");
                if (body == null)
                    body = request.get("data");
                // REST 层对未声明键宽容忽略；executeRpc 的 checkOperationArgs 是硬校验，
                // 这里按 schema 声明过滤 body 键
                ApiRequest<Object> apiRequest = new ApiRequest<>();
                if (body instanceof Map<?, ?> bodyMap) {
                    Map<String, Object> filtered = new LinkedHashMap<>();
                    io.nop.graphql.core.ast.GraphQLFieldDefinition def = null;
                    try {
                        def = graphQLEngine.getOperationDefinition(null, opName);
                    } catch (Exception e) {
                        /* schema 不可用时退化为原样传递 */
                    }
                    java.util.Set<String> declaredKeys = null;
                    if (def != null) {
                        java.util.List<String> names = def.getArgNames();
                        if (names != null)
                            declaredKeys = new java.util.HashSet<>(names);
                    }
                    for (Map.Entry<?, ?> en : bodyMap.entrySet()) {
                        if (declaredKeys == null || declaredKeys.contains(String.valueOf(en.getKey())))
                            filtered.put(String.valueOf(en.getKey()), en.getValue());
                    }
                    apiRequest.setData(filtered);
                } else {
                    apiRequest.setData(body);
                }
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
        // R3.2（plan 2720）：真实 ERP REST 录制的 query 是无参普通化文本（如
        // "query { PageProvider__getPage }"），参数只存在于原始 HTTP body。回放时将 body
        // 包装为 $data 变量注入首个 biz 字段（与 R2.3 的 variables.data 形态对齐）。
        String opField0 = null;
        Object opRef0 = request.get("operationName");
        if (opRef0 == null)
            opRef0 = request.get("path");
        if (opRef0 instanceof String os0 && os0.contains("/"))
            opField0 = os0.substring(os0.lastIndexOf('/') + 1);
        // 录制器的 REST 普通化 doc 可能与 path/operationName 不一致（doc 反映真实执行的
        // 操作）——以 doc 中实际出现的字段为准做 schema 过滤与注入定位
        if (queryText != null && (opField0 == null || !queryText.contains(opField0))) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\w+__\\w+)").matcher(queryText);
            if (m.find())
                opField0 = m.group(1);
        }

        Object rawBody = request.get("body");
        // GraphQL 协议步的 body 是 POST 信封（{query:"mutation...",variables:...}）而非
        // REST 参数表——query 值为字符串且以 query/mutation 开头时跳过内联注入
        boolean gqlEnvelope = rawBody instanceof Map<?, ?> bm0 && bm0.get("query") instanceof String qs0
                && (qs0.trim().startsWith("query") || qs0.trim().startsWith("mutation"));
        if (!gqlEnvelope && queryText != null && !queryText.contains("$data") && rawBody instanceof Map<?, ?> bodyMap
                && !bodyMap.isEmpty() && (vars == null || vars.isEmpty())) {
            // REST body 键即 operation 参数（如 path=...）——直接内联为参数字面量
            // REST 层对 body 中操作未声明的键是宽容忽略的——回放内联参数需同语义：
            // 仅注入 schema 声明的参数（否则 GraphQL 侧硬报 no-defined-param）
            io.nop.graphql.core.ast.GraphQLFieldDefinition opDef = null;
            try {
                opDef = graphQLEngine.getOperationDefinition(null, opField0);
            } catch (Exception e) {
                /* schema 解析失败时退化为全部注入 */
            }
            java.util.Set<String> declared = null;
            if (opDef != null) {
                java.util.List<String> names = opDef.getArgNames();
                if (names != null)
                    declared = new java.util.HashSet<>(names);
            }
            StringBuilder args = new StringBuilder();
            for (Map.Entry<?, ?> en : bodyMap.entrySet()) {
                if (declared != null && !declared.contains(String.valueOf(en.getKey())))
                    continue;
                if (args.length() > 0)
                    args.append(", ");
                Object argVal = en.getValue();
                // 录制侧部分嵌套参数是 JSON 字符串（如 query:"{\"limit\":10}"）——已是
                // GraphQL 字面量则原样内联，其余走 JSON 序列化
                if (argVal instanceof String str && (str.startsWith("{") || str.startsWith("["))) {
                    // 录制侧 JSON 字符串可能带反斜杠转义（如 {\"limit\":10}）——先反转为纯字面量
                    String literal = str.contains("\\") ? str.replace("\\\"","\"").replace("\\n","\n").replace("\\\\","\\") : str;
                    args.append(en.getKey()).append(": ").append(literal);
                } else {
                    // JSON 对象字面量的键带引号，GraphQL 入参对象要求键为裸标识符
                    String literal = io.nop.core.lang.json.JsonTool.serialize(argVal, false);
                    literal = literal.replaceAll("([{,]\\s*)\"(\\w+)\"\\s*:", "$1$2:");
                    args.append(en.getKey()).append(": ").append(literal);
                }
            }
            // 参数注入目标字段：录制的普通化 doc 可能聚合多个字段（页面批量加载），
            // 以 operationName 对应的字段为准，而非 doc 中首个字段
            String opField = null;
            Object opRef = request.get("operationName");
            if (opRef == null)
                opRef = request.get("path");
            if (opRef instanceof String os && os.contains("/"))
                opField = os.substring(os.lastIndexOf('/') + 1);
            if (opField == null || opField.isEmpty() || !queryText.contains(opField))
                opField = null;
            if (opField != null) {
                String injected = queryText.replaceFirst("(?s)(" + opField + ")",
                        "$1(" + java.util.regex.Matcher.quoteReplacement(args.toString()) + ")");
                if (!injected.equals(queryText))
                    queryText = injected;
                else
                    queryText = queryText.replaceFirst("(?s)(\\w+__\\w+)",
                            "$1(" + java.util.regex.Matcher.quoteReplacement(args.toString()) + ")");
            } else {
                queryText = queryText.replaceFirst("(?s)(\\w+__\\w+)",
                        "$1(" + java.util.regex.Matcher.quoteReplacement(args.toString()) + ")");
            }
            queryText = queryText.replaceFirst("(?s)((query|mutation)\\s*)\\{",
                    "$1{");
        }
        if (queryText != null && !queryText.contains("$data") && vars != null && vars.containsKey("data")) {
            queryText = queryText.replaceFirst("(?s)((query|mutation)\\s*)\\{",
                    "$1(" + java.util.regex.Matcher.quoteReplacement("$data") + ": JSON) {");
            // 首个 biz 字段可能无选择集（如 "query { Op__x }"），不强依赖后随 '{'
            queryText = queryText.replaceFirst("(?s)(\\w+__\\w+)",
                    "$1(data: " + java.util.regex.Matcher.quoteReplacement("$data") + ")");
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
        // R3.2（plan 2720）：录制侧 REST/rpc-proxy 响应模板含 status 键——回放输出同形
        out.put("status", data == null ? -1 : 0);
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
