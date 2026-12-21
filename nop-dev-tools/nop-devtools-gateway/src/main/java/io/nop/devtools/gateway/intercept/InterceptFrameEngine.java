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
import java.util.concurrent.atomic.AtomicLong;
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

    public static final String EVENT_INTERCEPT_FRAME = "intercept.frame";
    public static final String EVENT_INTERCEPT_DEGRADED = "intercept.degraded";

    private final InterceptRegistry registry;
    private final long defaultTimeoutMs;
    /** 并发安全（FT1.1 织入：并发服务边界同时触发/resolve 不串帧不丢失；plan 2603 Phase 2 Fix）。 */
    private final Map<String, PendingFrame> pendingByEventId = new ConcurrentHashMap<>();
    /** eventId 冲突时的唯一化后缀序号（P2 triage F-10：同 requestId 重试不覆盖在途 pending）。 */
    private final AtomicLong pendingSeq = new AtomicLong();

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
     * 服务边界触发面。返回裁决：CONTINUE（原样放行）/ MODIFIED（result/args 被 patch
     * 后的最终载荷）/ SHORT_CIRCUIT（payload 即短路响应）。
     */
    public Outcome onServiceBoundary(DevToolsSession session, String phase, String service, String requestId,
                                     String interactionId, Object payloadValue, Long durationMs) {
        return onServiceBoundaryDetailed(session, phase, service, requestId, interactionId,
                payloadValue, durationMs).outcome();
    }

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
            payload.put("args", payloadValue);
        } else {
            payload.put("result", payloadValue);
            if (durationMs != null)
                payload.put("durationMs", durationMs);
        }
        payload.put("timeoutMs", timeoutMs);
        RpcCodec.requireValid(Map.of("event", EVENT_INTERCEPT_FRAME, "payload", payload), RpcCodec.INTERCEPT_FRAME,
                "definitions/interceptFrameEvent");

        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        String eventId = (String) payload.get("eventId");
        PendingFrame pending = new PendingFrame(future, phase);
        // putIfAbsent 原子登记：同 requestId+phase 并发/重试时改用唯一后缀，前一个等待者
        // 不会被覆盖，其 finally 也不会误删后登记条目（P2 triage F-10）
        while (pendingByEventId.putIfAbsent(eventId, pending) != null)
            payload.put("eventId", eventId = eventId + "#" + pendingSeq.incrementAndGet());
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
        String action = String.valueOf(resolve.get("action"));
        return switch (action) {
            case "continue" -> Outcome.CONTINUE;
            case "modify" -> {
                applyPatch(payloadValue, resolve.get("patch"));
                yield Outcome.MODIFIED;
            }
            case "shortCircuit" -> Outcome.SHORT_CIRCUIT;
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
            // 含层级的 JSON Pointer 未实现：显式拒绝而非静默当作扁平键（P2 triage F-12）
            if (path.indexOf('/') >= 0)
                throw new NopException(ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID)
                        .param("path", path)
                        .param("detail", "nested JSON pointer paths are not supported; top-level keys only");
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
