package io.nop.ai.gateway.failover;

import io.nop.http.api.client.IHttpInputFile;
import io.nop.http.api.client.IHttpOutputFile;
import io.nop.http.api.client.IHttpResponse;
import io.nop.http.api.client.HttpRequest;
import io.nop.http.api.client.DownloadOptions;
import io.nop.http.api.client.UploadOptions;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.client.IServerEventResponse;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * WI3 端到端 stub HTTP 客户端（plan 2671）：与 {@code FailoverTestSupport.FakeHttpClient}
 * 同构的队列型 stub，差异点 = {@code getBodyAsBean} 可用（生产 InvokeProcessor 对非
 * 429/5xx 上游响应走 {@code getBodyAsBean(ApiResponse.class)}——基座 fake 该方法抛
 * UnsupportedOperationException，无法钉住 401 响应级 wire 行为）。body 按宽松 JSON 解析
 * （ignoreUnknownProp，与平台默认一致）。
 */
public class Wi3StubHttpClient implements IHttpClient {

    public final List<HttpRequest> requests = new java.util.ArrayList<>();
    final java.util.ArrayDeque<Object> responses = new java.util.ArrayDeque<>();
    final java.util.ArrayDeque<FailoverTestSupport.StreamScenario> streamScenarios = new java.util.ArrayDeque<>();

    public Wi3StubHttpClient queueResponse(int status, String body) {
        responses.add(new Wi3StubHttpResponse(status, body));
        return this;
    }

    public Wi3StubHttpClient queueStream(FailoverTestSupport.StreamScenario scenario) {
        streamScenarios.add(scenario);
        return this;
    }

    @Override
    public CompletionStage<IHttpResponse> fetchAsync(HttpRequest request,
                                                     io.nop.api.core.util.ICancelToken cancelToken) {
        requests.add(request);
        Object next = responses.poll();
        if (next instanceof Throwable) {
            CompletableFuture<IHttpResponse> f = new CompletableFuture<>();
            f.completeExceptionally((Throwable) next);
            return f;
        }
        return CompletableFuture.completedFuture((IHttpResponse) next);
    }

    @Override
    public Flow.Publisher<IServerEventResponse> fetchServerEventFlow(HttpRequest request,
                                                                     io.nop.api.core.util.ICancelToken cancelToken) {
        requests.add(request);
        FailoverTestSupport.StreamScenario scenario = streamScenarios.poll();
        if (scenario == null) {
            scenario = FailoverTestSupport.StreamScenario.success();
        }
        java.util.ArrayDeque<IServerEventResponse> events = new java.util.ArrayDeque<>();
        for (String line : scenario.events) {
            events.add(new FailoverTestSupport.FakeServerEvent(line));
        }
        Throwable error = scenario.error;
        return subscriber -> {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long n) {
                    while (n-- > 0 && !events.isEmpty()) {
                        subscriber.onNext(events.poll());
                    }
                    if (error != null) {
                        subscriber.onError(error);
                    } else {
                        subscriber.onComplete();
                    }
                }

                @Override
                public void cancel() {
                }
            });
        };
    }

    @Override
    public CompletionStage<IHttpResponse> downloadAsync(HttpRequest request, IHttpOutputFile targetFile,
                                                        DownloadOptions options,
                                                        io.nop.api.core.util.ICancelToken cancelToken) {
        throw new UnsupportedOperationException();
    }

    @Override
    public CompletionStage<IHttpResponse> uploadAsync(HttpRequest request, IHttpInputFile inputFile,
                                                      UploadOptions options,
                                                      io.nop.api.core.util.ICancelToken cancelToken) {
        throw new UnsupportedOperationException();
    }

    static final class Wi3StubHttpResponse implements IHttpResponse {
        final int status;
        final String body;

        Wi3StubHttpResponse(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public int getHttpStatus() {
            return status;
        }

        @Override
        public String getContentType() {
            return "application/json";
        }

        @Override
        public String getCharset() {
            return "UTF-8";
        }

        @Override
        public byte[] getBodyAsBytes() {
            return body != null ? body.getBytes() : new byte[0];
        }

        @Override
        public String getBodyAsString() {
            return body;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getBodyAsBean(Class<T> beanClass) {
            // 与生产一致：宽松 JSON → bean（未知属性忽略，如裸 OpenAI body 的 choices/error 字段
            // 映射到 ApiResponse 包络时被忽略）；null/空 body → null
            if (body == null || body.isEmpty()) {
                return null;
            }
            return (T) io.nop.core.lang.json.JsonTool.parseBeanFromText(body, beanClass);
        }

        @Override
        public Object getBody() {
            return body;
        }

        @Override
        public Map<String, String> getHeaders() {
            return new LinkedHashMap<>();
        }
    }
}
