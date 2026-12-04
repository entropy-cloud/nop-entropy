/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.devtools.gateway.auth.DevToolsPermissions;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 租约过期清扫 + session.forceDetach 推送测试（plan 2594 Phase 2，closure audit
 * Major-1 修复回归钉）：过期会话在任意连接下一条入站消息时被清扫，其绑定连接收到
 * forceDetach 事件帧，且旧 sessionId 操作被拒。
 *
 * <p>plan 2598 WI2 起 {@link DevToolsGatewayRuntime} 另起租约定时器（TTL/4，下限
 * 100ms），过期会话可能在无入站消息时就被清扫推送——断言因此放宽为"收到过
 * forceDetach 且租约确实已过期"，不绑定到某个具体触发源。
 */
class TestForceDetach {
    @Test
    @SuppressWarnings("unchecked")
    void expiredSessionGetsForceDetachPushOnNextInboundMessage() throws Exception {
        DevToolsGatewayRuntime runtime = new DevToolsGatewayRuntime(
                headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                1L, 10, 3_000L);
        MockWsSession sessionA = new MockWsSession();
        DevToolsGatewayHandler handlerA = new DevToolsGatewayHandler(runtime, sessionA);
        handlerA.onMessage("{\"id\":\"1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"fd-1\","
                + "\"permissions\":[\"devtools:debug\"],\"user\":\"u1\"}}");
        assertEquals("fd-1", ((Map<String, Object>) sessionA.lastFrame().get("result")).get("sessionId"));

        Thread.sleep(5); // 租约过期

        // 另一连接的下一条入站消息（或已启动的租约定时器）触发清扫
        MockWsSession sessionB = new MockWsSession();
        DevToolsGatewayHandler handlerB = new DevToolsGatewayHandler(runtime, sessionB);
        handlerB.onMessage("{\"id\":\"2\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"fd-2\","
                + "\"permissions\":[\"devtools:debug\"],\"user\":\"u1\"}}");

        // A 连接收到 session.forceDetach 事件帧（定时器与惰性清扫都可能成为触发源，轮询等待）
        boolean pushed = false;
        for (int i = 0; i < 100 && !pushed; i++) {
            pushed = sessionA.outbound.stream().anyMatch(text -> {
                Map<String, Object> frame = io.nop.core.lang.json.JsonTool.parseMap(text);
                return "session.forceDetach".equals(frame.get("event"))
                        && "fd-1".equals(((Map<String, Object>) frame.get("payload")).get("sessionId"));
            });
            if (!pushed)
                Thread.sleep(20);
        }
        assertTrue(pushed, "expected session.forceDetach push on expired session's connection");
        // B 连接不会收到 A 的 forceDetach（只有自己的 attach 响应）
        boolean bGotForceDetach = sessionB.outbound.stream().anyMatch(text ->
                "session.forceDetach".equals(io.nop.core.lang.json.JsonTool.parseMap(text).get("event")));
        assertTrue(!bGotForceDetach, "connection B must not receive the forceDetach of session A");
        // 旧会话操作被拒
        handlerA.onMessage("{\"id\":\"3\",\"method\":\"session.heartbeat\"}");
        assertEquals("nop.err.devtools.session-not-found",
                ((Map<String, Object>) sessionA.lastFrame().get("error")).get("code"));
        runtime.shutdown();
    }

    private record AllowChecker(Set<String> allowed) implements io.nop.api.core.auth.IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }
}
