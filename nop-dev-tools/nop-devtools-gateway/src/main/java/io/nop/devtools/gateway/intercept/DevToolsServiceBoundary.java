/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import io.nop.api.core.beans.FieldSelectionBean;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.action.IServiceAction;
import io.nop.devtools.gateway.correlate.TraceCorrelator;
import io.nop.devtools.gateway.ws.DevToolsSession;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID;

/**
 * 织入通道实现（plan 2597 Phase 1/2）：编排 before 帧 → 真实 invoke → after 帧
 * （B1 双载荷：显示快照 / patch 真实对象；超时 degraded；M3 非 Map result 降级），
 * modify / shortCircuit 决议写 {@link InterceptAuditRing}，after 边界记
 * {@link TraceCorrelator} span。会话目标 = 最近 attach 且未关闭会话（N2 裁定，
 * 全局注册表 + 单目标投递）。interactionId 默认取 {@code context.getTraceId()}
 * （traceId 语义，M2 偏差裁定见 plan）。
 */
public class DevToolsServiceBoundary implements ServiceBoundaryChannel {
    static final String PHASE_BEFORE = "before:handler";
    static final String PHASE_AFTER = "after:handler";
    static final String EVENT_INTERCEPT_DEGRADED = "intercept.degraded";

    private final InterceptFrameEngine engine;
    private final Supplier<DevToolsSession> targetSession;
    private final ValueSnapshotGuard snapshotGuard;
    private final InterceptAuditRing auditRing;
    private final TraceCorrelator correlator;
    private final AtomicLong requestSequence = new AtomicLong();

    public DevToolsServiceBoundary(InterceptFrameEngine engine, Supplier<DevToolsSession> targetSession,
                                   ValueSnapshotGuard snapshotGuard, InterceptAuditRing auditRing,
                                   TraceCorrelator correlator) {
        this.engine = engine;
        this.targetSession = targetSession;
        this.snapshotGuard = snapshotGuard;
        this.auditRing = auditRing;
        this.correlator = correlator;
    }

    public InterceptAuditRing auditRing() {
        return auditRing;
    }

    public TraceCorrelator correlator() {
        return correlator;
    }

    @Override
    public boolean hasTarget(String service) {
        DevToolsSession session = targetSession.get();
        return session != null && engine.hasRegistration(service);
    }

    @Override
    public Object invokeIntercepted(String service, IServiceAction action, Object request,
                                    FieldSelectionBean selection, IServiceContext context) {
        DevToolsSession session = targetSession.get();
        if (session == null) // 并发窗口内会话刚 detach：按快速路径直通（不吞调用）
            return action.invoke(request, selection, context);

        String requestId = nextRequestId();
        // IServiceContext 不继承 IContext（静态类型面无 traceId）；运行时上下文均为 IContext 实现（BaseContext），instanceof 判定保持安全
        String interactionId = context instanceof io.nop.api.core.context.IContext ctx ? ctx.getTraceId() : null;

        // before 帧（只读：resolve 非 continue 由引擎/WI1 语义拒绝，超时降级 continue）
        Object argsDisplay = snapshotGuard.snapshot(request);
        engine.onServiceBoundary(session, PHASE_BEFORE, service, requestId, interactionId, argsDisplay, argsSnapshotTarget(request), null);

        long start = System.nanoTime();
        Object result;
        try {
            result = action.invoke(request, selection, context);
        } catch (Throwable error) {
            long durationMs = elapsedMs(start);
            Object errorDisplay = errorDisplay(error);
            InterceptFrameEngine.BoundaryDecision decision = engine.decide(session, PHASE_AFTER, service,
                    requestId, interactionId, errorDisplay, errorDisplay, durationMs);
            correlator.recordSpan(session, interactionId, service, durationMs, error, decision.degraded());
            if (decision.outcome() != InterceptFrameEngine.Outcome.CONTINUE)
                recordAudit(session, service, requestId, decision, null, "resolve-on-error-frame-acknowledged");
            throw error; // 异常原样抛出（规则 #24：不吞不改）
        }

        long durationMs = elapsedMs(start);
        Object display = snapshotGuard.snapshot(result);
        InterceptFrameEngine.BoundaryDecision decision;
        try {
            decision = engine.decide(session, PHASE_AFTER, service, requestId, interactionId, display, result,
                    durationMs);
        } catch (NopException e) {
            if (!ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID.getErrorCode().equals(e.getErrorCode()))
                throw e;
            // M3 裁定：result 非 Map（引擎单层 Map patch 语义）→ degraded + 审计 + 放行原 result（业务调用不受破坏、决议不静默）
            handlePatchTargetInvalid(session, service, requestId, PHASE_AFTER);
            correlator.recordSpan(session, interactionId, service, durationMs, null, true);
            return result;
        }
        switch (decision.outcome()) {
            case SHORT_CIRCUIT -> {
                recordAudit(session, service, requestId, decision, display, null);
                correlator.recordSpan(session, interactionId, service, durationMs, null, decision.degraded());
                return decision.response(); // 短路响应替代业务返回值
            }
            case MODIFIED -> recordAudit(session, service, requestId, decision, display, null);
            case CONTINUE -> {
                if (decision.degraded())
                    recordAudit(session, service, requestId, decision, display, null);
            }
        }
        correlator.recordSpan(session, interactionId, service, durationMs, null, decision.degraded());
        return result; // MODIFIED 时 patch 已原位作用于真实 result（B1 双载荷语义）
    }

    /**
     * M3 裁定：before 帧 payload 只读，args 快照不作为 patch 目标——传 null 目标使
     * 任何引擎内 patch 尝试快速失败（before 的 modify/shortCircuit 在 resolve 侧已被
     * WI1 语义拒绝，此处为纵深防御）。装饰器正常路径不感知该值。
     */
    private static Object argsSnapshotTarget(Object request) {
        return request instanceof Map<?, ?> ? request : null;
    }

    private Object errorDisplay(Throwable error) {
        Map<String, Object> display = new LinkedHashMap<>();
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("type", error.getClass().getName());
        err.put("message", String.valueOf(error.getMessage()));
        display.put("_error", err);
        return display;
    }

    /** M3：patch 目标非 Map 的 modify 决议在引擎内抛 PATCH_INVALID——捕获降级：出站 degraded + 审计 + 放行原 result。 */
    void handlePatchTargetInvalid(DevToolsSession session, String service, String requestId, String phase) {
        emitLocalDegraded(session, requestId, phase, "patch-target-not-object");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "patch-target-invalid");
        entry.put("sessionId", session.sessionId());
        entry.put("service", service);
        entry.put("requestId", requestId);
        entry.put("phase", phase);
        entry.put("degraded", true);
        auditRing.record(entry);
    }

    private void recordAudit(DevToolsSession session, String service, String requestId,
                             InterceptFrameEngine.BoundaryDecision decision, Object display, String note) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "resolve");
        entry.put("sessionId", session.sessionId());
        entry.put("service", service);
        entry.put("requestId", requestId);
        entry.put("action", decision.outcome().name());
        entry.put("degraded", decision.degraded());
        if (decision.outcome() == InterceptFrameEngine.Outcome.SHORT_CIRCUIT)
            entry.put("response", snapshotGuard.snapshot(decision.response()));
        if (note != null)
            entry.put("note", note);
        auditRing.record(entry);
    }

    private void emitLocalDegraded(DevToolsSession session, String requestId, String phase, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", requestId + ":" + phase);
        payload.put("phase", phase);
        payload.put("requestId", requestId);
        payload.put("reason", reason);
        session.sendEvent(EVENT_INTERCEPT_DEGRADED, payload);
    }

    private String nextRequestId() {
        return "wi2-" + Long.toHexString(System.currentTimeMillis()) + "-" + requestSequence.incrementAndGet();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
