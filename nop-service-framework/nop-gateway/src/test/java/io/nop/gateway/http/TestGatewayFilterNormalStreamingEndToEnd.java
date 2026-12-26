package io.nop.gateway.http;

import io.nop.api.core.beans.ApiRequest;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.eval.IEvalAction;
import io.nop.gateway.core.context.GatewayContextImpl;
import io.nop.gateway.core.executor.MappingProcessor;
import io.nop.gateway.core.executor.StreamingProcessor;
import io.nop.gateway.core.interceptor.IGatewayInvocation;
import io.nop.gateway.core.streaming.StreamingResponse;
import io.nop.gateway.model.GatewayInvokeModel;
import io.nop.gateway.model.GatewayRouteModel;
import io.nop.gateway.model.GatewayStreamingModel;
import io.nop.http.api.client.HttpRequest;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.client.IHttpResponse;
import io.nop.http.api.client.IServerEventResponse;
import io.nop.http.api.server.IHttpServerContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.HttpCookie;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1 回归钉子（plan 2672 WI4 E-3 live blocker）：「正常流式 + 无错误」端到端——
 * 真实 servlet 语义（下游 request(1) 逐 chunk 反压）下，客户端必须收到全部 chunk
 * 且连接正常终止（完成 future 必须触发）。
 *
 * <p>复现形态 = nop-spring-gateway E-3 部署：streaming bufferEnabled=true（首段缓冲 +
 * demand 授信门控）× ServletHttpServerContext 逐 chunk request(1)。12-24 seam 引入后
 * live 出现「网关内部流完成但客户端零字节 + servlet filter 永久 park 在 syncGet」；
 * 既有测试 mock 以 {@code request(Long.MAX_VALUE)} 预取，覆盖不到该形态。
 */
public class TestGatewayFilterNormalStreamingEndToEnd {

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    // ======================= 上游：demand 协议正确 SSE publisher =======================

    /** 每次上游 request 授信发放 n 个元素的脚本化 publisher（模拟 llama-server SSE 推流）。 */
    private static final class ScriptedSsePublisher implements Flow.Publisher<IServerEventResponse> {
        private final List<String> items;
        private Flow.Subscriber<? super IServerEventResponse> subscriber;
        private int sent;
        private long credit;
        private boolean completed;
        private volatile boolean cancelled;

        ScriptedSsePublisher(List<String> items) {
            this.items = items;
        }

        @Override
        public void subscribe(Flow.Subscriber<? super IServerEventResponse> s) {
            this.subscriber = s;
            s.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long n) {
                    if (cancelled || completed) {
                        return;
                    }
                    credit += n;
                    drain();
                }

                @Override
                public void cancel() {
                    cancelled = true;
                }
            });
        }

        private void drain() {
            while (credit > 0 && sent < items.size() && !cancelled) {
                credit--;
                subscriber.onNext(new FakeServerEvent(items.get(sent++)));
            }
            if (credit > 0 && sent >= items.size() && !cancelled) {
                completed = true;
                subscriber.onComplete();
            }
        }
    }

    private static final class FakeServerEvent implements IServerEventResponse {
        private final String text;

        FakeServerEvent(String text) {
            this.text = text;
        }

        @Override public int getHttpStatus() { return 200; }
        @Override public String getId() { return null; }
        @Override public String getEvent() { return "message"; }
        @Override public String getData() { return "\"" + text + "\""; }
        @Override public Map<String, String> getHeaders() { return new LinkedHashMap<>(); }
    }

    private static final class FakeHttpClient implements IHttpClient {
        ScriptedSsePublisher publisher;

        @Override
        public CompletionStage<IHttpResponse> fetchAsync(HttpRequest request, io.nop.api.core.util.ICancelToken cancelToken) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<IServerEventResponse> fetchServerEventFlow(HttpRequest request, io.nop.api.core.util.ICancelToken cancelToken) {
            return publisher;
        }

        @Override
        public CompletionStage<IHttpResponse> downloadAsync(HttpRequest request, io.nop.http.api.client.IHttpOutputFile targetFile,
                                                            io.nop.http.api.client.DownloadOptions options, io.nop.api.core.util.ICancelToken cancelToken) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<IHttpResponse> uploadAsync(HttpRequest request, io.nop.http.api.client.IHttpInputFile inputFile,
                                                          io.nop.http.api.client.UploadOptions options, io.nop.api.core.util.ICancelToken cancelToken) {
            throw new UnsupportedOperationException();
        }
    }

    // ======================= 下游：servlet 忠实 mock（逐 chunk request(1) 反压） =======================

    /**
     * 与 {@code ServletHttpServerContext.sendStreamingResponse(publisher)} 语义一致的 mock：
     * onSubscribe 时 request(1)，每次 onNext 写出 chunk 后再 request(1)；onComplete 时
     * flush + 完成 future。区别于既有测试 mock 的 request(Long.MAX_VALUE) 预取。
     */
    private static final class ServletFaithfulStreamContext implements IHttpServerContext {
        final StringBuilder written = new StringBuilder();
        final List<String> chunks = new ArrayList<>();
        volatile Throwable publisherError;
        volatile boolean publisherCompleted;
        private final CompletableFuture<Void> streamDone = new CompletableFuture<>();

        @Override public String getHost() { return "localhost"; }
        @Override public String getRemoteAddr() { return "127.0.0.1"; }
        @Override public int getRemotePort() { return 12345; }
        @Override public String getRequestPath() { return "/v1/chat/completions"; }
        @Override public String getRequestUrl() { return "http://localhost/v1/chat/completions"; }
        @Override public String getQueryParam(String name) { return null; }
        @Override public Map<String, String> getQueryParams() { return Map.of(); }
        @Override public Map<String, Object> getRequestHeaders() { return Map.of(); }
        @Override public Object getRequestHeader(String headerName) { return null; }
        @Override public String getCookie(String name) { return null; }
        @Override public void addCookie(String sameSite, HttpCookie cookie) { }
        @Override public void removeCookie(String name) { }
        @Override public void removeCookie(String name, String domain, String path) { }
        @Override public void setResponseHeader(String headerName, Object value) { }
        @Override public void sendRedirect(String url) { }
        @Override public void sendResponse(int httpStatus, String body) { }
        @Override public void sendResponse(int httpStatus, InputStream body) { }
        @Override public boolean isResponseSent() { return publisherCompleted || publisherError != null; }
        @Override public String getAcceptableContentType() { return null; }
        @Override public String getResponseContentType() { return null; }
        @Override public void setResponseContentType(String contentType) { }
        @Override public void setResponseCharacterEncoding(String encoding) { }
        @Override public io.nop.http.api.server.IAsyncBody getRequestBody() { return null; }
        @Override public CompletionStage<Object> executeBlocking(java.util.concurrent.Callable<?> task) { return null; }
        @Override public io.nop.api.core.context.IContext getContext() { return null; }
        @Override public void setContext(io.nop.api.core.context.IContext context) { }

        @Override
        public CompletionStage<Void> sendStreamingResponse(int httpStatus, String contentType,
                                                           Flow.Publisher<String> publisher) {
            publisher.subscribe(new Flow.Subscriber<String>() {
                Flow.Subscription subscription;

                @Override
                public void onSubscribe(Flow.Subscription s) {
                    this.subscription = s;
                    s.request(1);
                }

                @Override
                public void onNext(String item) {
                    chunks.add(item);
                    written.append(item);
                    subscription.request(1);
                }

                @Override
                public void onError(Throwable t) {
                    publisherError = t;
                    streamDone.complete(null);
                }

                @Override
                public void onComplete() {
                    publisherCompleted = true;
                    streamDone.complete(null);
                }
            });
            return streamDone;
        }
    }

    // ======================= harness =======================

    private static GatewayStreamingModel streamingModel(Boolean bufferEnabled, Integer bufferSize, Long bufferTimeMs) {
        GatewayStreamingModel model = new GatewayStreamingModel();
        model.setContentType("text/event-stream");
        model.setBufferEnabled(bufferEnabled);
        model.setBufferSize(bufferSize);
        model.setBufferTimeMs(bufferTimeMs);
        return model;
    }

    private static GatewayRouteModel route(GatewayStreamingModel streaming) {
        GatewayInvokeModel invoke = new GatewayInvokeModel();
        invoke.setUrl((IEvalAction) ctx -> "https://gw-test.example.com/v1/chat/completions");
        GatewayRouteModel routeModel = new GatewayRouteModel();
        routeModel.setId("openai-chat-stream");
        routeModel.setInvoke(invoke);
        routeModel.setStreaming(streaming);
        return routeModel;
    }

    private static IGatewayInvocation identityInvocation() {
        return new IGatewayInvocation() {
            @Override public ApiRequest<?> proceedOnRequest(ApiRequest<?> request, io.nop.gateway.core.context.IGatewayContext svcCtx) { return request; }
            @Override public CompletionStage<io.nop.api.core.beans.ApiResponse<?>> proceedInvoke(ApiRequest<?> request, io.nop.gateway.core.context.IGatewayContext svcCtx) { return null; }
            @Override public io.nop.api.core.beans.ApiResponse<?> proceedOnResponse(io.nop.api.core.beans.ApiResponse<?> response, io.nop.gateway.core.context.IGatewayContext svcCtx) { return response; }
            @Override public io.nop.api.core.beans.ApiResponse<?> proceedOnError(Throwable exception, io.nop.gateway.core.context.IGatewayContext svcCtx) { return null; }
            @Override public void proceedOnStreamStart(ApiRequest<?> request, io.nop.gateway.core.context.IGatewayContext svcCtx) { }
            @Override public Object proceedOnStreamElement(Object element, io.nop.gateway.core.context.IGatewayContext svcCtx) { return element; }
            @Override public Object proceedOnStreamError(Throwable exception, io.nop.gateway.core.context.IGatewayContext svcCtx) { return null; }
            @Override public void proceedOnStreamComplete(io.nop.gateway.core.context.IGatewayContext svcCtx) { }
        };
    }

    private static ApiRequest<Object> request() {
        ApiRequest<Object> request = new ApiRequest<>();
        request.setData(Map.of("model", "test-model", "stream", true));
        return request;
    }

    // ======================= D1 回归钉子 =======================

    /**
     * 正常流式 + 无错误 + E-3 部署形态（bufferEnabled=true, bufferSize=10, bufferTimeMs=1000,
     * 下游逐 chunk request(1)）：客户端必须收到全部 chunk（含 [DONE] 尾事件）且完成 future
     * 必须触发（servlet filter 不 park）。
     */
    @Test
    void normalStreamingDeliversAllChunksAndTerminatesUnderServletBackpressure() throws Exception {
        List<String> items = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            items.add("chunk-" + i);
        }
        items.add("[DONE]");

        FakeHttpClient fake = new FakeHttpClient();
        fake.publisher = new ScriptedSsePublisher(items);

        GatewayContextImpl gatewayCtx = new GatewayContextImpl();
        ApiRequest<Object> request = request();
        gatewayCtx.setRequest(request);
        gatewayCtx.setHttpMethod("POST");

        StreamingProcessor processor = new StreamingProcessor(fake, new MappingProcessor(null));
        processor.executeStreaming(route(streamingModel(true, 10, 1000L)), request, gatewayCtx, identityInvocation());

        StreamingResponse streaming = (StreamingResponse) gatewayCtx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streaming, "streaming response must be attached to gateway context");

        ServletFaithfulStreamContext httpCtx = new ServletFaithfulStreamContext();
        new GatewayHttpFilter()
                .writeStreamingResponse(httpCtx, streaming, gatewayCtx)
                .toCompletableFuture().get(20, TimeUnit.SECONDS);

        assertTrue(httpCtx.publisherCompleted, "connection must terminate normally (filter completion callback must fire); error="
                + httpCtx.publisherError + " chunks=" + httpCtx.chunks.size() + " tail=" + httpCtx.written);
        assertNull(httpCtx.publisherError, "normal streaming must not error; chunks=" + httpCtx.chunks.size()
                + " tail=" + httpCtx.written);

        // 客户端必须收到全部 chunk（D1 症状 = 零字节）
        assertEquals(items.size(), httpCtx.chunks.size(),
                "client must receive all upstream chunks, got " + httpCtx.chunks.size()
                        + " of " + items.size() + "; tail=" + httpCtx.written);
        assertTrue(httpCtx.written.toString().endsWith("data: [DONE]\n\n"),
                "SSE stream must end with [DONE] event, tail=" + httpCtx.written);
    }

    /**
     * D1 live 同形（E-3 C7）：流在窗口期内完成（元素数 &lt; bufferSize，未越窗）——
     * 缓冲的尾部元素必须全部交付且连接正常终止。12-24 回归现场 = llama-server 短应答
     * （~3 chunk / ~290ms &lt; bufferTimeMs=1000）。
     */
    @Test
    void smallStreamCompletingInsideWindowDeliversAllChunksAndTerminates() throws Exception {
        List<String> items = List.of("chunk-1", "chunk-2", "chunk-3", "[DONE]");
        FakeHttpClient fake = new FakeHttpClient();
        fake.publisher = new ScriptedSsePublisher(items);

        GatewayContextImpl gatewayCtx = new GatewayContextImpl();
        ApiRequest<Object> request = request();
        gatewayCtx.setRequest(request);
        gatewayCtx.setHttpMethod("POST");

        StreamingProcessor processor = new StreamingProcessor(fake, new MappingProcessor(null));
        processor.executeStreaming(route(streamingModel(true, 10, 1000L)), request, gatewayCtx, identityInvocation());

        StreamingResponse streaming = (StreamingResponse) gatewayCtx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streaming);

        ServletFaithfulStreamContext httpCtx = new ServletFaithfulStreamContext();
        new GatewayHttpFilter()
                .writeStreamingResponse(httpCtx, streaming, gatewayCtx)
                .toCompletableFuture().get(20, TimeUnit.SECONDS);

        assertTrue(httpCtx.publisherCompleted, "connection must terminate normally; error="
                + httpCtx.publisherError + " chunks=" + httpCtx.chunks.size() + " tail=" + httpCtx.written);
        assertEquals(items.size(), httpCtx.chunks.size(),
                "client must receive all upstream chunks, got " + httpCtx.chunks.size()
                        + " of " + items.size() + "; tail=" + httpCtx.written);
    }

    /** 直通档（bufferEnabled=false）同一反压形态零回归。 */
    @Test
    void passthroughStreamingDeliversAllChunksAndTerminatesUnderServletBackpressure() throws Exception {
        List<String> items = List.of("a1", "a2", "a3", "[DONE]");
        FakeHttpClient fake = new FakeHttpClient();
        fake.publisher = new ScriptedSsePublisher(items);

        GatewayContextImpl gatewayCtx = new GatewayContextImpl();
        ApiRequest<Object> request = request();
        gatewayCtx.setRequest(request);
        gatewayCtx.setHttpMethod("POST");

        StreamingProcessor processor = new StreamingProcessor(fake, new MappingProcessor(null));
        processor.executeStreaming(route(streamingModel(false, 10, 1000L)), request, gatewayCtx, identityInvocation());

        StreamingResponse streaming = (StreamingResponse) gatewayCtx.getAttribute(StreamingResponse.class.getName());
        assertNotNull(streaming);

        ServletFaithfulStreamContext httpCtx = new ServletFaithfulStreamContext();
        new GatewayHttpFilter()
                .writeStreamingResponse(httpCtx, streaming, gatewayCtx)
                .toCompletableFuture().get(20, TimeUnit.SECONDS);

        assertTrue(httpCtx.publisherCompleted, "connection must terminate normally");
        assertEquals(items.size(), httpCtx.chunks.size(),
                "client must receive all upstream chunks, got " + httpCtx.chunks.size());
    }
}
