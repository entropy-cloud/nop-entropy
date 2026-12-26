/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.gateway.http;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.json.JSON;
import io.nop.api.core.rpc.IRpcServiceInvoker;
import io.nop.api.core.util.FutureHelper;
import io.nop.commons.functional.IAsyncFunctionInvoker;
import io.nop.commons.util.StringHelper;
import io.nop.core.exceptions.ErrorMessageManager;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.resource.IResourceObjectLoader;
import io.nop.core.resource.cache.ResourceCacheEntry;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.core.error.IGatewayErrorResponseMapper;
import io.nop.gateway.core.streaming.StreamingResponse;
import io.nop.gateway.impl.GatewayHandler;
import io.nop.gateway.model.GatewayRouteModel;
import io.nop.gateway.model.GatewayModel;
import io.nop.http.api.HttpApiConstants;
import io.nop.http.api.HttpStatus;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.server.IHttpServerContext;
import io.nop.http.api.server.IHttpServerFilter;
import io.nop.record_mapping.IRecordMappingManager;
import io.nop.rpc.core.utils.RpcHelper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.function.Supplier;

import static io.nop.gateway.GatewayConfigs.CFG_GATEWAY_MODEL_PATH;

/**
 * Gateway HTTP过滤器
 *
 * <p>作为HTTP请求的入口点，负责：</p>
 * <ul>
 *   <li>加载GatewayModel配置</li>
 *   <li>构建ApiRequest请求对象</li>
 *   <li>调用GatewayHandler处理请求</li>
 *   <li>处理普通响应和流式响应</li>
 * </ul>
 */
public class GatewayHttpFilter implements IHttpServerFilter {

    private static final Logger LOG = LoggerFactory.getLogger(GatewayHttpFilter.class);

    private IRpcServiceInvoker rpcServiceInvoker;
    private IHttpClient httpClient;
    private IRecordMappingManager recordMappingManager;

    private ResourceCacheEntry<GatewayHandler> handlerCache;

    private IAsyncFunctionInvoker executionInvoker;

    @Inject
    public void setRpcServiceInvoker(IRpcServiceInvoker rpcServiceInvoker) {
        this.rpcServiceInvoker = rpcServiceInvoker;
    }

    @Inject
    public void setHttpClient(IHttpClient httpClient) {
        this.httpClient = httpClient;
    }

    @Inject
    public void setRecordMappingManager(IRecordMappingManager recordMappingManager) {
        this.recordMappingManager = recordMappingManager;
    }

    @Inject
    public void setExecutionInvoker(IAsyncFunctionInvoker executionInvoker) {
        this.executionInvoker = executionInvoker;
    }

    @PostConstruct
    public void init() {
        String modelPath = CFG_GATEWAY_MODEL_PATH.get();
        if (!StringHelper.isEmpty(modelPath)) {
            handlerCache = new ResourceCacheEntry<>(modelPath);
        }
    }

    @PreDestroy
    public void destroy() {
        if (handlerCache != null) {
            handlerCache.destroy();
        }
    }

    private final IResourceObjectLoader<GatewayHandler> handlerLoader = path -> {
        GatewayModel model = (GatewayModel) ResourceComponentManager.instance().loadComponentModel(path);
        if (model == null) {
            return null;
        }
        return new GatewayHandler(model, rpcServiceInvoker, httpClient, recordMappingManager, executionInvoker);
    };

    @Override
    public int order() {
        return NORMAL_PRIORITY - 50;
    }

    @Override
    public CompletionStage<Void> filterAsync(IHttpServerContext context, Supplier<CompletionStage<Void>> next) {
        if (handlerCache == null) {
            return next.get();
        }

        GatewayHandler handler;
        try {
            handler = handlerCache.getObject(true, handlerLoader);
            if (handler == null) {
                return next.get();
            }

            // No gateway route configured, skip body read to avoid consuming downstream payload.
            if (handler.getModel().getRoutes().isEmpty()) {
                return next.get();
            }
            // P1-check-gw-49 (plan 2390): path-level route pre-match before ANY body
            // consumption — when no route can match this path, pass through with the
            // body untouched (previously the body was read and strict-JSON-parsed even
            // for requests the gateway would not route).
            if (!handler.hasRouteFor(context.getRequestPath())) {
                return next.get();
            }
            context.resumeRequest();

            return context.getRequestBody().getTextAsync().thenCompose(text -> {
                ApiRequest<?> request = buildRequest(context, text);
                IGatewayContext gatewayCtx = buildGatewayContext(request, context);

                CompletionStage<ApiResponse<?>> future = handler.handle(request, gatewayCtx);
                if (future == null) {
                    return next.get();
                }

                // 2.3-C3-010（plan 2550 裁定 E）：断连注册——CL-025 onClientAbort 钩子收到
                // 客户端断连事件时关闭在途下游调用（best-effort Future 取消；不可观测适配器
                // 为无操作，零破坏）。同时注入 server context 供 InvokeProcessor/AiFailover
                // 的转发前/重试前 isClientAborted() 检查。
                if (gatewayCtx instanceof io.nop.gateway.core.context.GatewayContextImpl) {
                    ((io.nop.gateway.core.context.GatewayContextImpl) gatewayCtx).setHttpServerContext(context);
                }
                context.onClientAbort(() -> {
                    LOG.warn("nop.gateway.client-abort:path={}", context.getRequestPath());
                    if (future instanceof java.util.concurrent.Future<?>) {
                        ((java.util.concurrent.Future<?>) future).cancel(true);
                    }
                });

                return future.thenCompose(ret -> write(context, ret, gatewayCtx));
            }).exceptionally(ex -> {
                // P1-check-gw-49 (plan 2390): async-segment failures (body read, JSON
                // parse, handle/write failures) previously escaped the sync catch above.
                // If the response is already committed (streaming failure mid-flight),
                // only log — a second write would throw on the committed response.
                LOG.error("nop.gateway.process-error:path={}", context.getRequestPath(), ex);
                if (!context.isResponseSent()) {
                    String locale = ContextProvider.currentLocale();
                    ApiResponse<?> res = ErrorMessageManager.instance().buildResponseForException(locale, ex);
                    writeErrorResponse(context, res);
                }
                return null;
            });
        } catch (Exception e) {
            LOG.error("nop.gateway.process-error:path={}", context.getRequestPath(), e);
            String locale = ContextProvider.currentLocale();
            ApiResponse<?> res = ErrorMessageManager.instance().buildResponseForException(locale, e);
            writeErrorResponse(context, res);
            return FutureHelper.success(null);
        }
    }

    protected CompletionStage<Void> write(IHttpServerContext context, ApiResponse<?> response, IGatewayContext gatewayCtx) {
        StreamingResponse streamingResponse = (StreamingResponse) gatewayCtx.getAttribute(StreamingResponse.class.getName());

        if (streamingResponse != null) {
            return writeStreamingResponse(context, streamingResponse, gatewayCtx);
        }
        if (response.isOk()) {
            writeNormalResponse(context, response);
        } else {
            writeErrorResponse(context, response);
        }
        return FutureHelper.success(null);
    }

    protected CompletionStage<Void> writeStreamingResponse(IHttpServerContext context, StreamingResponse streamingResponse) {
        return writeStreamingResponse(context, streamingResponse, null);
    }

    /**
     * 流式错误 fallback 出口挂接（plan 2671 WI3 第三处最小 seam，coordinator 裁定
     * lead 2026-12-24）：响应尚未发出（首字节前）时流式发布器的终态错误交给路由声明的
     * {@code nopGatewayErrorResponseMapper_<routeId>}（{@link IGatewayErrorResponseMapper}
     * SPI，同 {@link GatewayHandler} 错误映射扩展点形态）改写为真实 HTTP status 错误响应；
     * 无 mapper bean / 已发出首字节（status 不可改）/ 映射器返回 null = 现状断流行为，
     * 字节不变（非 AI 路由零回归）。
     */
    public CompletionStage<Void> writeStreamingResponse(IHttpServerContext context,
                                                           StreamingResponse streamingResponse,
                                                           IGatewayContext gatewayCtx) {
        String contentType = streamingResponse.getContentType();
        if (contentType == null) {
            contentType = "text/event-stream";
        }

        final String ct = contentType;
        Flow.Publisher<Object> source = streamingResponse.getPublisher();
        // fallback 出口完成信号：mapper 已改写错误响应（绕过流式写出口）时完成返回 future
        java.util.concurrent.CompletableFuture<Void> fallbackDone =
                new java.util.concurrent.CompletableFuture<>();

        Flow.Publisher<String> stringPublisher = subscriber -> {
            source.subscribe(new Flow.Subscriber<Object>() {
                private Flow.Subscription subscription;

                @Override
                public void onSubscribe(Flow.Subscription subscription) {
                    this.subscription = subscription;
                    streamingResponse.setUpstreamSubscription(subscription);
                    subscriber.onSubscribe(subscription);
                    subscription.request(1);
                }

                @Override
                public void onNext(Object item) {
                    if (item != null) {
                        String data = serializeStreamElement(item, ct);
                        if (data != null) {
                            subscriber.onNext(data);
                            return;
                        }
                    }
                    subscription.request(1);
                }

                @Override
                public void onError(Throwable throwable) {
                    if (tryWriteStreamingFallbackError(context, gatewayCtx, throwable)) {
                        fallbackDone.complete(null);
                        return;
                    }
                    subscriber.onError(throwable);
                }

                @Override
                public void onComplete() {
                    subscriber.onComplete();
                }
            });
        };

        CompletionStage<Void> future = context.sendStreamingResponse(HttpStatus.SC_OK, contentType, stringPublisher);

        // 客户端断连时取消上游推送
        future.whenComplete((res, err) -> {
            streamingResponse.abort();
        });

        // 首字节前 fallback 改写 = 正常完成路径（流式写出口不再收尾）；否则按 sent 终态完成
        return java.util.concurrent.CompletableFuture.anyOf(
                fallbackDone, future.toCompletableFuture()).thenApply(v -> (Void) null);
    }

    /**
     * 首字节前流式失败 → 错误映射扩展点 fallback 出口。缺省（无 mapper bean）返回 false =
     * 现状行为（错误向流式写出口传播，零回归）。
     */
    private boolean tryWriteStreamingFallbackError(IHttpServerContext context, IGatewayContext gatewayCtx,
                                                   Throwable throwable) {
        if (gatewayCtx == null || context.isResponseSent()) {
            return false;
        }
        GatewayRouteModel route = gatewayCtx.getCurrentRoute();
        if (route == null || route.getId() == null) {
            return false;
        }
        Object mapper = BeanContainer.tryGetBean(
                GatewayHandler.ERROR_RESPONSE_MAPPER_BEAN_PREFIX + route.getId());
        if (!(mapper instanceof IGatewayErrorResponseMapper)) {
            return false;
        }
        String locale = ContextProvider.currentLocale();
        ApiResponse<?> defaultResponse =
                ErrorMessageManager.instance().buildResponseForException(locale, throwable);
        ApiResponse<?> mapped = ((IGatewayErrorResponseMapper) mapper)
                .mapErrorResponse(route, throwable, defaultResponse, gatewayCtx);
        if (mapped == null) {
            return false;
        }
        LOG.error("nop.gateway.streaming-fallback-error:routeId={}", route.getId(), throwable);
        if (mapped.isOk() && mapped.getData() != null) {
            // wire 出口形态（unwrapResponse 语义）：裸 data JSON + 真实 HTTP status + 头
            //（Retry-After）——与 GatewayHandler thenApply wrapper=true 出口同构
            if (mapped.getHeaders() != null && !mapped.getHeaders().isEmpty()) {
                writeHeaders(context, mapped.getHeaders());
            }
            context.setResponseContentType(HttpApiConstants.CONTENT_TYPE_JSON);
            context.sendResponse(mapped.getHttpStatus() > 0 ? mapped.getHttpStatus()
                            : HttpStatus.SC_INTERNAL_SERVER_ERROR,
                    JsonTool.serialize(mapped.getData(), false));
            return true;
        }
        writeErrorResponse(context, mapped);
        return true;
    }

    private String serializeStreamElement(Object item, String contentType) {
        if (item == null) {
            return null;
        }

        // 2.3-C9-005（plan 2551 裁定 L）：透传快径半边——String 元素为上游原始 SSE 载荷
        //（快径档免 parse，此处对称免 serialize），线缆字节与上游输出逐字节一致。
        // 带变换路由的元素恒为 Map（parse 后形态），不走本分支。
        if (item instanceof String) {
            String data = (String) item;
            if (contentType.contains("event-stream")) {
                return "data: " + data + "\n\n";
            }
            if (contentType.contains("ndjson")) {
                return data + "\n";
            }
            return data;
        }

        if (contentType.contains("event-stream")) {
            String json = JsonTool.serialize(item, false);
            return "data: " + json + "\n\n";
        } else if (contentType.contains("ndjson")) {
            String json = JsonTool.serialize(item, false);
            return json + "\n";
        } else {
            return JsonTool.serialize(item, false);
        }
    }

    /**
     * 写入普通响应
     */
    protected void writeNormalResponse(IHttpServerContext context, ApiResponse<?> response) {
        int status = response.getHttpStatus();
        if (status == 0) {
            status = HttpStatus.SC_OK;
        }

        boolean wrapper = response.isWrapper();
        String body;
        if (wrapper) {
            body = JsonTool.serialize(response.getData(), false);
        } else {
            body = JsonTool.serialize(response.cloneInstance(false), false);
        }

        if (response.getHeaders() != null && !response.getHeaders().isEmpty()) {
            writeHeaders(context, response.getHeaders());
        }
        context.sendResponse(status, body);
    }

    /**
     * 写入错误响应
     */
    protected void writeErrorResponse(IHttpServerContext context, ApiResponse<?> response) {
        int status = response.getHttpStatus();
        if (status == 0) {
            // 错误响应缺失状态码时兜底必须是 5xx：以 200 返回错误 body 会让客户端
            // （缓存/重试逻辑）把错误当成功
            status = HttpStatus.SC_INTERNAL_SERVER_ERROR;
        }
        boolean wrapper = response.isWrapper();
        String body;
        if (wrapper) {
            body = JsonTool.serialize(response.getMsg(), false);
        } else {
            body = JsonTool.serialize(response.cloneInstance(false), false);
        }
        if (response.getHeaders() != null && !response.getHeaders().isEmpty()) {
            writeHeaders(context, response.getHeaders());
        }
        context.setResponseContentType(HttpApiConstants.CONTENT_TYPE_JSON);
        context.sendResponse(status, body);
    }

    /**
     * 写入响应头
     */
    protected void writeHeaders(IHttpServerContext context, Map<String, Object> headers) {
        for (Map.Entry<String, Object> entry : headers.entrySet()) {
            if (HttpApiConstants.HEADER_CONTENT_LENGTH.equalsIgnoreCase(entry.getKey()))
                continue;

            context.setResponseHeader(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Builds the ApiRequest. P1-check-gw-49 (plan 2390): strict JSON parsing applies
     * only to JSON-declared (or content-type-less) bodies — non-JSON content types
     * (multipart/form submissions) no longer blow up the filter; their body is not
     * forwarded (data=null, see gateway body-forwarding follow-up). Empty bodies
     * yield null data (unchanged behavior). A malformed JSON-declared body still
     * fails fast.
     */
    protected ApiRequest<?> buildRequest(IHttpServerContext context, String requestText) {
        ApiRequest<Object> request = new ApiRequest<>();
        request.setHeaders(context.getRequestHeaders());
        request.setData(parseRequestData(context, requestText));
        RpcHelper.setHttpUrl(request, context.getRequestUrl());
        RpcHelper.setHttpMethod(request, context.getMethod());
        return request;
    }

    /**
     * Content-type split for request body parsing: JSON-declared or unspecified
     * content types go through strict {@code JSON.parse} (fail-fast on malformed
     * bodies); any other declared content type (multipart, form-urlencoded, ...) is
     * not parsed. Empty body text yields null regardless.
     */
    protected Object parseRequestData(IHttpServerContext context, String requestText) {
        if (StringHelper.isEmpty(requestText))
            return null;
        String contentType = context.getRequestStringHeader(HttpApiConstants.HEADER_CONTENT_TYPE);
        if (contentType != null && !contentType.toLowerCase().contains("json"))
            return null;
        return JSON.parse(requestText);
    }

    protected IGatewayContext buildGatewayContext(ApiRequest<?> request, IHttpServerContext context) {
        GatewayContextImpl svcCtx = new GatewayContextImpl();
        svcCtx.setRequest(request);
        svcCtx.setRequestPath(context.getRequestPath());
        svcCtx.setRequestHeaders(request.getHeaders());
        svcCtx.setQueryParams(context.getQueryParams());
        // httpMethod 落点是 CHM，null method 会 NPE（回归覆盖 wi8#1，plan 2306 项 21）；
        // method 缺失时跳过该元数据，不伪造 GET 语义
        String method = context.getMethod();
        if (method != null)
            svcCtx.setHttpMethod(method);
        return svcCtx;
    }
}
