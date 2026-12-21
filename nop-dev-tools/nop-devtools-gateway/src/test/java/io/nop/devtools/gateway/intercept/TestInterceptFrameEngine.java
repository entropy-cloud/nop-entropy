/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import io.nop.api.core.exceptions.NopException;
import io.nop.devtools.gateway.ws.DevToolsSession;
import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.ws.MockWsSession;
import io.nop.devtools.gateway.ws.TestUserContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 拦截帧引擎测试（plan 2594 Phase 3 Proof）：register→命中→resolve 四态（continue /
 * modify / shortCircuit / 超时 degraded）+ before 只读 + intercept-write 权限位 + 未注册
 * 不命中，逐路径断言。
 */
class TestInterceptFrameEngine {
    private DevToolsGatewayRuntime runtime;
    private MockWsSession wsSession;
    private DevToolsGatewayHandler handler;
    private DevToolsSession session;

    @BeforeEach
    void setUp() {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE)),
                30_000L, 10, 30_000L);
        wsSession = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, wsSession);
        handler.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s-1\","
                + "\"permissions\":[\"devtools:debug\",\"devtools:intercept-write\"],\"token\":\"u1\"}}");
        session = handler.boundSession();
    }

    private record AllowChecker(Set<String> allowed) implements io.nop.api.core.auth.IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> lastPayload() {
        Map<String, Object> frame = wsSession.lastFrame();
        return (Map<String, Object>) frame.get("payload");
    }

    @Test
    void unregisteredServicePassesThrough() {
        int outboundAfterSetup = wsSession.outbound.size();
        assertEquals(InterceptFrameEngine.Outcome.CONTINUE,
                runtime.interceptEngine().onServiceBoundary(session, "after:handler", "other/api", "r-1", null,
                        Map.of("v", 1), 5L));
        assertEquals(outboundAfterSetup, wsSession.outbound.size());
    }

    @Test
    void afterFrameContinueModifyShortCircuit() throws Exception {
        runtime.interceptRegistry().register("user/query", Map.of());

        // continue（阻塞面后台线程驱动，resolve 自主线程）
        Map<String, Object> target1 = new LinkedHashMap<>(Map.of("v", 1));
        Thread driver1 = driveBoundary("r-1", target1, 5L);
        String eventId = (String) lastPayload().get("eventId");
        assertEquals("r-1:after:handler", eventId);
        runtime.interceptEngine().resolve(session, eventId, "continue", null, null);
        driver1.join(2_000);
        assertEquals(InterceptFrameEngine.Outcome.CONTINUE, outcomeOf(driver1));

        // modify（result patch）
        Map<String, Object> target2 = new LinkedHashMap<>(Map.of("v", 1));
        Thread driver2 = driveBoundary("r-2", target2, 5L);
        eventId = (String) lastPayload().get("eventId");
        runtime.interceptEngine().resolve(session, eventId, "modify",
                List.of(Map.of("op", "replace", "path", "v", "value", 42)), null);
        driver2.join(2_000);
        assertEquals(InterceptFrameEngine.Outcome.MODIFIED, outcomeOf(driver2));
        assertEquals(42, target2.get("v"));

        // shortCircuit
        Thread driver3 = driveBoundary("r-3", new LinkedHashMap<>(Map.of("v", 1)), 5L);
        eventId = (String) lastPayload().get("eventId");
        runtime.interceptEngine().resolve(session, eventId, "shortCircuit", null, Map.of("short", true));
        driver3.join(2_000);
        assertEquals(InterceptFrameEngine.Outcome.SHORT_CIRCUIT, outcomeOf(driver3));
    }

    /** 后台线程直驱 onServiceBoundary（阻塞等待 resolve；结果存 outcome 字段供主线程断言）。 */
    private volatile InterceptFrameEngine.Outcome lastOutcome;

    private Thread driveBoundary(String requestId, Object payload, Long durationMs) {
        lastOutcome = null;
        int previousCount = wsSession.outbound.size();
        Thread thread = new Thread(() -> lastOutcome = runtime.interceptEngine().onServiceBoundary(session,
                "after:handler", "user/query", requestId, null, payload, durationMs));
        thread.start();
        try {
            assertTrue(wsSession.awaitMessageAfter(previousCount, 10_000), "intercept frame must be sent");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return thread;
    }

    @Test
    void patchRejectsNestedPointerPathExplicitly() throws Exception {
        runtime.interceptRegistry().register("user/query", Map.of());
        Map<String, Object> target = new LinkedHashMap<>(Map.of("v", 1));
        // P2 triage F-12：含层级的 JSON Pointer path 显式拒绝，不静默当作扁平键。
        // applyPatch 在裁决线程（future.get 返回后）执行：异常经 ExecutionException 包装
        // 从 onServiceBoundaryDetailed 逸出到驱动线程，须以 uncaught handler 捕获
        java.util.concurrent.atomic.AtomicReference<Throwable> uncaught =
                new java.util.concurrent.atomic.AtomicReference<>();
        Map<String, Object> targetRef = target;
        Thread driver = new Thread(() -> lastOutcome = runtime.interceptEngine().onServiceBoundary(session,
                "after:handler", "user/query", "r-nested", null, targetRef, 5L));
        driver.setUncaughtExceptionHandler((t, e) -> uncaught.set(e));
        int previousCount = wsSession.outbound.size();
        driver.start();
        try {
            assertTrue(wsSession.awaitMessageAfter(previousCount, 10_000),
                    "intercept frame must be sent");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String eventId = (String) lastPayload().get("eventId");
        runtime.interceptEngine().resolve(session, eventId, "modify",
                List.of(Map.of("op", "replace", "path", "/a/b", "value", 1)), null);
        driver.join(2_000);
        assertTrue(uncaught.get() instanceof NopException,
                "嵌套 pointer path 必须在裁决线程显式失败，实际: " + uncaught.get());
    }

    private InterceptFrameEngine.Outcome outcomeOf(Thread driver) {
        try {
            driver.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return lastOutcome;
    }

    @Test
    void timeoutAutoContinuesWithDegradedEvent() {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE)),
                30_000L, 10, 80L);
        wsSession = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, wsSession);
        handler.onMessage("{\"id\":\"a2\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s-2\","
                + "\"permissions\":[\"devtools:debug\",\"devtools:intercept-write\"],\"token\":\"u1\"}}");
        session = handler.boundSession();
        runtime.interceptRegistry().register("user/query", Map.of());

        long start = System.currentTimeMillis();
        assertEquals(InterceptFrameEngine.Outcome.CONTINUE,
                runtime.interceptEngine().onServiceBoundary(session, "after:handler", "user/query", "r-t", null,
                        Map.of("v", 1), 5L));
        assertTrue(System.currentTimeMillis() - start >= 50, "expected timeout wait");
        // 最后一条出站应为 intercept.degraded
        assertEquals("intercept.degraded", wsSession.lastFrame().get("event"));
    }

    @Test
    void beforeFrameIsReadOnly() {
        runtime.interceptRegistry().register("user/mutate", Map.of());
        int previousCount = wsSession.outbound.size();
        Thread driver = new Thread(() -> lastOutcome = runtime.interceptEngine().onServiceBoundary(session,
                "before:handler", "user/mutate", "r-4", null, Map.of("id", 1), null));
        driver.start();
        try {
            assertTrue(wsSession.awaitMessageAfter(previousCount, 10_000), "intercept frame must be sent");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String eventId = (String) lastPayload().get("eventId");
        assertThrows(NopException.class,
                () -> runtime.interceptEngine().resolve(session, eventId, "modify",
                        List.of(Map.of("op", "replace", "path", "id", "value", 2)), null));
        assertThrows(NopException.class,
                () -> runtime.interceptEngine().resolve(session, eventId, "shortCircuit", null, Map.of()));
        // continue 放行（before 帧只读裁决：唯一允许动作）
        runtime.interceptEngine().resolve(session, eventId, "continue", null, null);
        try {
            driver.join(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertEquals(InterceptFrameEngine.Outcome.CONTINUE, lastOutcome);
    }

    @Test
    void modifyRequiresInterceptWritePermission() throws Exception {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR, new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                30_000L, 10, 30_000L);
        wsSession = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, wsSession);
        handler.onMessage("{\"id\":\"a3\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s-3\","
                + "\"permissions\":[\"devtools:debug\"],\"token\":\"u1\"}}");
        session = handler.boundSession();
        runtime.interceptRegistry().register("user/query", Map.of());
        // 后台线程触发边界（会阻塞等待 resolve），主线程 resolve 无权限 → 拒绝 → 帧引擎超时前未 complete
        Thread driver = new Thread(() -> runtime.interceptEngine().onServiceBoundary(session, "after:handler",
                "user/query", "r-5", null, new LinkedHashMap<>(Map.of("v", 1)), 5L));
        int previousCount = wsSession.outbound.size();
        driver.start();
        try {
            assertTrue(wsSession.awaitMessageAfter(previousCount, 10_000), "intercept frame must be sent");
            String eventId = (String) lastPayload().get("eventId");
            assertThrows(NopException.class, () -> runtime.interceptEngine().resolve(session, eventId, "modify",
                    List.of(Map.of("op", "replace", "path", "v", "value", 9)), null));
        } finally {
            driver.interrupt();
            driver.join(2_000);
        }
    }

    @Test
    void unknownEventIdRejected() {
        assertThrows(NopException.class,
                () -> runtime.interceptEngine().resolve(session, "nope", "continue", null, null));
    }

    /**
     * 并发加固回归（plan 2603 Phase 2 Fix）：并发 onServiceBoundary + 交错 resolve
     * 不串帧、不丢失——每条裁决精确命中自己的 pending 帧，patch 落在自己的载荷上。
     */
    @Test
    @SuppressWarnings("unchecked")
    void concurrentBoundariesResolveWithoutCrossFrameLoss() throws Exception {
        runtime.interceptRegistry().register("user/query", Map.of());
        int drivers = 8;
        List<Thread> threads = new java.util.ArrayList<>();
        List<Map<String, Object>> targets = new java.util.ArrayList<>();
        List<InterceptFrameEngine.Outcome> outcomes =
                java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        int previousCount = wsSession.outbound.size();

        for (int i = 0; i < drivers; i++) {
            Map<String, Object> target = new LinkedHashMap<>(Map.of("v", i));
            targets.add(target);
            final int idx = i;
            Thread t = new Thread(() -> outcomes.add(runtime.interceptEngine()
                    .onServiceBoundary(session, "after:handler", "user/query", "rc-" + idx, null,
                            target, 5L)));
            threads.add(t);
            t.start();
        }

        // 等全部帧出站后，逐 eventId 以不同 patch 值 resolve——若 pending 表串帧/丢失，
        // 部分 resolve 会抛 NOT_FOUND 或 patch 落错目标
        long deadline = System.currentTimeMillis() + 10_000;
        Map<String, Integer> patchByEventId = new LinkedHashMap<>();
        while (patchByEventId.size() < drivers && System.currentTimeMillis() < deadline) {
            for (int i = previousCount; i < wsSession.outbound.size(); i++) {
                Map<String, Object> frame = io.nop.core.lang.json.JsonTool.parseMap(wsSession.outbound.get(i));
                Map<String, Object> payload = (Map<String, Object>) frame.get("payload");
                String eventId = (String) payload.get("eventId");
                if (!patchByEventId.containsKey(eventId))
                    patchByEventId.put(eventId,
                            Integer.parseInt(eventId.substring("rc-".length(), eventId.indexOf(':'))));
            }
            Thread.sleep(5);
        }
        assertEquals(drivers, patchByEventId.size(), "8 个并发边界应各产出一条独立帧");

        for (Map.Entry<String, Integer> e : patchByEventId.entrySet()) {
            runtime.interceptEngine().resolve(session, e.getKey(), "modify",
                    List.of(Map.of("op", "replace", "path", "v", "value", e.getValue() * 100)), null);
        }
        for (Thread t : threads)
            t.join(5_000);

        assertEquals(drivers, outcomes.size(), "无裁决丢失");
        for (int i = 0; i < drivers; i++) {
            assertEquals(InterceptFrameEngine.Outcome.MODIFIED, outcomes.get(i));
            assertEquals(i * 100, targets.get(i).get("v"), "patch 不得串到其他边界的载荷");
        }
    }
}
