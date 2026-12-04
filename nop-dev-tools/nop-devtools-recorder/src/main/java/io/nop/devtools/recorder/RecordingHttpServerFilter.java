/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.IContext;
import io.nop.api.core.util.IOrdered;
import io.nop.http.api.server.IHttpServerContext;
import io.nop.http.api.server.IHttpServerFilter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_NOP_ID;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_RECORDING_SESSION;
import static io.nop.devtools.recorder.RecordingConstants.META_ALLOW_CROSS_USER;
import static io.nop.devtools.recorder.RecordingConstants.SENSITIVE_HEADERS;
import static io.nop.devtools.recorder.RecordingState.ACTIVE;
import static io.nop.devtools.recorder.RecordingState.DRAINING;

/**
 * 录制入口过滤器（plan 2598 Phase 3）。
 *
 * <p>职责：会话活跃零开销短路（{@code activeSessionCount == 0} 直接放行）；
 * 防伪造——请求头 {@code nop-record-session} 声称的会话必须存在于
 * {@link RecordingSessionManager} 且 ownerUserId 归属匹配（无
 * {@code devtools:record:cross-user} 时只录自己的会话），否则静默忽略；
 * 将 {@link RecordingContext} 写入 {@link IContext} 属性槽
 * {@link RecordingConstants#ATTR_RECORDING_CONTEXT}；{@code next.get()} 前回写
 * 入口序 {@code nop-id} 响应头并脱敏请求头归档。
 */
public class RecordingHttpServerFilter implements IHttpServerFilter {
    private final RecordingSessionManager sessionManager;

    public RecordingHttpServerFilter(RecordingSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    @Override
    public int order() {
        // sys 段，紧跟 AuthHttpServerFilter(900) 之后：IOrdered.NORMAL_PRIORITY - 50
        return IOrdered.NORMAL_PRIORITY - 50;
    }

    @Override
    public CompletionStage<Void> filterAsync(IHttpServerContext httpContext, Supplier<CompletionStage<Void>> next) {
        if (sessionManager == null || sessionManager.activeSessionCount() == 0)
            return next.get();

        IContext ctx = httpContext.getContext();
        LiveRecordingSession session = resolveSession(ctx, httpContext);
        if (session == null)
            return next.get();

        RecordingContext recording = new RecordingContext(session,
                resolveHeader(httpContext, RecordingConstants.HEADER_INTERACTION_ID),
                resolveHeader(httpContext, io.nop.api.core.ApiConstants.HEADER_ID));
        Object previous = ctx.getAttribute(ATTR_RECORDING_CONTEXT);
        ctx.setAttribute(ATTR_RECORDING_CONTEXT, recording);
        // plan 2598 Phase 1：同时附着缓存守卫，供 CacheActionDecorator 经属性槽观测
        RecordingCacheGuard.attach(ctx);
        session.enterRequest();

        long entrySeq = 0;
        try {
            entrySeq = session.nextServerSeq();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "http-request-start");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("serverSeq", entrySeq);
            entry.put("path", httpContext.getRequestPath());
            entry.put("method", httpContext.getMethod());
            entry.put("headers", maskHeaders(httpContext.getRequestHeaders()));
            if (recording.interactionId() != null)
                entry.put("interactionId", recording.interactionId());
            if (recording.requestId() != null)
                entry.put("requestId", recording.requestId());
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }

        try {
            if (entrySeq > 0)
                httpContext.setResponseHeader(HEADER_NOP_ID, String.valueOf(entrySeq));
        } catch (Throwable e) {
            // 防御性隔离
        }

        try {
            CompletionStage<Void> ret = next.get();
            return ret.whenComplete((r, e) -> finish(ctx, session, recording, previous, e));
        } catch (Throwable e) {
            finish(ctx, session, recording, previous, e);
            throw e;
        }
    }

    private void finish(IContext ctx, LiveRecordingSession session, RecordingContext recording,
                        Object previous, Throwable error) {
        try {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "http-request-end");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("serverSeq", session.nextServerSeq());
            entry.put("error", error == null ? null : error.toString());
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }
        try {
            recording.completeRequest();
        } catch (Throwable e) {
            // 防御性隔离
        }
        try {
            if (previous != null)
                ctx.setAttribute(ATTR_RECORDING_CONTEXT, previous);
            else
                ctx.removeAttribute(ATTR_RECORDING_CONTEXT);
            ctx.removeAttribute(io.nop.api.core.ApiConstants.ATTR_RECORDING_CACHE_GUARD);
        } catch (Throwable e) {
            // 防御性隔离
        }
        session.exitRequest();
    }

    /**
     * 防伪造解析：请求头会话必须存在于 manager、仍处于 ACTIVE/DRAINING、且归属匹配
     * （owner 不一致时仅当会话声明 allowCrossUser 才接受）。任何不满足都返回 null 静默忽略。
     */
    private LiveRecordingSession resolveSession(IContext ctx, IHttpServerContext httpContext) {
        try {
            return doResolveSession(ctx, httpContext);
        } catch (Throwable e) {
            // 防御性隔离：归属核验故障不阻断请求
            return null;
        }
    }

    /** 防御性读取请求头（注意：nop-id 从请求头读取，不读本 filter 回写的响应头）。 */
    private static String resolveHeader(IHttpServerContext httpContext, String name) {
        try {
            String value = httpContext.getRequestStringHeader(name);
            return value == null || value.isEmpty() ? null : value;
        } catch (Throwable e) {
            // 防御性隔离：头解析故障不阻断录制装配
            return null;
        }
    }

    private LiveRecordingSession doResolveSession(IContext ctx, IHttpServerContext httpContext) {
        String claimed = httpContext.getRequestStringHeader(HEADER_RECORDING_SESSION);
        if (claimed == null || claimed.isEmpty())
            return null;

        LiveRecordingSession session = sessionManager.find(claimed);
        if (session == null)
            return null;

        if (session.state() != ACTIVE && session.state() != DRAINING)
            return null;

        String userId = ctx == null ? null : ctx.getUserId();
        boolean ownerMatched = userId != null && userId.equals(session.ownerUserId());
        boolean crossUserAllowed = Boolean.parseBoolean(
                String.valueOf(session.metadata().get(META_ALLOW_CROSS_USER)));
        if (!ownerMatched && !crossUserAllowed)
            return null;

        return session;
    }

    static Map<String, Object> maskHeaders(Map<String, Object> headers) {
        Map<String, Object> masked = new LinkedHashMap<>();
        if (headers == null)
            return masked;
        for (Map.Entry<String, Object> entry : headers.entrySet()) {
            String name = entry.getKey() == null ? "" : entry.getKey().toLowerCase();
            if (SENSITIVE_HEADERS.contains(name)) {
                masked.put(entry.getKey(), "***");
            } else {
                masked.put(entry.getKey(), entry.getValue());
            }
        }
        return masked;
    }
}
