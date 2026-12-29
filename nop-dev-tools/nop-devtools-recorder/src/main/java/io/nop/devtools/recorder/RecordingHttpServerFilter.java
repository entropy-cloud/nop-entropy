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
 * {@link RecordingConstants#ATTR_RECORDING_CONTEXT}；脱敏请求头归档。请求头
 * {@code nop-id} 是 requestId 的唯一来源，录制层不回写/改写响应头。
 */
public class RecordingHttpServerFilter implements IHttpServerFilter {
    private final RecordingSessionManager sessionManager;

    public RecordingHttpServerFilter(RecordingSessionManager sessionManager) {
        this.sessionManager = sessionManager;
    }

    /** R2.2（plan 2716）：nop-client-seq 头 → 会话内单调客户端序（非法/缺失返回 null）。 */
    private Long resolveClientSeq(IHttpServerContext httpContext) {
        String raw = resolveHeader(httpContext, RecordingConstants.HEADER_CLIENT_SEQ);
        if (raw == null || raw.isEmpty())
            return null;
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return null;
        }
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

        Long clientSeq = resolveClientSeq(httpContext);
        RecordingContext recording = new RecordingContext(session,
                resolveHeader(httpContext, RecordingConstants.HEADER_INTERACTION_ID),
                resolveHeader(httpContext, io.nop.api.core.ApiConstants.HEADER_ID),
                clientSeq);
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
            // R2.3（plan 2717）：探测不命中（一次性流）在入口条目登记 gap（此判定不读 body，
            // 无 IO 线程风险）；可缓冲容器的体捕获延后到 finish()。
            if (!"off".equals(httpRawCaptureMode()) && !isBufferedContainer(httpContext))
                entry.put("requestBodyCaptureGap", "request-body-stream-not-buffered-by-container");
            entry.put("serverSeq", entrySeq);
            entry.put("path", httpContext.getRequestPath());
            entry.put("method", httpContext.getMethod());
            entry.put("headers", maskHeaders(httpContext.getRequestHeaders()));
            if (recording.interactionId() != null)
                entry.put("interactionId", recording.interactionId());
            if (recording.requestId() != null)
                entry.put("requestId", recording.requestId());
            if (clientSeq != null)
                entry.put("clientSeq", clientSeq);
            // FT2.2（plan 2604）+ R2.3（plan 2717 / ISS-0002 修正）：请求体捕获移到
            // finish()（handler 消费 body 之后 future 已完成，getNow 非阻塞可取）——
            // 原先在 handler 前探测，真实 Vert.x 宿主上 body future 恒未完成（恒 gap，
            // 步骤无 payload → 回放恒 blocking-for-h2），非阻塞探测在此场景等于不捕获。
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }

        try {
            final long entrySeqFinal = entrySeq;
            CompletionStage<Void> ret = next.get();
            return ret.whenComplete((r, e) -> finish(ctx, session, recording, previous, e, httpContext, entrySeqFinal));
        } catch (Throwable e) {
            finish(ctx, session, recording, previous, e, httpContext, entrySeq);
            throw e;
        }
    }

    private void finish(IContext ctx, LiveRecordingSession session, RecordingContext recording,
                        Object previous, Throwable error, IHttpServerContext httpContext, long startServerSeq) {
        try {
            // R2.3（plan 2717）：handler 已消费 body → future 必已完成 → getNow 非阻塞；
            // 单独 http-request-body 条目（assembler 归并进最近步骤 payload）
            captureRequestBody(httpContext, recording, startServerSeq);
        } catch (Throwable e) {
            // 防御性隔离 + 诚实化：捕获故障登记 warn gap（不中断业务）
            Map<String, Object> gap = new LinkedHashMap<>();
            gap.put("kind", "http-raw-body-capture-failed");
            gap.put("recordingSessionId", recording.recordingSessionId());
            gap.put("severity", "warn");
            gap.put("detail", e.getClass().getName());
            recording.append(gap);
        }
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

    /** 防御性读取请求头。 */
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

    /**
     * FT2.2（plan 2604）+ R2.3（plan 2717 / ISS-0002 修正）：http-raw 入口请求体捕获——
     * 改在 finish()（handler 消费 body 之后）执行，future 必已完成，getNow 非阻塞可取；
     * 万一仍 pending（流式上传等）登记 warn gap 跳过，绝不让 IO 线程等待。
     * 独立 http-request-body 条目（startServerSeq 关联入口步），assembler 归并进最近步骤。
     */
    private void captureRequestBody(IHttpServerContext httpContext, RecordingContext recording, long startServerSeq) {
        String mode = httpRawCaptureMode();
        if ("off".equals(mode))
            return;
        // R2.3（plan 2717）：去掉类名门控——Quarkus 适配器类名（VertxHttpServerContext 实为
        // 适配层命名）不含 Vertx/Buffering 导致真宿主恒跳过；post-handler 阶段直接探测
        // body future（isDone 才读，getNow 非阻塞；一次性流读取抛错 → capture-failed gap）。
        try {
            io.nop.http.api.server.IAsyncBody asyncBody = httpContext.getRequestBody();
            java.util.concurrent.CompletionStage<String> bodyStage = asyncBody.getTextAsync();
            if (!bodyStage.toCompletableFuture().isDone()) {
                Map<String, Object> gap = new LinkedHashMap<>();
                gap.put("kind", "http-raw-body-pending");
                gap.put("recordingSessionId", recording.recordingSessionId());
                gap.put("severity", "warn");
                recording.append(gap);
                return;
            }
            String body = bodyStage.toCompletableFuture().getNow(null);
            if (body == null || body.isEmpty())
                return;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "http-request-body");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("startServerSeq", startServerSeq);
            int maxChars = NopRecorderConfigs.CFG_HTTP_RAW_BODY_MAX_CHARS.get();
            if (body.length() > maxChars) {
                entry.put("requestBody", maskBody(truncate(body, maxChars)));
                entry.put("requestBodyCaptureGap", "http-raw-body-truncated");
            } else {
                entry.put("requestBody", maskBody(body));
            }
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离 + 诚实化：捕获故障登记 warn gap（不中断业务）
            Map<String, Object> gap = new LinkedHashMap<>();
            gap.put("kind", "http-raw-body-capture-failed");
            gap.put("recordingSessionId", recording.recordingSessionId());
            gap.put("severity", "warn");
            gap.put("detail", e.getClass().getName());
            recording.append(gap);
        }
    }

    /** 能力探测：recorder 无容器依赖，按实现类名识别 Vert.x 等缓冲体容器。 */
    private boolean isBufferedContainer(IHttpServerContext httpContext) {
        String cls = httpContext.getClass().getName();
        return cls.contains("Vertx") || cls.contains("Buffering");
    }

    /** 配置读取点（protected 供测试覆盖三态）。 */
    protected String httpRawCaptureMode() {
        return NopRecorderConfigs.CFG_HTTP_RAW_BODY_CAPTURE.get();
    }

    private Map<String, Object> captureRequestBody(IHttpServerContext httpContext, Map<String, Object> entry) {
        String mode = httpRawCaptureMode();
        if ("off".equals(mode))
            return null;
        boolean buffered;
        if ("on".equals(mode)) {
            buffered = true;
        } else {
            buffered = isBufferedContainer(httpContext);
        }
        try {
            if (!buffered) {
                entry.put("requestBodyCaptureGap", "request-body-stream-not-buffered-by-container");
                return null;
            }
            // R2.2（plan 2716 / ISS-0002 真宿主 live defect 修复）：Vert.x 缓冲体探针
            // 假设不成立——容器在请求未完整到达前 body future 未完成，而
            // {@code getText()} = syncGet 会阻塞 vert.x IO 线程等待同一 IO 线程
            // 才能投递的 body（jstack：ContextTaskQueue.syncGet park 于 eventloop），
            // 请求随机挂死（约 1/5 概率）。改为非阻塞探测：future 未完成即登记
            // captureGap 跳过捕获（绝不让 IO 线程等待）。
            io.nop.http.api.server.IAsyncBody asyncBody = httpContext.getRequestBody();
            java.util.concurrent.CompletionStage<String> bodyStage = asyncBody.getTextAsync();
            if (!bodyStage.toCompletableFuture().isDone()) {
                entry.put("requestBodyCaptureGap", "request-body-not-buffered-at-filter");
                return null;
            }
            String body = bodyStage.toCompletableFuture().getNow(null);
            if (body == null || body.isEmpty())
                return null;
            int maxChars = NopRecorderConfigs.CFG_HTTP_RAW_BODY_MAX_CHARS.get();
            if (body.length() > maxChars) {
                entry.put("requestBody", maskBody(truncate(body, maxChars)));
                Map<String, Object> gap = new LinkedHashMap<>();
                gap.put("kind", "http-raw-body-truncated");
                gap.put("severity", "warn");
                gap.put("detail", Map.of("maxChars", maxChars, "length", body.length()));
                return gap;
            }
            entry.put("requestBody", maskBody(body));
            return null;
        } catch (Throwable e) {
            // 防御性隔离：捕获故障按缺失载荷降级（不可消费流红线：探测不命中绝不读取）
            entry.put("requestBodyCaptureGap", "capture-failed:" + e.getClass().getName());
            return null;
        }
    }

    private static String truncate(String body, int maxChars) {
        return body.substring(0, maxChars);
    }

    /** JSON 体解析后按字段脱敏；非 JSON 文本原样保留（截断后不再尝试解析）。 */
    private static Object maskBody(String body) {
        try {
            Object parsed = io.nop.core.lang.json.JsonTool.parseNonStrict(body);
            if (parsed instanceof Map || parsed instanceof java.util.List)
                return RecordingPayloadMask.mask(parsed);
        } catch (Throwable e) {
            // 非 JSON 文本：原样保留（头脱敏已覆盖鉴权字段）
        }
        return body;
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
