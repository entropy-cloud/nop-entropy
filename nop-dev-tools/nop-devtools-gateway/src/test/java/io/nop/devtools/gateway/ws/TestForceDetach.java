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

        // 另一连接的下一条入站消息触发清扫
        MockWsSession sessionB = new MockWsSession();
        DevToolsGatewayHandler handlerB = new DevToolsGatewayHandler(runtime, sessionB);
        handlerB.onMessage("{\"id\":\"2\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"fd-2\","
                + "\"permissions\":[\"devtools:debug\"],\"user\":\"u1\"}}");

        // A 连接收到 session.forceDetach 事件帧
        boolean pushed = sessionA.outbound.stream().anyMatch(text -> {
            Map<String, Object> frame = io.nop.core.lang.json.JsonTool.parseMap(text);
            return "session.forceDetach".equals(frame.get("event"))
                    && "fd-1".equals(((Map<String, Object>) frame.get("payload")).get("sessionId"));
        });
        assertTrue(pushed, "expected session.forceDetach push on expired session's connection");
        // B 连接只有自己的 attach 响应（无 forceDetach）
        assertEquals(1, sessionB.outbound.size());
        // 旧会话操作被拒
        handlerA.onMessage("{\"id\":\"3\",\"method\":\"session.heartbeat\"}");
        assertEquals("nop.err.devtools.session-not-found",
                ((Map<String, Object>) sessionA.lastFrame().get("error")).get("code"));
    }

    private record AllowChecker(Set<String> allowed) implements io.nop.api.core.auth.IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }
}
