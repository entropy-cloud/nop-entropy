/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.graphql.core.web;

import io.nop.api.core.ApiConstants;
import io.nop.api.core.beans.ApiMessage;
import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.beans.FieldSelectionBean;
import io.nop.api.core.beans.WebContentBean;
import io.nop.api.core.beans.graphql.GraphQLRequestBean;
import io.nop.api.core.beans.graphql.GraphQLResponseBean;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.json.JSON;
import io.nop.api.core.time.CoreMetrics;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.api.core.util.FutureHelper;
import io.nop.api.core.util.IOrdered;
import io.nop.commons.functional.IAsyncFunctionInvoker;
import io.nop.commons.functional.ITriFunction;
import io.nop.commons.functional.Lazy;
import io.nop.commons.util.StringHelper;
import io.nop.core.context.IServiceContext;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.model.selection.FieldSelectionBeanParser;
import io.nop.core.resource.IResource;
import io.nop.graphql.core.GraphQLConstants;
import io.nop.graphql.core.IGraphQLExecutionContext;
import io.nop.graphql.core.IGraphQLLogger;
import io.nop.graphql.core.ast.GraphQLOperationType;
import io.nop.graphql.core.engine.ICancelTokenManger;
import io.nop.graphql.core.engine.IGraphQLEngine;
import io.nop.graphql.core.jsonrpc.JsonRpcService;
import io.nop.graphql.core.utils.GraphQLArgsHelper;
import io.nop.graphql.core.utils.GraphQLResponseHelper;
import io.nop.rpc.api.ContextBinder;
import io.nop.api.core.rpc.IRpcServiceInvoker;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import static io.nop.graphql.core.GraphQLErrors.ERR_GRAPHQL_NULL_REQUEST;
import static io.nop.graphql.core.GraphQLConfigs.CFG_GRAPHQL_MAKER_CHECKER_ENABLED;

public abstract class GraphQLWebService {
    static final Logger LOG = LoggerFactory.getLogger(GraphQLWebService.class);

    /**
     * plan 2598 Phase 1：从单 Bean 查找升级为多播——按 {@link IOrdered#order()} 升序
     * 扇出全部 {@link IGraphQLLogger}（兼容 nop-auth-service 的 GraphQLAuditLogger 与
     * 录制 RecordingGraphQLLogger 双 Bean 并存，消除 ERR_IOC_MULTIPLE_BEAN_WITH_TYPE）。
     */
    protected final Lazy<List<IGraphQLLogger>> graphQLLoggers = Lazy.of(() -> {
        Map<String, IGraphQLLogger> beans = BeanContainer.instance().getBeansOfType(IGraphQLLogger.class);
        if (beans == null || beans.isEmpty())
            return Collections.emptyList();
        List<IGraphQLLogger> loggers = new ArrayList<>(beans.values());
        loggers.sort(Comparator.comparingInt(logger -> {
            if (logger instanceof IOrdered)
                return ((IOrdered) logger).order();
            return IOrdered.NORMAL_PRIORITY;
        }));
        return loggers;
    });

    public GraphQLWebService() {

    }

    protected <T> CompletionStage<T> runGraphQL(String body,
                                                BiFunction<GraphQLResponseBean, IGraphQLExecutionContext, T> responseBuilder) {
        IGraphQLEngine engine = BeanContainer.instance().getBeanByType(IGraphQLEngine.class);
        long beginTime = CoreMetrics.currentTimeMillis();

        ContextBinder binder = new ContextBinder();
        IGraphQLExecutionContext context = null;
        // observability WI4（Plan 2622）：operation 级 span（request 解析成功后开启；
        // 同步异常路径经 null 守卫标注）
        final TraceScope[] spanHolder = new TraceScope[1];
        try {

            GraphQLRequestBean request = (GraphQLRequestBean) JSON.parseToBean(null, body, GraphQLRequestBean.class);
            if (request == null)
                throw new NopException(ERR_GRAPHQL_NULL_REQUEST);
            LOG.debug("nop.graphql.parse:vars={},document=\n{}", request.getVariables(), request.getQuery());

            context = engine.newGraphQLContext(request);
            context.setMakerCheckerEnabled(CFG_GRAPHQL_MAKER_CHECKER_ENABLED.get());
            context.setRequestHeaders(getHeaders());
            prepareContext(context);

            ApiRequest<GraphQLRequestBean> req = ApiRequest.build(request);
            req.setHeaders(context.getRequestHeaders());
            binder.init(req);

            IGraphQLExecutionContext ctx = context;
            // observability WI4（Plan 2622）：GraphQL 请求边界 operation 级 span。
            // plan 2646 T-1：链挂载完成后在请求线程 detach scope（恢复请求线程 trace
            // 状态，span 保持 open）；不再跨线程操作 ThreadLocal/OTel Context——
            // 不改变 2598 的 log→build→responseBuilder→binder.close 顺序约束。
            // recordError 标注：异常路径在 exceptionally、业务错误路径（res.errorCode
            // 非空）在 thenApply 内完成；whenComplete 只兜底 responseBuilder 自身
            // 抛错 + close（end span）
            Map<String, Object> spanAttrs = new java.util.HashMap<>();
            spanAttrs.put("operationName", String.valueOf(request.getOperationName()));
            // tenantId 取当前请求上下文（IContext 视图；IGraphQLExecutionContext 不直接暴露 tenantId）
            io.nop.api.core.context.IContext tenantCtx = io.nop.api.core.context.ContextProvider.currentContext();
            if (tenantCtx != null && tenantCtx.getTenantId() != null)
                spanAttrs.put("tenantId", tenantCtx.getTenantId());
            spanHolder[0] = TraceFacadeProvider.instance().startSpan("graphql.operation", spanAttrs);
            // observability WI8（Plan 2626）：结构化日志 trace 字段（入口捕获——thenApply 在完成线程执行）
            io.nop.api.core.trace.TraceFacade traceFacade = TraceFacadeProvider.instance();
            String logTraceId = traceFacade.currentTraceId();
            String logSpanId = traceFacade.currentSpanId();
            String logRequestId = tenantCtx == null ? null : tenantCtx.getRequestId();
            CompletionStage<T> future = engine.executeGraphQLAsync(context).thenApply(res -> {
                LOG.info("nop.graphql.end-graphql-request:usedTime={},query={},errorCode={},msg={},traceId={},spanId={},requestId={}",
                        CoreMetrics.currentTimeMillis() - beginTime, request.getQuery(), res.getErrorCode(),
                        res.getMsg(), logTraceId, logSpanId, logRequestId);
                logGraphQLResult(beginTime, res, null, ctx);
                // 业务错误（res 含 errorCode/errors）不进 exceptionally：span 必须同样标注失败
                if (spanHolder[0] != null && !StringHelper.isEmpty(res.getErrorCode()))
                    spanHolder[0].getSpan().recordError(
                            new IllegalStateException("graphql-response-error:" + res.getErrorCode()));
                return responseBuilder.apply(res, ctx);
            }).exceptionally(e -> {
                if (spanHolder[0] != null && e != null)
                    // 执行异常路径：span 标注必须在恢复为正常返回值之前完成
                    spanHolder[0].getSpan().recordError(e);
                if (e != null) {
                    logGraphQLResult(beginTime, null, e, ctx);
                }
                return responseBuilder.apply(engine.buildGraphQLResponse(null, e, ctx), ctx);
            }).whenComplete((v, e) -> {
                if (spanHolder[0] != null) {
                    if (e != null)
                        spanHolder[0].getSpan().recordError(e);
                    spanHolder[0].close();
                }
                binder.close();
            });
            // plan 2646 T-1：请求线程同步段结束即解除 span 与 binder 传播 scope 的线程绑定
            //（span 保持 open，完成回调中仅 end）；binder context 关闭语义仍在 whenComplete
            if (spanHolder[0] != null)
                spanHolder[0].detach();
            binder.detachTraceScope();
            return future;
        } catch (Exception e) {
            // plan 2598：同步异常路径顺序统一为 log*Result → build*Response → responseBuilder.apply
            // → finally binder.close()，确保 nop-server-seq 写回发生在响应序列化之前
            try {
                logGraphQLResult(beginTime, null, e, context);
                if (spanHolder[0] != null) {
                    spanHolder[0].getSpan().recordError(e);
                    spanHolder[0].close();
                }
                return FutureHelper.success(responseBuilder.apply(engine.buildGraphQLResponse(null, e, context), context));
            } finally {
                binder.close();
            }
        }
    }

    /**
     * 在 {@link #runGraphQL(String, BiFunction)}
     * 的基础上对响应状态和响应体数据进行统一转换，在处理 GraphQL 风格请求时，仅需要在回调函数
     * `responseBuilder` 中根据 header、body、status 处理响应即可，无需关注对 header、body 等的转换。
     * <p/>
     * 默认响应体数据的构造逻辑为：<per>
     * String body = JsonTool.serialize(response, false);
     * </per>
     *
     * @param responseBuilder 响应处理函数，其有以下入参：<ul>
     *                        <li>headers: 响应头 Map 集合，来自于 {@link IServiceContext#getResponseHeaders()}。不为 `null`；</li>
     *                        <li>body: 响应体数据；</li>
     *                        <li>status: 响应状态，始终为 `200`；</li>
     *                        </ul>
     */
    protected <T> CompletionStage<T> runGraphQL(String body,
                                                ITriFunction<Map<String, Object>, String, Integer, T> responseBuilder) {
        return runGraphQL(body, (response, gqlContext) -> {
            String json = JsonTool.serialize(response, false);
            Map<String, Object> headers = gqlContext != null ? gqlContext.getResponseHeaders() : null;

            return responseBuilder.apply(headers != null ? new HashMap<>(headers) : new HashMap<>(), json, 200);
        });
    }

    protected void logRpcResult(long beginTime, ApiResponse<?> result, Throwable exception, IGraphQLExecutionContext context) {
        List<IGraphQLLogger> loggers = graphQLLoggers.get();
        for (int i = 0, n = loggers.size(); i < n; i++) {
            try {
                loggers.get(i).onRpcExecute(context, beginTime, result, exception);
            } catch (Exception e) {
                LOG.error("nop.graphql.log-rpc-error:{}", e.toString(), e);
            }
        }
    }

    protected void logGraphQLResult(long beginTime, GraphQLResponseBean result, Throwable exception, IGraphQLExecutionContext context) {
        List<IGraphQLLogger> loggers = graphQLLoggers.get();
        for (int i = 0, n = loggers.size(); i < n; i++) {
            try {
                loggers.get(i).onGraphQLExecute(context, beginTime, result, exception);
            } catch (Exception e) {
                LOG.error("nop.graphql.log-graphql-error:{}", e.toString(), e);
            }
        }
    }

    protected IGraphQLExecutionContext newGraphQLContext(IGraphQLEngine engine) {
        return engine.newGraphQLContextFromContext(null);
    }

    protected Response buildJaxrsGraphQLResponse(GraphQLResponseBean res, IGraphQLExecutionContext context) {
        String body = JSON.stringify(res);
        LOG.debug("nop.graphql.response:{}", body);

        return JaxrsHelper.buildJaxrsResponse(context != null ? context.getResponseHeaders() : null, body, 200);
    }

    protected <T> CompletionStage<T> runProxy(String serviceName,
                                              String serviceMethod,
                                              Supplier<ApiRequest<?>> requestBuilder,
                                              ITriFunction<Map<String, Object>, String, Integer, T> responseBuilder) {
        return runProxy(serviceName, serviceMethod, requestBuilder, (response, gqlContext) -> {
            return buildRestResponse(response, responseBuilder);
        });
    }

    protected <T> CompletionStage<T> runProxy(String serviceName,
                                              String serviceMethod,
                                              Supplier<ApiRequest<?>> requestBuilder,
                                              BiFunction<ApiResponse<?>, IGraphQLExecutionContext, T> responseBuilder) {
        IRpcServiceInvoker invoker = (IRpcServiceInvoker) BeanContainer.instance()
                .getBean(GraphQLConstants.BEAN_NOP_PROXY_RPC_SERVICE_INVOKER);
        IGraphQLEngine graphqlEngine = BeanContainer.getBeanByType(IGraphQLEngine.class);

        long beginTime = CoreMetrics.currentTimeMillis();

        ContextBinder binder = new ContextBinder();
        IGraphQLExecutionContext ctx = null;
        try {
            // plan 2598：requestBuilder.get() 移入受保护路径，异常时 binder 能被关闭、日志可观测
            ApiRequest<?> request = requestBuilder.get();

            if (LOG.isDebugEnabled()) {
                LOG.debug("nop.graphql.rpc-proxy:serviceName={}, serviceMethod={},request={}", serviceName,
                        serviceMethod, JSON.serialize(request, true));
            }

            ctx = newGraphQLContext(graphqlEngine);
            final IGraphQLExecutionContext gctx = ctx;
            ICancelTokenManger cancelTokenManger = graphqlEngine.getCancelTokenManager();

            // plan 2598：runProxy 场景下将元数据写入 ctx（不改 IGraphQLExecutionContext 公共接口），
            // 供 IGraphQLLogger（如 GraphQLAuditLogger、RecordingGraphQLLogger）观测
            if (request.getHeaders() != null)
                gctx.getServiceContext().setRequestHeaders(request.getHeaders());
            gctx.getContext().setAttribute(GraphQLConstants.ATTR_RPC_SERVICE_NAME, serviceName);
            gctx.getContext().setAttribute(GraphQLConstants.ATTR_RPC_SERVICE_METHOD, serviceMethod);
            // plan 2604 FT2.1：原始代理请求入属性槽（观测面），供 IGraphQLLogger 捕获代理载荷
            gctx.getContext().setAttribute(GraphQLConstants.ATTR_RPC_REQUEST, request);

            binder.init(request);
            IAsyncFunctionInvoker wrapped = cancelTokenManger.buildInvoker(gctx.getServiceContext());

            CompletionStage<ApiResponse<?>> future = wrapped.invokeAsync(req -> {
                return invoker.invokeAsync(serviceName, serviceMethod, req, gctx.getServiceContext());
            }, request);

            return future.thenApply(res -> {
                LOG.info("nop.graphql.end-rpc-proxy:usedTime={},serviceName={},serviceMethod={},errorCode={},msg={}",
                        CoreMetrics.currentTimeMillis() - beginTime, serviceName, serviceMethod,
                        res.getCode(), res.getMsg());
                logRpcResult(beginTime, res, null, gctx);
                return responseBuilder.apply(res, gctx);
            }).exceptionally(e -> {
                if (e != null) {
                    logRpcResult(beginTime, null, e, gctx);
                }
                return responseBuilder.apply(graphqlEngine.buildRpcResponse(null, e, gctx), gctx);
            }).whenComplete((r, e) -> {
                binder.close();
            });
        } catch (Exception e) {
            // plan 2598：同步异常路径顺序统一为 log*Result → build*Response → responseBuilder.apply
            // → finally binder.close()
            try {
                logRpcResult(beginTime, null, e, ctx);
                return FutureHelper.success(responseBuilder.apply(
                        graphqlEngine.buildRpcResponse(null, e, ctx), ctx));
            } finally {
                binder.close();
            }
        }
    }

    protected <T> CompletionStage<T> runRest(GraphQLOperationType expectedOpType, String operationName,
                                             Supplier<ApiRequest<?>> requestBuilder,
                                             BiFunction<ApiResponse<?>, IGraphQLExecutionContext, T> responseBuilder
    ) {
        IGraphQLEngine engine = BeanContainer.instance().getBeanByType(IGraphQLEngine.class);

        long beginTime = CoreMetrics.currentTimeMillis();

        ContextBinder binder = new ContextBinder();
        IGraphQLExecutionContext context = null;
        final TraceScope[] spanHolder = new TraceScope[1];
        try {
            context = newGraphQLContext(engine);
            ApiRequest<?> request = requestBuilder.get();

            if (LOG.isDebugEnabled()) {
                LOG.debug("nop.graphql.rpc-request:operationName={},request={}", operationName,
                        JSON.serialize(request, true));
            }
            engine.initRpcContext(context, expectedOpType, operationName, request);
            context.setMakerCheckerEnabled(CFG_GRAPHQL_MAKER_CHECKER_ENABLED.get());
            prepareContext(context);

            binder.init(request);

            IGraphQLExecutionContext ctx = context;
            Map<String, Object> spanAttrs = new java.util.HashMap<>();
            spanAttrs.put("operationName", operationName);
            io.nop.api.core.context.IContext requestCtx = io.nop.api.core.context.ContextProvider.currentContext();
            String requestId = requestCtx == null ? null : requestCtx.getRequestId();
            if (requestCtx != null && requestCtx.getTenantId() != null)
                spanAttrs.put("tenantId", requestCtx.getTenantId());
            if (requestId != null)
                spanAttrs.put("requestId", requestId);
            spanHolder[0] = TraceFacadeProvider.instance().startSpan("graphql.operation", spanAttrs);
            io.nop.api.core.trace.TraceFacade traceFacade = TraceFacadeProvider.instance();
            String logTraceId = traceFacade.currentTraceId();
            String logSpanId = traceFacade.currentSpanId();
            CompletionStage<T> future = engine.executeRpcAsync(context).thenApply(res -> {
                LOG.info("nop.graphql.end-rpc-request:usedTime={},operationName={},errorCode={},msg={},traceId={},spanId={},requestId={}",
                        CoreMetrics.currentTimeMillis() - beginTime, operationName, res.getCode(), res.getMsg(),
                        logTraceId, logSpanId, requestId);
                logRpcResult(beginTime, res, null, ctx);
                return responseBuilder.apply(res, ctx);
            }).exceptionally(e -> {
                if (spanHolder[0] != null && e != null)
                    spanHolder[0].getSpan().recordError(e);
                if (e != null) {
                    logRpcResult(beginTime, null, e, ctx);
                }
                return responseBuilder.apply(engine.buildRpcResponse(null, e, ctx), ctx);
            }).whenComplete((r, e) -> {
                if (spanHolder[0] != null) {
                    if (e != null)
                        spanHolder[0].getSpan().recordError(e);
                    spanHolder[0].close();
                }
                binder.close();
            });
            if (spanHolder[0] != null)
                spanHolder[0].detach();
            binder.detachTraceScope();
            return future;
        } catch (Exception e) {
            // plan 2598：同步异常路径顺序统一修正（见 runProxy 注释）
            try {
                logRpcResult(beginTime, null, e, context);
                if (spanHolder[0] != null) {
                    spanHolder[0].getSpan().recordError(e);
                    spanHolder[0].close();
                }
                return FutureHelper.success(responseBuilder.apply(engine.buildRpcResponse(null, e, context), context));
            } finally {
                binder.close();
            }
        }
    }

    /**
     * 在 {@link #runRest(GraphQLOperationType, String, Supplier, BiFunction)}
     * 的基础上对响应状态和响应体数据进行统一转换，在处理 Rest 风格请求时，仅需要在回调函数
     * `responseBuilder` 中根据 header、body、status 处理响应即可，无需关注对 header、body 等的转换。
     * <p/>
     * 默认响应体数据的构造逻辑为：<per>
     * String body = JSON.stringify(response.cloneInstance(false));
     * </per>
     *
     * @param responseBuilder 响应的处理函数，其有以下入参：<ul>
     *                        <li>headers: 响应头 Map 集合，来自于 {@link ApiMessage#getHeaders()}。不为 `null`；</li>
     *                        <li>body: 响应体数据；</li>
     *                        <li>status: 响应状态，来自于 {@link ApiResponse#getHttpStatus()}，在原值为 `0` 时，该入参实际传入 `200`；</li>
     *                        </ul>
     */
    protected <T> CompletionStage<T> runRest(GraphQLOperationType expectedOpType, String operationName,
                                             Supplier<ApiRequest<?>> requestBuilder,
                                             ITriFunction<Map<String, Object>, String, Integer, T> responseBuilder
    ) {
        return runRest(expectedOpType, operationName, requestBuilder, (response, gqlContext) -> {
            return buildRestResponse(response, responseBuilder);
        });
    }


    protected <T> T buildRestResponse(ApiResponse<?> response, ITriFunction<Map<String, Object>, String, Integer, T> responseBuilder) {
        int status = response.getHttpStatus();
        if (status == 0) {
            status = 200;
        }

        String body = JSON.stringify(response.cloneInstance(false));
        Map<String, Object> headers = response.getHeaders();

        return responseBuilder.apply(headers, body, status);
    }

    protected Response buildJaxrsRestResponse(ApiResponse<?> res, IGraphQLExecutionContext context) {
        Response response = JaxrsHelper.buildJaxrsResponse(res);
        LOG.debug("nop.graphql.response:{}", response.getEntity());
        return response;
    }


    protected void prepareContext(IGraphQLExecutionContext context) {

    }

    protected Map<String, String> getParams() {
        return Collections.emptyMap();
    }

    protected Map<String, Object> getHeaders() {
        return Collections.emptyMap();
    }


    protected ApiRequest<Map<String, Object>> buildRequest(String body, String selection, boolean addParams) {
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        Map<String, Object> map = null;
        if (!StringHelper.isEmpty(body)) {
            map = (Map<String, Object>) JSON.parse(body);
        }
        if (map == null)
            map = new LinkedHashMap<>();

        if (addParams) {
            Map<String, String> params = getParams();
            for (String name : params.keySet()) {
                if (name.startsWith(GraphQLConstants.SYS_PARAM_PREFIX))
                    continue;
                map.put(name, params.get(name));
            }
        }

        request.setHeaders(getHeaders());
        if (!StringHelper.isEmpty(selection)) {
            request.setSelection(parseSelection(selection));
        }

        GraphQLArgsHelper.normalizeSubArgs(request.getSelection(), map);
        request.setData(map);
        return request;
    }

    protected FieldSelectionBean parseSelection(String selection) {
        return new FieldSelectionBeanParser().parseFromText(null, selection);
    }

    /**
     * 统一的分页查询处理和响应转换函数
     * <p/>
     * 该函数对请求数据进行统一解析，并在完成分页处理后，向回调函数
     * `responseBuilder` 提供响应对象 {@link ApiResponse}
     * 和 GraphQL 上下文 {@link IGraphQLExecutionContext}，
     * 可以在该回调函数中调用 {@link #consumeWebContent(ApiResponse, WebContentBean, ITriFunction)}，
     * 并根据 {@link WebContentBean#getContent() 响应内容} 的类型做响应处理。
     */
    protected <T> CompletionStage<T> doPageQuery(GraphQLOperationType operationType,
                                                 String query, String selection, String args,
                                                 BiFunction<ApiResponse<?>, IGraphQLExecutionContext, T> responseBuilder) {
        int pos = query.indexOf('/');
        String operationName = query;
        String path = pos > 0 ? query.substring(pos) : null;
        if (pos > 0) {
            operationName = query.substring(0, pos);
        }

        return runRest(operationType, operationName, () -> {
            ApiRequest<Map<String, Object>> req = buildRequest(args, selection, true);

            if (path != null) {
                req.getData().put(GraphQLConstants.PARAM_PATH, path);
            }
            return req;
        }, responseBuilder);
    }

    protected CompletionStage<ApiResponse<String>> runJsonRpc(String body, Map<String, Object> headers) {
        JsonRpcService service = BeanContainer.getBeanByType(JsonRpcService.class);
        return service.executeAsync(body, headers);
    }

    protected Response buildJaxrsPageResponse(ApiResponse<?> response, IGraphQLExecutionContext context) {
        WebContentBean contentBean = buildWebContent(response);

        return consumeWebContent(response, contentBean, (headers, content, status) -> {
            if (content instanceof IResource) {
                IResource resource = (IResource) content;

                File file = resource.toFile();
                if (file == null) {
                    content = (StreamingOutput) resource::writeToStream;
                } else {
                    content = file;
                }
            }

            return JaxrsHelper.buildJaxrsResponse(headers, content, status);
        });
    }

    /**
     * 统一构造响应状态和响应头，并调用回调函数 `contentConsumer` 完成对响应的处理
     * <p/>
     * 具体使用方式见 {@link #buildJaxrsPageResponse(ApiResponse, IGraphQLExecutionContext)}
     *
     * @param contentBean     通过 {@link #buildWebContent(ApiResponse)} 构造
     * @param contentConsumer 对 {@link WebContentBean#getContent()} 的处理函数，其有如下参数：<ul>
     *                        <li>headers: 响应头 Map 集合，来自于 {@link ApiMessage#getHeaders()}，并已根据
     *                        `contentBean.getContentType()` 和 `contentBean.getFileName()`
     *                        设置 {@link ApiConstants#HEADER_CONTENT_TYPE} 等响应头。不为 `null`；</li>
     *                        <li>content: 响应体数据，来自于 `contentBean.getContent()`；</li>
     *                        <li>status: 响应状态，来自于 {@link ApiResponse#getHttpStatus()}，在原值为 `0` 时，该入参实际传入 `200`；</li>
     *                        </ul>
     */
    protected <T> T consumeWebContent(
            ApiResponse<?> response, WebContentBean contentBean,
            ITriFunction<Map<String, Object>, Object, Integer, T> contentConsumer
    ) {
        return GraphQLResponseHelper.consumeWebContent(response, contentBean, (invokeHeaderSet, content, status) -> {
            Map<String, Object> headers = new HashMap<>();
            invokeHeaderSet.accept(headers::put);

            return contentConsumer.apply(headers, contentBean.getContent(), status);
        });
    }

    /**
     * 根据 {@link ApiResponse#getData()} 的实际类型构造 {@link WebContentBean}
     * <p/>
     * 构造过程中将会对响应数据做 JSON 序列化等转换处理，并同时确定响应头 `Content-Type` 的值
     */
    protected WebContentBean buildWebContent(ApiResponse<?> response) {
        WebContentBean contentBean;

        Object data = response.getData();
        if (data instanceof String) {
            contentBean = new WebContentBean(WebContentBean.CONTENT_TYPE_TEXT, data);
        } else if (data instanceof WebContentBean) {
            contentBean = (WebContentBean) data;
        } else if (data instanceof Map) {
            Map<String, Object> map = (Map<String, Object>) data;

            if (map.containsKey("contentType") && map.containsKey("content") && map.size() >= 2) {
                String contentType = ConvertHelper.toString(map.get("contentType"));
                Object content = map.get("content");
                String fileName = (String) map.get("fileName");

                if (!(content instanceof String //
                        || content instanceof InputStream //
                        || content instanceof File //
                        || content instanceof byte[] //
                        || content instanceof IResource) //
                ) {
                    content = JSON.stringify(content);
                }

                contentBean = new WebContentBean(contentType, content, fileName);
            } else {
                contentBean = buildWebJsonContent(response);
            }
        } else {
            contentBean = buildWebJsonContent(response);
        }

        if (contentBean != null && contentBean.getContent() instanceof String) {
            LOG.debug("nop.graphql.response:{}", contentBean.getContent());
        }

        return contentBean;
    }

    protected WebContentBean buildWebJsonContent(ApiResponse<?> response) {
        String content;
        if (response.isOk()) {
            content = JSON.stringify(response.getData());
        } else {
            content = JSON.stringify(response.cloneInstance(false));
        }

        return new WebContentBean(WebContentBean.CONTENT_TYPE_JSON + ";charset=UTF-8", content);
    }
}
