/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.IContext;
import io.nop.http.api.server.IAsyncBody;
import io.nop.http.api.server.IHttpServerContext;
import io.nop.http.api.server.IStreamResponseWriter;

import java.io.InputStream;
import java.net.HttpCookie;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * 录制采集器测试公共桩：IHttpServerContext 内存实现（不启动 HTTP 服务）。
 */
public class FakeHttpContext implements IHttpServerContext {
    public Map<String, Object> headers = new HashMap<>();
    public final Map<String, Object> responseHeaders = new LinkedHashMap<>();
    public String requestPath = "/r/Query__getUser";
    public IContext context;

    @Override
    public String getHost() {
        return "localhost";
    }

    @Override
    public String getRemoteAddr() {
        return "127.0.0.1";
    }

    @Override
    public int getRemotePort() {
        return 12345;
    }

    @Override
    public String getRequestPath() {
        return requestPath;
    }

    @Override
    public String getMethod() {
        return "POST";
    }

    @Override
    public String getRequestUrl() {
        return requestPath;
    }

    @Override
    public String getQueryParam(String name) {
        return null;
    }

    @Override
    public Map<String, String> getQueryParams() {
        return Map.of();
    }

    @Override
    public Map<String, Object> getRequestHeaders() {
        return headers;
    }

    @Override
    public Object getRequestHeader(String headerName) {
        return headers.get(headerName);
    }

    @Override
    public String getCookie(String name) {
        return null;
    }

    @Override
    public void addCookie(String sameSite, HttpCookie cookie) {
    }

    @Override
    public void removeCookie(String name) {
    }

    @Override
    public void removeCookie(String name, String domain, String path) {
    }

    @Override
    public void setResponseHeader(String headerName, Object value) {
        responseHeaders.put(headerName, value);
    }

    @Override
    public void sendRedirect(String url) {
    }

    @Override
    public void sendResponse(int httpStatus, String body) {
    }

    @Override
    public void sendResponse(int httpStatus, InputStream body) {
    }

    @Override
    public boolean isResponseSent() {
        return false;
    }

    @Override
    public String getAcceptableContentType() {
        return null;
    }

    @Override
    public String getResponseContentType() {
        return null;
    }

    @Override
    public void setResponseContentType(String contentType) {
    }

    @Override
    public void setResponseCharacterEncoding(String encoding) {
    }

    /** FT2.2（plan 2604）：非 null 时模拟可缓冲体（返回该文本）；null 时模拟一次性流容器。 */
    public String requestBodyText;

    @Override
    public IAsyncBody getRequestBody() {
        if (requestBodyText == null)
            throw new UnsupportedOperationException();
        return new IAsyncBody() {
            @Override
            public CompletionStage<String> getTextAsync() {
                return CompletableFuture.completedFuture(requestBodyText);
            }
        };
    }

    @Override
    public CompletionStage<Object> executeBlocking(Callable<?> task) {
        throw new UnsupportedOperationException();
    }

    @Override
    public IContext getContext() {
        return context;
    }

    @Override
    public void setContext(IContext context) {
        this.context = context;
    }

    @Override
    public CompletionStage<Void> sendStreamingResponse(int httpStatus, String contentType,
                                                       Function<IStreamResponseWriter, CompletionStage<Void>> writerFn) {
        throw new UnsupportedOperationException();
    }
}
