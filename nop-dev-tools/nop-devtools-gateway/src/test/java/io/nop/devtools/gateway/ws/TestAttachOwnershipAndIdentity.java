/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.ISecurityContext;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2646 Phase 5（T-4a/T-4b）安全回归：
 *
 * <p>T-4a 会话归属——sessionId 由客户端指定时的占用语义 fail-closed：跨用户同 id
 * attach 拒绝（{@code ERR_DEVTOOLS_SESSION_EXISTS}）；仅当现存会话原连接已断开时
 * 允许**原身份**重连恢复；其余（跨身份、原连接存活）一律拒绝。
 *
 * <p>T-4b 身份来源——attach 身份只来自消息体显式声明的 {@code token} 字段映射出的
 * {@code Authorization: Bearer}（经 {@code sessionAttachParams} schema 校验，
 * additionalProperties:false），伪造身份字段（如 {@code user}）在 schema 层拒绝。
 */
class TestAttachOwnershipAndIdentity {
    private DevToolsGatewayRuntime runtime;
    private MockWsSession connA;
    private DevToolsGatewayHandler handlerA;

    @BeforeEach
    void setUp() {
        runtime = newRuntime();
        connA = new MockWsSession();
        handlerA = new DevToolsGatewayHandler(runtime, connA);
    }

    @AfterEach
    void tearDown() {
        if (runtime != null)
            runtime.shutdown();
    }

    private static DevToolsGatewayRuntime newRuntime() {
        return new DevToolsGatewayRuntime(TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.RECORD)),
                60_000L, 10, 3_000L);
    }

    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    private static String attachRequest(String id, String sessionId, String token, String extraFields) {
        StringBuilder params = new StringBuilder();
        params.append("{\"sessionId\":\"").append(sessionId).append("\"");
        if (token != null)
            params.append(",\"token\":\"").append(token).append("\"");
        if (extraFields != null)
            params.append(",").append(extraFields);
        params.append("}");
        return "{\"id\":\"" + id + "\",\"method\":\"session.attach\",\"params\":" + params + "}";
    }

    private static String errorField(Map<String, Object> frame, String field) {
        Object error = frame.get("error");
        if (!(error instanceof Map<?, ?> map))
            return "<no-error>";
        Object value = map.get(field);
        return value == null ? "<missing>" : String.valueOf(value);
    }

    // ---- T-4a ----

    @Test
    void crossUserAttachSameSessionIdRejected() {
        handlerA.onMessage(attachRequest("a1", "shared-x", "alice", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"),
                "user A attach must succeed");
        assertEquals("alice", runtime.sessionUserContext(handlerA.boundSession()).getUserId());

        // 用户 B（不同身份）用同一 sessionId attach——修复前获得 A 的会话；修复后被拒
        MockWsSession connB = new MockWsSession();
        DevToolsGatewayHandler handlerB = new DevToolsGatewayHandler(runtime, connB);
        handlerB.onMessage(attachRequest("b1", "shared-x", "bob", null));
        assertEquals("nop.err.devtools.session-exists", errorField(connB.lastFrame(), "code"),
                "cross-user attach to a live session must fail closed");

        // A 的会话归属与身份不被覆盖：心跳仍走 alice 上下文
        handlerA.onMessage("{\"id\":\"a2\",\"method\":\"session.heartbeat\"}");
        // 契约 {ok:true, ts}（plan 2715 F8）
        assertTrue((Boolean) ((Map<?, ?>) connA.lastFrame().get("result")).get("ok"));
        assertNotNull(((Map<?, ?>) connA.lastFrame().get("result")).get("ts"));
        assertEquals("alice", runtime.sessionUserContext(handlerA.boundSession()).getUserId());
    }

    @Test
    void sameIdentityReattachWhileOriginalConnectionAliveRejected() {
        handlerA.onMessage(attachRequest("a1", "own-x", "alice", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"));

        // 同一身份、另一条存活连接：同样拒绝（豁免仅限原连接已断开）
        MockWsSession connA2 = new MockWsSession();
        DevToolsGatewayHandler handlerA2 = new DevToolsGatewayHandler(runtime, connA2);
        handlerA2.onMessage(attachRequest("a3", "own-x", "alice", null));
        assertEquals("nop.err.devtools.session-exists", errorField(connA2.lastFrame(), "code"));
    }

    @Test
    void sameIdentityReconnectAfterOriginalConnectionClosedAllowed() {
        handlerA.onMessage(attachRequest("a1", "resume-x", "alice", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"));

        connA.close((short) 1000, "test");
        // 原连接已断开：原身份可在新连接上重连恢复
        MockWsSession connA2 = new MockWsSession();
        DevToolsGatewayHandler handlerA2 = new DevToolsGatewayHandler(runtime, connA2);
        handlerA2.onMessage(attachRequest("a2", "resume-x", "alice", null));
        assertTrue(((Map<?, ?>) connA2.lastFrame().get("result")).containsKey("sessionId"),
                "same-identity reconnect after original connection closed must resume");

        // 断开后跨身份仍拒绝
        MockWsSession connB = new MockWsSession();
        DevToolsGatewayHandler handlerB = new DevToolsGatewayHandler(runtime, connB);
        handlerB.onMessage(attachRequest("b2", "resume-x", "bob", null));
        assertEquals("nop.err.devtools.session-exists", errorField(connB.lastFrame(), "code"));
    }

    @Test
    void detachedSessionAllowsFreshAttach() {
        handlerA.onMessage(attachRequest("a1", "det-x", "alice", null));
        handlerA.onMessage("{\"id\":\"a2\",\"method\":\"session.detach\"}");
        // detach 后会话已从表摘除：任意身份可全新 attach 同一 id
        handlerA.onMessage(attachRequest("a3", "det-x", "bob", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"),
                "detached session id is free for a fresh attach");
    }

    /** 最小会话表清理接线：租约过期摘除（两参 remove，不误删同 id 新会话）后 id 可复用。 */
    @Test
    void expiredSessionEntryCleanedSoIdReusable() throws Exception {
        runtime.shutdown();
        runtime = new DevToolsGatewayRuntime(TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                1L, 10, 3_000L);
        connA = new MockWsSession();
        handlerA = new DevToolsGatewayHandler(runtime, connA);
        handlerA.onMessage(attachRequest("a1", "ttl-x", "alice", null));
        Thread.sleep(5);
        // 过期会话被惰性清扫；同 id 可被其他身份全新 attach
        handlerA.onMessage(attachRequest("a2", "ttl-x", "bob", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"),
                "expired session must be swept so the id is reusable");
        assertEquals("bob", runtime.sessionUserContext(handlerA.boundSession()).getUserId());
    }

    // ---- T-4b ----

    @Test
    void forgedIdentityFieldInBodyRejectedBySchema() {
        handlerA.onMessage(attachRequest("a1", "forge-x", null, "\"user\":\"admin\""));
        assertEquals("nop.err.devtools.protocol-invalid", errorField(connA.lastFrame(), "code"),
                "attach body must not accept undeclared identity fields");
        // 白名单 token 字段照常放行
        handlerA.onMessage(attachRequest("a2", "forge-x", "alice", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"));
    }

    @Test
    void identityComesOnlyFromTokenMappedAuthorizationHeader() {
        Map<String, Object> seen = new LinkedHashMap<>();
        runtime.shutdown();
        runtime = new DevToolsGatewayRuntime(headers -> {
            seen.putAll(headers);
            return TestUserContext.TOKEN_EXTRACTOR.extractFromHeaders(headers);
        }, new AllowChecker(Set.of(DevToolsPermissions.DEBUG)), 60_000L, 10, 3_000L);
        connA = new MockWsSession();
        handlerA = new DevToolsGatewayHandler(runtime, connA);

        handlerA.onMessage(attachRequest("a1", "id-src-x", "alice", null));
        assertTrue(((Map<?, ?>) connA.lastFrame().get("result")).containsKey("sessionId"));
        assertEquals(Map.of("Authorization", "Bearer alice"), seen,
                "extractor input must be exactly the token-mapped Authorization header");
        assertEquals("alice", runtime.sessionUserContext(handlerA.boundSession()).getUserId());

        // 无 token：extractor 得到空头 → 无身份 → fail-closed 拒绝
        MockWsSession connB = new MockWsSession();
        DevToolsGatewayHandler handlerB = new DevToolsGatewayHandler(runtime, connB);
        handlerB.onMessage(attachRequest("b1", "id-src-y", null, null));
        assertEquals("nop.err.devtools.no-auth", errorField(connB.lastFrame(), "code"));
    }

    @Test
    void schemaValidatedAttachParamsLikeOtherMethods() {
        // sessionId 缺失 / 非字符串：schema + requireString 双重拒绝
        handlerA.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"token\":\"t\"}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorField(connA.lastFrame(), "code"));
        handlerA.onMessage("{\"id\":\"a2\",\"method\":\"session.attach\",\"params\":{\"sessionId\":123}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorField(connA.lastFrame(), "code"));
    }
}
