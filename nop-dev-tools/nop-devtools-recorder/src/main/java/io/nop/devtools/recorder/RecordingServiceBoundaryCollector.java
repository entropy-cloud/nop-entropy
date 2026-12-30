/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.devtools.gateway.intercept.InterceptFrameEngine;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.devtools.gateway.ws.DevToolsSession;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务边界织入组件（roadmap FT1.1 / plan 2603 Phase 1-2）：
 *
 * <p><b>span 归集</b>（Phase 1）：在服务调用边界完成点
 * （{@code RecordingGraphQLLogger.onRpcExecute} / {@code onGraphQLExecute}）把
 * service / 耗时 / 异常摘要归集进网关 {@code SpanCorrelator}（key = interactionId），
 * 供 {@code correlate.spansQuery} 消费（FT1.2 前端双泳道的数据半边）。
 *
 * <p><b>拦截触发面</b>（Phase 2）：注册命中时调用
 * {@code InterceptFrameEngine.onServiceBoundary}——before:handler 帧由
 * {@code RecordingOperationInvoker}（graphql 操作起点，只读裁决）触发；
 * after 帧由 logger 完成路径触发（裁决结果写 {@code intercepted} 标记，
 * {@code MODIFIED}/{@code SHORT_CIRCUIT} 追加 {@code manual-intercept-applied} 条目）。
 *
 * <p>零开销纪律：无活跃录制会话由调用方短路；无 runtime、无 interactionId、
 * 无拦截注册时零动作。故障隔离：织入路径任何异常只静默降级，绝不中断业务请求。
 */
public final class RecordingServiceBoundaryCollector {
    private RecordingServiceBoundaryCollector() {
    }

    /**
     * 归集一条服务边界 span。
     *
     * @param recording         当前请求录制上下文（null 直接跳过）
     * @param service           服务名（rpc 入口取 ctx 属性；graphql 入口为 "graphql"）
     * @param serviceMethod     操作名（rpc 为 serviceMethod；graphql 为 operationName）
     * @param beginTime         边界开始时间戳（durationMs = now - beginTime）
     * @param errorSummary      异常摘要（无异常为 null）
     * @param serverSeq         本边界完成序
     */
    public static void recordSpan(RecordingContext recording, String service, String serviceMethod,
                                  long beginTime, String errorSummary, long serverSeq) {
        if (recording == null)
            return;
        String interactionId = recording.interactionId();
        if (interactionId == null)
            return;

        try {
            DevToolsGatewayRuntime runtime = DevToolsGatewayRuntime.instance();
            if (runtime == null)
                return;
            Map<String, Object> span = new LinkedHashMap<>();
            // R5.1（plan 2729）：补 spanId 产出（复用 RecordingOperationInvoker 的
            // recordingSessionId-childSeq 生成口径），对齐 TS GatewaySpan.spanId 必填
            span.put("spanId", recording.recordingSessionId() + "-" + recording.nextChildSeq());
            span.put("service", service);
            span.put("serviceMethod", serviceMethod);
            if (recording.requestId() != null)
                span.put("requestId", recording.requestId());
            span.put("interactionId", interactionId);
            span.put("durationMs", beginTime > 0 ? System.currentTimeMillis() - beginTime : null);
            span.put("errorSummary", errorSummary);
            span.put("serverSeq", serverSeq);
            runtime.spanCorrelator().record(interactionId, span);
        } catch (Throwable e) {
            // 防御性隔离：span 归集故障不影响业务请求
        }
    }

    /**
     * 服务边界拦截触发面（Phase 2）。注册命中且能解析到已 attach 的网关 WS 会话时，
     * 同步调用 {@code InterceptFrameEngine.onServiceBoundary}（命中注册的边界在请求线程
     * 上等待 resolve 至多 intercept-default-timeout-ms，超时自动 continue + degraded）。
     *
     * @param phase             引擎既有约定："before:handler"（只读）或 "after:handler"
     * @param service           拦截注册匹配键（rpc 为 service 名；graphql 操作边界为 "graphql"）
     * @param payloadValue      before 帧为请求 args；after 帧为 result 载荷
     * @param durationMs        after 帧耗时（before 传 null）
     * @return 引擎裁决；未触发（无会话/无注册/无 interactionId/故障降级）返回 null
     */
    public static InterceptFrameEngine.Outcome interceptBoundary(RecordingContext recording, String phase,
                                                                 String service, Object payloadValue,
                                                                 Long durationMs) {
        if (recording == null || service == null || recording.interactionId() == null)
            return null;
        // eventId 以 requestId 为命名空间；缺失时不得用 serverSeq/spanId 伪造，直接不触发帧。
        if (recording.requestId() == null)
            return null;

        try {
            DevToolsGatewayRuntime runtime = DevToolsGatewayRuntime.instance();
            if (runtime == null)
                return null;
            // recordingSessionId → 发起 WS 会话：RecordingSessionManager.create 时已绑定 gatewaySessionId
            DevToolsSession wsSession = runtime.sessionManager()
                    .snapshot().get(recording.session().gatewaySessionId());
            if (wsSession == null)
                return null;
            if (!runtime.interceptEngine().hasRegistration(service))
                return null;
            InterceptFrameEngine.BoundaryVerdict verdict = runtime.interceptEngine().onServiceBoundaryDetailed(
                    wsSession, phase, service, recording.requestId(), recording.interactionId(), payloadValue, durationMs);
            // 超时/中断降级的自动 continue 不算 intercepted（如实语义，plan 2603 Phase 2）
            return verdict.degraded() ? null : verdict.outcome();
        } catch (Throwable e) {
            // 防御性隔离：拦截织入故障按未触发降级，业务请求照常
            return null;
        }
    }

    /**
     * 裁决落账：{@code MODIFIED}/{@code SHORT_CIRCUIT} 追加 {@code manual-intercept-applied}
     * 条目（含 service/requestId 与裁决后的载荷快照），供导出与前端 Why 面板消费。
     */
    public static void recordInterceptApplied(RecordingContext recording, String service,
                                              InterceptFrameEngine.Outcome outcome,
                                              Map<String, Object> payloadSnapshot) {
        if (recording == null || outcome == null
                || outcome == InterceptFrameEngine.Outcome.CONTINUE)
            return;
        try {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", "manual-intercept-applied");
            entry.put("recordingSessionId", recording.recordingSessionId());
            entry.put("service", service);
            entry.put("outcome", outcome.name());
            if (recording.requestId() != null)
                entry.put("requestId", recording.requestId());
            if (payloadSnapshot != null)
                entry.put("payload", payloadSnapshot);
            recording.append(entry);
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    /** after 帧载荷快照（可被 modify patch 的 Map 面；modify 仅作用于录制观测面）。 */
    public static Map<String, Object> afterPayloadSnapshot(Object status, Object code, Object data) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", status);
        payload.put("code", code);
        if (data != null)
            payload.put("data", data);
        return payload;
    }
}
