package io.nop.ai.gateway.auth;

import io.nop.api.core.util.ICancelToken;
import io.nop.http.api.client.DownloadOptions;
import io.nop.http.api.client.HttpRequest;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.client.IHttpInputFile;
import io.nop.http.api.client.IHttpOutputFile;
import io.nop.http.api.client.IHttpResponse;
import io.nop.http.api.client.UploadOptions;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Test-only stub（同 nop-ai-core deepwiki StubHttpClient 先例）：gateway-defaults.beans.xml
 * 的 AiFailoverGatewayInterceptor 按 by-type autowire IHttpClient，测试容器无
 * nopHttpClient 时装配失败。本 stub 满足 by-type 装配，真实 HTTP 调用视为失败。
 */
public class TestStubHttpClient implements IHttpClient {

    private static UnsupportedOperationException notExpected(String op) {
        return new UnsupportedOperationException(
                "TestStubHttpClient: HTTP " + op + " is not expected in token resolver wiring tests");
    }

    @Override
    public CompletionStage<IHttpResponse> fetchAsync(HttpRequest request, ICancelToken cancelTokens) {
        CompletableFuture<IHttpResponse> future = new CompletableFuture<>();
        future.completeExceptionally(notExpected("fetchAsync(" + request.getUrl() + ")"));
        return future;
    }

    @Override
    public CompletionStage<IHttpResponse> downloadAsync(HttpRequest request, IHttpOutputFile targetFile,
                                                        DownloadOptions options, ICancelToken cancelToken) {
        CompletableFuture<IHttpResponse> future = new CompletableFuture<>();
        future.completeExceptionally(notExpected("downloadAsync(" + request.getUrl() + ")"));
        return future;
    }

    @Override
    public CompletionStage<IHttpResponse> uploadAsync(HttpRequest request, IHttpInputFile inputFile,
                                                      UploadOptions options, ICancelToken cancelToken) {
        CompletableFuture<IHttpResponse> future = new CompletableFuture<>();
        future.completeExceptionally(notExpected("uploadAsync(" + request.getUrl() + ")"));
        return future;
    }
}
