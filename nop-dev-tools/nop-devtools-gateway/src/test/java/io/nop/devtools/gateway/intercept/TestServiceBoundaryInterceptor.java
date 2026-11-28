/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.correlate.TraceCorrelator;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.devtools.gateway.ws.DevToolsSession;
import io.nop.devtools.gateway.ws.MockWsSession;
import io.nop.devtools.gateway.ws.TestUserContext;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.nop.devtools.gateway.NopDevToolsErrors.ERR_DEVTOOLS_INTERCEPT_BEFORE_READONLY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2597 Phase 1：织入装饰器与边界通道——零监听者快速路径计数器判别、
 * B1 双载荷（截断显示 / patch 命中真实对象）、M3 非 Map result 降级、before 只读
 * 回归、异常原样抛出、超时 degraded + 审计、span 记录与 interactionId=traceId 语义。
 */
class TestServiceBoundaryInterceptor {
    private static final String SERVICE = "user/query";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> lastPayload(MockWsSession ws) {
        return (Map<String, Object>) io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("payload");
    }

    private static DevToolsGatewayRuntime runtime(long timeoutMs) {
        return new DevToolsGatewayRuntime(headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE)),
                30_000L, 10, timeoutMs);
    }

    private static void resolveContinue(DevToolsGatewayRuntime runtime, DevToolsSession session, String eventId) {
        runtime.interceptEngine().resolve(session, eventId, "continue", null, null);
    }

    private static io.nop.core.context.IServiceContext contextWithTrace(String traceId) {
        return io.nop.devtools.gateway.ws.TestTraceServiceContext.of(traceId);
    }

    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    /** 无会话：单次布尔判定直通，零帧、零审计、零 span（零监听者快速路径判别）。 */
    @Test
    void fastPathSkipsEngineWhenNoSession() {
        DevToolsGatewayRuntime runtime = runtime(200);
        ServiceBoundaryActionDecorator decorator = new ServiceBoundaryActionDecorator(
                runtime.serviceBoundary(), action -> SERVICE);
        AtomicInteger calls = new AtomicInteger();
        Object out = decorator.decorate((request, selection, context) -> {
            calls.incrementAndGet();
            return "raw";
        }).invoke(Map.of(), null, null);
        assertEquals("raw", out);
        assertEquals(1, calls.get());
        assertEquals(0, runtime.auditRing().size());
        assertEquals(0, runtime.correlator().size());
    }

    /** 有会话但注册表未命中：直通、无帧出站。 */
    @Test
    void fastPathSkipsEngineWhenNoRegistration() throws Exception {
        DevToolsGatewayRuntime runtime = runtime(200);
        MockWsSession ws = new MockWsSession();
        runtime.createSession("s1", Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE),
                new TestUserContext("u1"), ws);
        ServiceBoundaryActionDecorator decorator = new ServiceBoundaryActionDecorator(
                runtime.serviceBoundary(), action -> SERVICE);
        assertEquals("raw", decorator.decorate((request, selection, context) -> "raw").invoke(Map.of(), null, null));
        assertEquals(0, ws.outbound.size());
    }

    /** continue 全链：before 帧 → 原样 invoke → after 帧 → span 事件（interactionId=traceId）。 */
    @Test
    void continueChainEmitsBothFramesAndSpan() throws Exception {
        DevToolsGatewayRuntime runtime = runtime(1_000);
        MockWsSession ws = new MockWsSession();
        DevToolsSession session = runtime.createSession("s1",
                Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE),
                new TestUserContext("u1"), ws);
        runtime.interceptRegistry().register(SERVICE, Map.of());
        DevToolsServiceBoundary boundary = runtime.serviceBoundary();

        // 冷启动预热：BaseContext/反射模型首次初始化在驱动线程上可能超过 100ms 窗口
        io.nop.core.context.IServiceContext warmContext = contextWithTrace("trace-a");
        AtomicReference<Throwable> driverError = new AtomicReference<>();
        Thread driver = new Thread(() -> {
            try {
                boundary.invokeIntercepted(SERVICE,
                        (request, selection, context) -> Map.of("ok", true), Map.of("q", 1), null,
                        warmContext);
            } catch (Throwable t) {
                driverError.set(t);
                t.printStackTrace();
            }
        });
                driver.start();
        Thread.sleep(300);
        assertEquals("intercept.frame", ws.lastFrame().get("event"));
        assertEquals("before:handler", lastPayload(ws).get("phase"));
        resolveContinue(runtime, session, (String) lastPayload(ws).get("eventId"));
        Thread.sleep(100);
        assertEquals("intercept.frame", ws.lastFrame().get("event"));
        assertEquals("after:handler", lastPayload(ws).get("phase"));
        assertEquals(SERVICE, lastPayload(ws).get("service"));
        resolveContinue(runtime, session, (String) lastPayload(ws).get("eventId"));
        driver.join(5_000);
        if (driverError.get() != null)
            throw new AssertionError("driver crashed", driverError.get());

        assertEquals(TraceCorrelator.EVENT_CORRELATE_SPAN, ws.lastFrame().get("event"));
        Map<String, Object> span = lastPayload(ws);
        assertEquals("trace-a", span.get("interactionId"));
        assertEquals(SERVICE, span.get("service"));
        assertEquals(0, runtime.auditRing().size());
    }

    /** B1 裁定：display 截断不影响 modify——patch 命中真实对象，业务返回值携带补丁且不被快照污染。 */
    @Test
    void truncatedDisplayStillPatchesRealResult() throws Exception {
        InterceptRegistry registry = new InterceptRegistry();
        InterceptFrameEngine engine = new InterceptFrameEngine(registry, 1_000, session -> { });
        registry.register(SERVICE, Map.of());
        MockWsSession ws = new MockWsSession();
        DevToolsSession session = new DevToolsSession("s1",
                Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE), 30_000L, 4, ws);
        ValueSnapshotGuard tightGuard = new ValueSnapshotGuard(2, 16, 2);
        DevToolsServiceBoundary boundary = new DevToolsServiceBoundary(engine, () -> session,
                tightGuard, new InterceptAuditRing(10), new TraceCorrelator(10));

        Map<String, Object> deep = new LinkedHashMap<>();
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("status", "ok");
        deep.put("big", inner);
        deep.put("patch-me", "original");

        Thread driver = new Thread(() -> boundary.invokeIntercepted(SERVICE,
                (request, selection, context) -> deep, Map.of(), null, null));
        driver.start();
        Thread.sleep(300);
        engine.resolve(session, (String) lastPayload(ws).get("eventId"), "continue", null, null);
        Thread.sleep(100);
        // after 帧显示走快照（已截断）
        assertTrue(tightGuard.isTruncated(lastPayload(ws).get("result")));
        // modify 指向真实对象顶层 key
        engine.resolve(session, (String) lastPayload(ws).get("eventId"), "modify",
                List.of(Map.of("op", "replace", "path", "/patch-me", "value", "patched")), null);
        driver.join(5_000);

        assertEquals("patched", deep.get("patch-me"));
        assertEquals("ok", ((Map<?, ?>) deep.get("big")).get("status"));
        assertEquals(1, boundary.auditRing().size());
    }

    /** M3 裁定：非 Map result 的 modify → degraded 事件 + 审计 + 原 result 放行（业务不失败）。 */
    @Test
    void modifyOnNonMapResultDegradesAndPassesThrough() throws Exception {
        DevToolsGatewayRuntime runtime = runtime(1_000);
        MockWsSession ws = new MockWsSession();
        DevToolsSession session = runtime.createSession("s1",
                Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE),
                new TestUserContext("u1"), ws);
        runtime.interceptRegistry().register(SERVICE, Map.of());
        DevToolsServiceBoundary boundary = runtime.serviceBoundary();
        List<String> result = List.of("a", "b");
        AtomicReference<Object> returned = new AtomicReference<>();

        Thread driver = new Thread(() -> returned.set(boundary.invokeIntercepted(SERVICE,
                (request, selection, context) -> result, Map.of(), null, null)));
        driver.start();
        Thread.sleep(300);
        resolveContinue(runtime, session, (String) lastPayload(ws).get("eventId"));
        Thread.sleep(100);
        runtime.interceptEngine().resolve(session, (String) lastPayload(ws).get("eventId"), "modify",
                List.of(Map.of("op", "replace", "path", "/x", "value", 1)), null);
        driver.join(5_000);

        assertTrue(ws.outbound.stream().anyMatch(m -> m.contains("patch-target-not-object")));
        assertEquals(1, runtime.auditRing().size());
        assertSame(result, returned.get());
    }

    /** before 只读回归（WI1 语义）：before 帧 resolve=modify 被拒，超时降级后业务照常。 */
    @Test
    void beforeFrameModifyIsRejectedAndTimeoutContinues() throws Exception {
        DevToolsGatewayRuntime runtime = runtime(150);
        MockWsSession ws = new MockWsSession();
        DevToolsSession session = runtime.createSession("s1",
                Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE),
                new TestUserContext("u1"), ws);
        runtime.interceptRegistry().register(SERVICE, Map.of());
        DevToolsServiceBoundary boundary = runtime.serviceBoundary();
        AtomicReference<Object> returned = new AtomicReference<>();

        Thread driver = new Thread(() -> returned.set(boundary.invokeIntercepted(SERVICE,
                (request, selection, context) -> "plain", Map.of(), null, null)));
        driver.start();
        Thread.sleep(80);
        String beforeEventId = (String) lastPayload(ws).get("eventId");
        NopException rejected = assertThrows(NopException.class,
                () -> runtime.interceptEngine().resolve(session, beforeEventId, "modify",
                        List.of(Map.of("op", "replace", "path", "/q", "value", 2)), null));
        assertEquals(ERR_DEVTOOLS_INTERCEPT_BEFORE_READONLY.getErrorCode(), rejected.getErrorCode());
        driver.join(5_000); // before/after 两帧均超时 degraded
        assertEquals("plain", returned.get());
        assertEquals(1, runtime.auditRing().size()); // 仅 after 帧超时 degraded 入审计
    }

    /** 异常路径：after 错误帧 + error span + 异常原样抛出（规则 #24）。 */
    @Test
    void actionErrorPropagatesAndRecordsErrorSpan() throws Exception {
        DevToolsGatewayRuntime runtime = runtime(1_000);
        MockWsSession ws = new MockWsSession();
        DevToolsSession session = runtime.createSession("s1",
                Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE),
                new TestUserContext("u1"), ws);
        runtime.interceptRegistry().register(SERVICE, Map.of());
        DevToolsServiceBoundary boundary = runtime.serviceBoundary();
        RuntimeException failure = new IllegalStateException("boom");

        io.nop.core.context.IServiceContext warmCtx = contextWithTrace("trace-err");
        Thread driver = new Thread(() -> boundary.invokeIntercepted(SERVICE,
                (request, selection, context) -> {
                    throw failure;
                }, Map.of(), null, warmCtx));
        driver.start();
        Thread.sleep(300);
        resolveContinue(runtime, session, (String) lastPayload(ws).get("eventId"));
        Thread.sleep(100);
        resolveContinue(runtime, session, (String) lastPayload(ws).get("eventId"));
        driver.join(5_000);

        assertEquals(TraceCorrelator.EVENT_CORRELATE_SPAN, ws.lastFrame().get("event"));
        assertNotNull(lastPayload(ws).get("error"));
        assertEquals(0, runtime.auditRing().size());
    }

    /** 超时 degraded：after 帧 CONTINUE + degraded 审计条目 + span degraded 标记。 */
    @Test
    void timeoutDegradedRecordsAuditAndSpanMark() throws Exception {
        DevToolsGatewayRuntime runtime = runtime(150);
        MockWsSession ws = new MockWsSession();
        runtime.createSession("s1", Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE),
                new TestUserContext("u1"), ws);
        runtime.interceptRegistry().register(SERVICE, Map.of());
        DevToolsServiceBoundary boundary = runtime.serviceBoundary();
        AtomicReference<Object> returned = new AtomicReference<>();

        Thread driver = new Thread(() -> returned.set(boundary.invokeIntercepted(SERVICE,
                (request, selection, context) -> "plain", Map.of(), null, null)));
        driver.start();
        driver.join(5_000);
        assertEquals("plain", returned.get());
        assertEquals(1, runtime.auditRing().size());
        assertEquals(TraceCorrelator.EVENT_CORRELATE_SPAN, ws.lastFrame().get("event"));
        assertEquals(Boolean.TRUE, lastPayload(ws).get("degraded"));
    }
}
