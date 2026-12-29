/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway;

import io.nop.devtools.gateway.intercept.InterceptFrameEngine;
import io.nop.devtools.gateway.ws.DevToolsGatewayHandler;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.ws.MockWsSession;
import io.nop.devtools.gateway.ws.TestUserContext;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端验证（plan 2594 Phase 3 Exit，规则 #22）：mock 前端 WS 客户端从 attach →
 * heartbeat → log.emit → intercept.register → 引擎触发帧（测试直驱 onServiceBoundary）
 * → resolve(continue 与 timeout degraded) → detach 全链，单连接单 handler 真实入口。
 */
class TestDevToolsGatewayEndToEnd {
    @Test
    @SuppressWarnings("unchecked")
    void fullChainAttachToDetach() throws Exception {
        DevToolsGatewayRuntime runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE)),
                30_000L, 10, 1_000L);
        MockWsSession ws = new MockWsSession();
        DevToolsGatewayHandler handler = new DevToolsGatewayHandler(runtime, ws);

        // 1. attach
        handler.onMessage("{\"id\":\"1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"e2e\","
                + "\"permissions\":[\"devtools:debug\",\"devtools:intercept-write\"],\"token\":\"u1\"}}");
        assertEquals("e2e", ((Map<String, Object>) lastResult(ws)).get("sessionId"));

        // 2. heartbeat —— 契约 {ok:true, ts}（plan 2715 F8：原先误返回 {sessionId}）
        handler.onMessage("{\"id\":\"2\",\"method\":\"session.heartbeat\"}");
        Map<String, Object> heartbeatResult = (Map<String, Object>) lastResult(ws);
        assertEquals(true, heartbeatResult.get("ok"));
        assertNotNull(heartbeatResult.get("ts"));

        // 3. log.emit
        handler.onMessage("{\"id\":\"3\",\"method\":\"log.emit\",\"params\":{"
                + "\"id\":\"log-1\",\"kind\":\"api\",\"label\":\"call user/query\",\"status\":\"pending\","
                + "\"startedAt\":1700000000000,\"refs\":{\"spanId\":\"span-9\"}}}");
        assertEquals(true, ((Map<String, Object>) lastResult(ws)).get("buffered"));

        // 4. intercept.register
        handler.onMessage("{\"id\":\"4\",\"method\":\"intercept.register\",\"params\":{"
                + "\"url\":\"user/query\",\"matcher\":{}}}");
        assertEquals(true, ((Map<String, Object>) lastResult(ws)).get("registered"));

        // 5. 帧命中 + resolve(continue)——onServiceBoundary 阻塞等待，后台线程驱动
        final InterceptFrameEngine.Outcome[] outcome = new InterceptFrameEngine.Outcome[1];
        Thread driver = new Thread(() -> outcome[0] = runtime.interceptEngine().onServiceBoundary(
                handler.boundSession(), "after:handler", "user/query", "rq-1", "int-1",
                new LinkedHashMap<>(Map.of("ok", true)), 3L));
        driver.start();
        Thread.sleep(100); // 等帧出站
        assertEquals("intercept.frame", lastEvent(ws));
        runtime.interceptEngine().resolve(handler.boundSession(),
                lastPayloadEventId(ws), "continue", null, null);
        driver.join(2_000);
        assertEquals(InterceptFrameEngine.Outcome.CONTINUE, outcome[0]);

        // 6. 超时 degraded（150ms 预算，主线程不 resolve）
        long start = System.currentTimeMillis();
        assertEquals(InterceptFrameEngine.Outcome.CONTINUE,
                runtime.interceptEngine().onServiceBoundary(handler.boundSession(), "after:handler",
                        "user/query", "rq-2", "int-2", new LinkedHashMap<>(Map.of("ok", false)), 4L));
        assertTrue(System.currentTimeMillis() - start >= 100);
        assertEquals("intercept.degraded", lastEvent(ws));

        // 7. detach + 旧会话操作被拒
        handler.onMessage("{\"id\":\"7\",\"method\":\"session.detach\"}");
        assertEquals(true, ((Map<String, Object>) lastResult(ws)).get("detached"));
        handler.onMessage("{\"id\":\"8\",\"method\":\"session.heartbeat\"}");
        assertEquals("nop.err.devtools.session-not-found",
                ((Map<String, Object>) lastError(ws)).get("code"));
    }

    private record AllowChecker(Set<String> allowed) implements io.nop.api.core.auth.IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    private static String lastEvent(MockWsSession ws) {
        return (String) io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("event");
    }

    private static String lastPayloadEventId(MockWsSession ws) {
        Map<String, Object> frame = io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage());
        return (String) ((Map<String, Object>) frame.get("payload")).get("eventId");
    }

    private static Object lastResult(MockWsSession ws) {
        return io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("result");
    }

    private static Object lastError(MockWsSession ws) {
        return io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("error");
    }
}
