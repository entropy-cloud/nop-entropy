/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.quarkus.web.filter;

import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.FutureHelper;
import io.nop.commons.util.IoHelper;
import io.nop.commons.util.StringHelper;
import io.nop.http.api.server.IAsyncBody;
import io.nop.http.api.server.IHttpServerContext;
import io.nop.http.api.server.IStreamResponseWriter;
import io.nop.quarkus.web.utils.QuarkusExecutorHelper;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.Cookie;
import io.vertx.core.http.CookieSameSite;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.core.http.impl.CookieImpl;
import io.vertx.core.net.HostAndPort;
import io.vertx.ext.web.RoutingContext;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpCookie;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

public class VertxHttpServerContext implements IHttpServerContext {
    private final RoutingContext routingContext;

    private boolean responseSent;

    private IContext context;

    private String characterEncoding;


    /** R2.3（plan 2717）：handler 消费 body 后的文本快照（finish 阶段 recorder 非阻塞读取）。 */
    private volatile String bodyTextSnapshot;

    public VertxHttpServerContext(RoutingContext routingContext) {
        this.routingContext = routingContext;
        // 订阅 body 完成（多订阅安全）：缓存文本供 getBodyTextSnapshot 使用
        try {
            routingContext.request().body().onSuccess(v ->
                    this.bodyTextSnapshot = v.toString(StringHelper.CHARSET_UTF8));
        } catch (Throwable e) {
            // 订阅失败不影响业务（快照缺失由读方降级）
        }
        this.context = ContextProvider.currentContext();
    }

    @Override
    public String getHost() {
        // Vert.x 5: authority() is null when the request carries no Host
        // header (HTTP/1.0 clients); the host is then unknown, not a failure
        HostAndPort authority = routingContext.request().authority();
        return authority == null ? null : authority.host();
    }

    @Override
    public String getRequestPath() {
        return routingContext.normalizedPath();
    }

    @Override
    public String getMethod() {
        return routingContext.request().method().name();
    }

    @Override
    public String getRemoteAddr() {
        return routingContext.request().remoteAddress().hostAddress();
    }

    @Override
    public int getRemotePort() {
        return routingContext.request().remoteAddress().port();
    }

    @Override
    public String getRequestUrl() {
        String uri = routingContext.request().absoluteURI();
        return uri;
    }

    @Override
    public String getQueryParam(String name) {
        List<String> list = routingContext.queryParam(name);
        return list.isEmpty() ? null : list.get(0);
    }

    @Override
    public Map<String, String> getQueryParams() {
        Map<String, String> ret = new LinkedHashMap<>();
        routingContext.queryParams().forEach((name, value) -> {
            ret.put(name, value);
        });
        return ret;
    }

    @Override
    public Map<String, Object> getRequestHeaders() {
        MultiMap map = routingContext.request().headers();
        Map<String, Object> ret = new TreeMap<>();
        for (Map.Entry<String, String> entry : map) {
            String normalized = entry.getKey().toLowerCase(Locale.ENGLISH);
            ret.putIfAbsent(normalized, entry.getValue());
        }
        return ret;
    }

    @Override
    public Object getRequestHeader(String headerName) {
        return routingContext.request().getHeader(headerName);
    }

    @Override
    public String getCookie(String name) {
        Cookie cookie = routingContext.request().getCookie(name);
        if (cookie == null)
            return null;
        return cookie.getValue();
    }

    @Override
    public void resumeRequest() {
        routingContext.request().resume();
    }

    /**
     * CL-025（plan 2550 裁定 E）：Vert.x 传输层断连观测——响应底层连接已关闭（客户端
     * 断开/超时）即视为 aborted（Vert.x 5：`HttpServerResponse.closed()`）。
     */
    @Override
    public boolean isClientAborted() {
        return routingContext.request().response().closed();
    }

    /**
     * CL-025：注册断连回调——挂接到 Vert.x 响应 close 事件（客户端断开即触发）。
     */
    @Override
    public void onClientAbort(Runnable task) {
        routingContext.response().closeHandler(v -> task.run());
    }

    @Override
    public void addCookie(String sameSite, HttpCookie httpCookie) {
        CookieImpl cookie = new CookieImpl(httpCookie.getName(), httpCookie.getValue());
        cookie.setDomain(httpCookie.getDomain());
        cookie.setHttpOnly(httpCookie.isHttpOnly());
        cookie.setPath(httpCookie.getPath());
        cookie.setSecure(httpCookie.getSecure());
        if (CookieSameSite.LAX.toString().equals(sameSite)) {
            cookie.setSameSite(CookieSameSite.LAX);
        } else if (CookieSameSite.NONE.toString().equals(sameSite)) {
            cookie.setSameSite(CookieSameSite.NONE);
        } else if (CookieSameSite.STRICT.toString().equals(sameSite)) {
            cookie.setSameSite(CookieSameSite.STRICT);
        }
        routingContext.response().addCookie(cookie);
    }

    @Override
    public void removeCookie(String name) {
        routingContext.response().removeCookie(name);
    }

    @Override
    public void removeCookie(String name, String domain, String path) {
        routingContext.response().removeCookie(name, domain, path);
    }

    @Override
    public void setResponseHeader(String headerName, Object value) {
        if (value == null) {
            routingContext.response().headers().remove(headerName);
        } else {
            routingContext.response().headers().set(headerName, String.valueOf(value));
        }
    }

    @Override
    public void sendRedirect(String url) {
        responseSent = true;
        routingContext.redirect(url);
    }

    @Override
    public void sendResponse(int httpStatus, String body) {
        responseSent = true;
        routingContext.response().setStatusCode(httpStatus);
        routingContext.response().send(body);
    }

    @Override
    public void sendResponse(int httpStatus, InputStream body) {
        responseSent = true;

        HttpServerResponse resp = routingContext.response();
        resp.setStatusCode(httpStatus);

        resp.setChunked(true);
        try {
            IoHelper.copy(body, new ResponseOutputStream(resp));
            resp.end();
        } catch (Exception e) {
            throw NopException.adapt(e);
        }
    }

    @Override
    public CompletionStage<Void> sendStreamingResponse(int httpStatus, String contentType,
                                                       Flow.Publisher<String> publisher) {
        responseSent = true;
        CompletableFuture<Void> future = new CompletableFuture<>();

        HttpServerResponse resp = routingContext.response();
        resp.setStatusCode(httpStatus);
        resp.setChunked(true);
        if (contentType != null) {
            resp.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
        }
        resp.putHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        resp.putHeader(HttpHeaders.CONNECTION, "keep-alive");

        AtomicBoolean completed = new AtomicBoolean(false);

        publisher.subscribe(new Flow.Subscriber<String>() {
            private Flow.Subscription subscription;

            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                this.subscription = subscription;
                subscription.request(1);
            }

            @Override
            public void onNext(String item) {
                if (item != null && !completed.get()) {
                    // Vert.x 5:write 回调重载移除,改 Future API(plan 2431 WI5)
                    resp.write(item)
                            .onSuccess(v -> subscription.request(1))
                            .onFailure(t -> {
                                subscription.cancel();
                                completeWithError(t);
                            });
                } else {
                    subscription.request(1);
                }
            }

            @Override
            public void onError(Throwable throwable) {
                completeWithError(throwable);
            }

            @Override
            public void onComplete() {
                if (completed.compareAndSet(false, true)) {
                    resp.end()
                            .onSuccess(v -> future.complete(null))
                            .onFailure(future::completeExceptionally);
                }
            }

            private void completeWithError(Throwable error) {
                if (completed.compareAndSet(false, true)) {
                    resp.reset();
                    future.completeExceptionally(error);
                }
            }
        });

        return future;
    }

    @Override
    public CompletionStage<Void> sendStreamingResponse(int httpStatus, String contentType,
                                                       Function<IStreamResponseWriter, CompletionStage<Void>> writerFn) {
        responseSent = true;
        CompletableFuture<Void> future = new CompletableFuture<>();

        HttpServerResponse resp = routingContext.response();
        resp.setStatusCode(httpStatus);
        resp.setChunked(true);
        if (contentType != null) {
            resp.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
        }
        resp.putHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        resp.putHeader(HttpHeaders.CONNECTION, "keep-alive");

        AtomicBoolean completed = new AtomicBoolean(false);

        IStreamResponseWriter writer = new IStreamResponseWriter() {
            @Override
            public CompletionStage<Void> write(String chunk) {
                CompletableFuture<Void> writeFuture = new CompletableFuture<>();
                // Vert.x 5:write 回调重载移除,改 Future API(plan 2431 WI5)
                resp.write(chunk)
                        .onSuccess(v -> writeFuture.complete(null))
                        .onFailure(writeFuture::completeExceptionally);
                return writeFuture;
            }

            @Override
            public CompletionStage<Void> complete() {
                if (completed.compareAndSet(false, true)) {
                    CompletableFuture<Void> endFuture = new CompletableFuture<>();
                    // Vert.x 5:end 回调重载移除,改 Future API(plan 2431 WI5)
                    resp.end()
                            .onSuccess(v -> {
                                endFuture.complete(null);
                                future.complete(null);
                            })
                            .onFailure(t -> {
                                endFuture.completeExceptionally(t);
                                future.completeExceptionally(t);
                            });
                    return endFuture;
                }
                return FutureHelper.success(null);
            }

            @Override
            public CompletionStage<Void> fail(Throwable error) {
                if (completed.compareAndSet(false, true)) {
                    resp.reset();
                    future.completeExceptionally(error);
                }
                return FutureHelper.success(null);
            }
        };

        try {
            CompletionStage<Void> result = writerFn.apply(writer);
            if (result != null) {
                result.whenComplete((v, err) -> {
                    if (err != null) {
                        writer.fail(err);
                    } else {
                        writer.complete();
                    }
                });
            }
        } catch (Exception e) {
            writer.fail(e);
        }

        return future;
    }

    @Override
    public boolean isResponseSent() {
        return responseSent;
    }

    @Override
    public String getAcceptableContentType() {
        return routingContext.getAcceptableContentType();
    }

    @Override
    public String getResponseContentType() {
        return routingContext.response().headers().get(HttpHeaders.CONTENT_TYPE);
    }

    @Override
    public void setResponseContentType(String contentType) {
        if (characterEncoding != null && !contentType.contains("charset="))
            contentType += ";charset=" + characterEncoding;
        routingContext.response().headers().set(HttpHeaders.CONTENT_TYPE, contentType);
    }

    @Override
    public void setResponseCharacterEncoding(String encoding) {
        this.characterEncoding = encoding;
        String contentType = getResponseContentType();
        if (contentType != null) {
            setResponseContentType(contentType);
        }
    }

    public CompletionStage<Void> proceedAsync() {
        CompletableFuture<Void> future = new CompletableFuture<>();
        routingContext.addBodyEndHandler(ret -> {
            future.complete(null);
        });
        routingContext.addEndHandler(ret -> {
            if (ret.failed()) {
                future.completeExceptionally(ret.cause());
            } else {
                future.complete(null);
            }
        });

        routingContext.next();
        return future;
    }

    @Override
    public java.util.concurrent.CompletionStage<String> getBodyTextSnapshot() {
        // R2.3（plan 2717）：构造期已订阅 body 完成——快照在 handler 消费后即已完成，
        // finish 阶段 recorder 非阻塞读取不会阻塞 IO 线程。
        java.util.concurrent.CompletableFuture<String> future = new java.util.concurrent.CompletableFuture<>();
        String snapshot = bodyTextSnapshot;
        if (snapshot != null)
            future.complete(snapshot);
        else
            future.complete("");
        return future;
    }

    @Override
    public IAsyncBody getRequestBody() {
        return new IAsyncBody() {
            @Override
            public CompletionStage<String> getTextAsync() {
                CompletableFuture<String> future = new CompletableFuture<>();
                routingContext.request().body().onSuccess(v -> {
                            future.complete(v.toString(StringHelper.CHARSET_UTF8));
                        })
                        .onFailure(e -> {
                            future.completeExceptionally(e);
                        });
                return future;
            }
        };
    }

    @Override
    public CompletionStage<Object> executeBlocking(Callable<?> task) {
        return QuarkusExecutorHelper.executeBlocking(task);
    }

    @Override
    public IContext getContext() {
        return context;
    }

    @Override
    public void setContext(IContext context) {
        this.context = context;
    }

    static class ResponseOutputStream extends OutputStream {
        final HttpServerResponse resp;

        ResponseOutputStream(HttpServerResponse resp) {
            this.resp = resp;
        }

        @Override
        public void write(int b) throws IOException {}

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            Buffer buf = Buffer.buffer().appendBytes(b, off, len);
            resp.write(buf);
        }
    }
}
