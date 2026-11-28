/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.protocol.RpcCodec;
import io.nop.devtools.gateway.ws.DevToolsSession;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_INTERCEPT_BEFORE_READONLY;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_INTERCEPT_NOT_FOUND;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID;
import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_PERMISSION_DENIED;

/**
 * 拦截帧引擎（plan 2594 Phase 3）：服务边界触发面（WI2 织入层调用；WI1 由测试直驱）
 * → 出站 intercept.frame → 等待 intercept.resolve（continue/modify/shortCircuit）→
 * timeoutMs 超时自动 continue 并标记 degraded（出站 intercept.degraded）。
 *
 * <p>WI1 改参裁决（flux 设计 §9.3 约束，plan 审查 F3）：before:handler 帧只读——
 * modify/shortCircuit 一律拒绝；before 改参的会话级确认 + 审计随织入 successor WI。
 */
public class InterceptFrameEngine {
    /** 服务边界触发结果：WI1 帧引擎的裁决面（织入层消费）。 */
    public enum Outcome {CONTINUE, MODIFIED, SHORT_CIRCUIT}

    /**
     * plan 2597：完整裁决值——WI2 织入层消费面。shortCircuit 的 response 值（WI1
     * {@code onServiceBoundary} 仅返回 enum、response 丢弃）与超时 degraded 标记在此透出。
     */
    public static final class BoundaryDecision {
        private final Outcome outcome;
        private final Object response;
        private final boolean degraded;

        BoundaryDecision(Outcome outcome, Object response, boolean degraded) {
            this.outcome = outcome;
            this.response = response;
            this.degraded = degraded;
        }

        public Outcome outcome() { return outcome; }

        /** 仅 SHORT_CIRCUIT 时非 null：前端 resolve 携带的短路响应值。 */
        public Object response() { return response; }

        /** true = resolve 超时未达，引擎已自动 continue 并出站 intercept.degraded。 */
        public boolean degraded() { return degraded; }
    }

    public static final String EVENT_INTERCEPT_FRAME = "intercept.frame";
    public static final String EVENT_INTERCEPT_DEGRADED = "intercept.degraded";

    private final InterceptRegistry registry;
    private final long defaultTimeoutMs;
    /** 并发安全（FT1.1 织入：并发服务边界同时触发/resolve 不串帧不丢失；plan 2603 Phase 2 Fix）。 */
    private final Map<String, PendingFrame> pendingByEventId = new ConcurrentHashMap<>();

    /** 权限校验出口：由 Runtime 注入（checker + 会话 securityContext），保持引擎与鉴权装配解耦。 */
    public interface PermissionGuard {
        void requireWritePermission(DevToolsSession session);
    }

    private record PendingFrame(CompletableFuture<Map<String, Object>> future, String phase) {
    }

    private final PermissionGuard permissionGuard;
    private final InterceptAuditLog auditLog;

    public InterceptFrameEngine(InterceptRegistry registry, long defaultTimeoutMs, PermissionGuard permissionGuard,
                                InterceptAuditLog auditLog) {
        this.registry = registry;
        this.defaultTimeoutMs = defaultTimeoutMs;
        this.permissionGuard = permissionGuard;
        this.auditLog = auditLog;
    }

    public boolean hasRegistration(String service) {
        return registry.matches(service);
    }

    /**
     * 服务边界触发面（单载荷形态：显示与 patch 目标为同一对象，WI1 语义不变）。
     * 返回裁决：CONTINUE（原样放行）/ MODIFIED（result/args 被 patch 后的最终载荷）/
     * SHORT_CIRCUIT（payload 即短路响应）。
     */
    public Outcome onServiceBoundary(DevToolsSession session, String phase, String service, String requestId,
                                     String interactionId, Object payloadValue, Long durationMs) {
<<<<<<< HEAD
        return onServiceBoundaryDetailed(session, phase, service, requestId, interactionId,
                payloadValue, durationMs).outcome();
    }
=======
        return onServiceBoundary(session, phase, service, requestId, interactionId,
                payloadValue, payloadValue, durationMs);
    }

    /**
     * 服务边界触发面（plan 2597 B1 裁定：显示快照与 patch 目标分离）——帧内出站与前端
     * 显示走 {@code displayValue}（装饰器传入的截断快照副本），resolve=modify 的 patch
     * 应用与 MODIFIED 返回走 {@code patchTarget}（真实对象）：截断不影响 modify 生效、
     * 业务返回值不被快照污染。SHORT_CIRCUIT 时 patchTarget 不被改动。
     */
    public Outcome onServiceBoundary(DevToolsSession session, String phase, String service, String requestId,
                                     String interactionId, Object displayValue, Object patchTarget, Long durationMs) {
        return decide(session, phase, service, requestId, interactionId, displayValue, patchTarget, durationMs)
                .outcome();
    }

    /**
     * plan 2597 织入层入口：与 {@code onServiceBoundary} 同语义，返回完整
     * {@link BoundaryDecision}（shortCircuit response + degraded 标记）。
     */
    public BoundaryDecision decide(DevToolsSession session, String phase, String service, String requestId,
                                   String interactionId, Object displayValue, Object patchTarget, Long durationMs) {
        if (!registry.matches(service))
            return new BoundaryDecision(Outcome.CONTINUE, null, false);
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))

    /**
     * 裁决 + 降级标记（plan 2603 Phase 2 加性读取面）：超时/中断自动 continue 时
     * {@code degraded=true}——织入层据此不写 {@code intercepted} 标记（如实语义）。
     */
    public record BoundaryVerdict(Outcome outcome, boolean degraded) {
    }

    public BoundaryVerdict onServiceBoundaryDetailed(DevToolsSession session, String phase, String service,
                                                     String requestId, String interactionId,
                                                     Object payloadValue, Long durationMs) {
        if (!registry.matches(service))
            return new BoundaryVerdict(Outcome.CONTINUE, false);

        long startedAt = System.currentTimeMillis();
        long timeoutMs = defaultTimeoutMs;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", requestId + ":" + phase);
        payload.put("phase", phase);
        payload.put("service", service);
        payload.put("requestId", requestId);
        if (interactionId != null)
            payload.put("interactionId", interactionId);
        if ("before:handler".equals(phase)) {
            payload.put("args", displayValue);
        } else {
            payload.put("result", displayValue);
            if (durationMs != null)
                payload.put("durationMs", durationMs);
        }
        payload.put("timeoutMs", timeoutMs);
        RpcCodec.requireValid(Map.of("event", EVENT_INTERCEPT_FRAME, "payload", payload), RpcCodec.INTERCEPT_FRAME,
                "definitions/interceptFrameEvent");

        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        String eventId = (String) payload.get("eventId");
        PendingFrame pending = new PendingFrame(future, phase);
        pendingByEventId.put(eventId, pending);
        try {
            session.sendEvent(EVENT_INTERCEPT_FRAME, payload);
            Map<String, Object> resolve;
            try {
                resolve = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                resolve = null;
            } catch (java.util.concurrent.ExecutionException e) {
                throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID, e.getCause());
            }
            if (resolve == null) {
                emitDegraded(session, payload);
<<<<<<< HEAD
                auditLog.record(session.sessionId(), eventId, service, phase, "continue", "timeout-degraded",
                        System.currentTimeMillis() - startedAt);
                return new BoundaryVerdict(Outcome.CONTINUE, true);
            }
            Outcome outcome = applyResolve(resolve, payloadValue);
            auditLog.record(session.sessionId(), eventId, service, phase, decisionOf(outcome), null,
                    System.currentTimeMillis() - startedAt);
            return new BoundaryVerdict(outcome, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            emitDegraded(session, payload);
            auditLog.record(session.sessionId(), eventId, service, phase, "continue", "interrupted",
                    System.currentTimeMillis() - startedAt);
            return new BoundaryVerdict(Outcome.CONTINUE, true);
=======
                return new BoundaryDecision(Outcome.CONTINUE, null, true);
            }
            return applyDecision(resolve, patchTarget);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            emitDegraded(session, payload);
            return new BoundaryDecision(Outcome.CONTINUE, null, true);
>>>>>>> 2eeb031da2 (feat(devtools): WI2 服务边界织入 + 全栈关联 + 改参审计环 (devtools-gateway-wi2, plan 2597))
        } finally {
            pendingByEventId.remove(eventId);
        }
    }

    /** 审计日志（intercept.auditQuery 数据面）。 */
    public InterceptAuditLog auditLog() {
        return auditLog;
    }

    private static String decisionOf(Outcome outcome) {
        switch (outcome) {
            case MODIFIED:
                return "modify";
            case SHORT_CIRCUIT:
                return "shortCircuit";
            default:
                return "continue";
        }
    }

    /** WS handler 入站 intercept.resolve 的接线点。 */
    public void resolve(DevToolsSession session, String eventId, String action, Object patch, Object response) {
        PendingFrame pending = pendingByEventId.get(eventId);
        if (pending == null)
            throw new NopException(ERR_DEVTOOLS_INTERCEPT_NOT_FOUND).param("eventId", eventId);

        boolean writeAction = "modify".equals(action) || "shortCircuit".equals(action);
        if (writeAction) {
            permissionGuard.requireWritePermission(session);
            if ("before:handler".equals(pending.phase()))
                throw new NopException(ERR_DEVTOOLS_INTERCEPT_BEFORE_READONLY).param("eventId", eventId);
        }
        if ("modify".equals(action) && patchListIsEmpty(patch)) {
            throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID).param("eventId", eventId);
        }
        pending.future().complete(Map.of(
                "action", action,
                "patch", patch == null ? List.of() : patch,
                "response", response == null ? Map.of() : response));
    }

    private void emitDegraded(DevToolsSession session, Map<String, Object> framePayload) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", framePayload.get("eventId"));
        payload.put("phase", framePayload.get("phase"));
        payload.put("service", framePayload.get("service"));
        payload.put("requestId", framePayload.get("requestId"));
        payload.put("reason", "resolve-timeout");
        session.sendEvent(EVENT_INTERCEPT_DEGRADED, payload);
    }

    private Outcome applyResolve(Map<String, Object> resolve, Object payloadValue) {
        return applyDecision(resolve, payloadValue).outcome();
    }

    private BoundaryDecision applyDecision(Map<String, Object> resolve, Object patchTarget) {
        String action = String.valueOf(resolve.get("action"));
        return switch (action) {
            case "continue" -> new BoundaryDecision(Outcome.CONTINUE, null, false);
            case "modify" -> {
                applyPatch(patchTarget, resolve.get("patch"));
                yield new BoundaryDecision(Outcome.MODIFIED, null, false);
            }
            case "shortCircuit" -> new BoundaryDecision(Outcome.SHORT_CIRCUIT, resolve.get("response"), false);
            default -> throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID).param("action", action);
        };
    }

    /** 最小 RFC 6902 子集：replace/add/remove（WI1 语义面；其余 op 显式失败）。 */
    @SuppressWarnings("unchecked")
    private void applyPatch(Object target, Object patchObj) {
        if (!(target instanceof Map<?, ?>) || !(patchObj instanceof List<?> operations))
            throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID);
        Map<String, Object> targetMap = (Map<String, Object>) target;
        if (operations.isEmpty())
            throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID);
        for (Object opObj : operations) {
            if (!(opObj instanceof Map<?, ?> op) || !(op.get("op") instanceof String opName)
                    || !(op.get("path") instanceof String path) || path.isBlank())
                throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID);
            if (path.startsWith("/"))
                path = path.substring(1);
            switch (opName) {
                case "replace", "add" -> targetMap.put(path, op.get("value"));
                case "remove" -> targetMap.remove(path);
                default -> throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID).param("op", opName);
            }
        }
    }

    private static boolean patchListIsEmpty(Object patch) {
        return patch instanceof List<?> list && list.isEmpty();
    }
}
