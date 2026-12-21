/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.ISecurityContext;
import io.nop.api.core.auth.IUserContextExtractor;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话生命周期 / 权限位 / 日志中继测试（plan 2594 Phase 2 Proof）：正反双向——
 * 无权限 attach 被拒、checker 缺失 fail-closed、未知 sessionId 拒绝、未实现方法族
 * 显式错误、租约过期清扫、log.emit 环形缓冲丢弃计数。
 */
class TestDevToolsGatewaySession {
    private static final String DEBUG = DevToolsPermissions.DEBUG;
    private static final String INTERCEPT_WRITE = DevToolsPermissions.INTERCEPT_WRITE;

    private DevToolsGatewayRuntime runtime;
    private MockWsSession wsSession;
    private DevToolsGatewayHandler handler;

    @BeforeEach
    void setUp() {
        reset(30_000L, 3, Set.of(DEBUG, INTERCEPT_WRITE));
    }

    private void reset(long leaseTtl, int logCapacity, Set<String> allowed) {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(allowed), leaseTtl, logCapacity, 3_000L);
        wsSession = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, wsSession);
    }

    /** 白名单 checker：仅放行声明权限位，其余拒绝（fail-closed 语义的最小真实现）。 */
    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    private Map<String, Object> send(String request) {
        handler.onMessage(request);
        return wsSession.lastFrame();
    }

    private Map<String, Object> attach(String sessionId, String... permissions) {
        String perms = String.join(",", "\"" + String.join("\",\"", permissions) + "\"");
        return send("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"" + sessionId
                + "\",\"permissions\":[" + perms + "],\"token\":\"u1\"}}");
    }

    @Test
    void attachSucceedsWithDebugPermission() {
        Map<String, Object> response = attach("s-1", DEBUG);
        assertEquals("a1", response.get("id"));
        assertTrue(response.containsKey("result"));
        assertEquals("s-1", ((Map<?, ?>) response.get("result")).get("sessionId"));
    }

    @Test
    void attachWithoutPermissionRejected() {
        // checker 白名单无 devtools:debug → 权限拒绝
        reset(30_000L, 10, Set.of());
        Map<String, Object> response = send(
                "{\"id\":\"a2\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s-2\",\"token\":\"u1\"}}");
        assertEquals("nop.err.devtools.permission-denied", errorField(response, "code"));
        // P2 triage F-08：message 必须是异常描述而非错误码本身（诊断信息不丢）
        assertNotEquals(errorField(response, "code"), errorField(response, "message"));
    }

    @Test
    void captureUploadRejectsOversizedPayload() {
        // P2 triage F-13：超过 nop.devtools.gateway.max-upload-bytes 显式拒绝（解码前）
        attach("s-big", DEBUG);
        String big = "A".repeat(5_000_001);
        Map<String, Object> response = send("{\"id\":\"c1\",\"method\":\"capture.upload\",\"params\":{"
                + "\"id\":\"m1\",\"kind\":\"screenshot\",\"encoding\":\"base64\",\"mime\":\"image/png\",\"bytes\":\"" + big + "\"}}");
        assertEquals("nop.err.devtools.media-too-large", errorField(response, "code"));
    }

    @Test
    void attachWithoutCheckerFailClosed() {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR, null, 30_000L, 10, 3_000L);
        handler = new DevToolsGatewayHandler(runtime, wsSession);
        Map<String, Object> response = send(
                "{\"id\":\"a3\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s-3\",\"token\":\"u1\"}}");
        assertEquals("nop.err.devtools.no-auth", errorField(response, "code"));
    }

    @Test
    void attachWithoutUserContextFailClosed() {
        runtime = new DevToolsGatewayRuntime(
                headers -> null, new AllowChecker(Set.of(DEBUG)), 30_000L, 10, 3_000L);
        handler = new DevToolsGatewayHandler(runtime, wsSession);
        Map<String, Object> response = send(
                "{\"id\":\"a4\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s-4\",\"token\":\"ghost\"}}");
        assertEquals("nop.err.devtools.no-auth", errorField(response, "code"));
    }

    @Test
    void heartbeatRenewsAndUnknownSessionRejected() {
        attach("s-5", DEBUG);
        Map<String, Object> beat = send("{\"id\":\"h1\",\"method\":\"session.heartbeat\"}");
        assertTrue(beat.containsKey("result"));
        // 新连接上同 sessionId 的操作（无绑定会话）→ session-not-found
        MockWsSession other = new MockWsSession();
        DevToolsGatewayHandler otherHandler = new DevToolsGatewayHandler(runtime, other);
        otherHandler.onMessage("{\"id\":\"h2\",\"method\":\"session.heartbeat\"}");
        assertEquals("nop.err.devtools.session-not-found",
                ((Map<?, ?>) io.nop.core.lang.json.JsonTool.parseMap(other.lastMessage()).get("error")).get("code"));
    }

    @Test
    void leaseExpirySweepsSession() throws Exception {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR, new AllowChecker(Set.of(DEBUG)),
                1L, 10, 3_000L);
        handler = new DevToolsGatewayHandler(runtime, wsSession);
        attach("s-6", DEBUG);
        Thread.sleep(5);
        Map<String, Object> beat = send("{\"id\":\"h3\",\"method\":\"session.heartbeat\"}");
        assertEquals("nop.err.devtools.session-not-found", errorField(beat, "code"));
    }

    @Test
    void logEmitValidatedBufferedAndDropCounted() {
        attach("s-7", DEBUG);
        Map<String, Object> ok = send("{\"id\":\"l1\",\"method\":\"log.emit\",\"params\":{"
                + "\"id\":\"log-1\",\"kind\":\"action\",\"label\":\"click\",\"status\":\"pending\",\"startedAt\":1700000000000}}");
        assertTrue(((Map<?, ?>) ok.get("result")).containsKey("buffered"));
        // schema 违例（kind 枚举外）
        Map<String, Object> bad = send("{\"id\":\"l2\",\"method\":\"log.emit\",\"params\":{"
                + "\"id\":\"log-2\",\"kind\":\"bogus\",\"label\":\"x\",\"status\":\"pending\",\"startedAt\":1}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorField(bad, "code"));
        // 容量 3：第 4 条起丢弃最早
        for (int i = 2; i <= 5; i++) {
            send("{\"id\":\"l" + i + "\",\"method\":\"log.emit\",\"params\":{"
                    + "\"id\":\"log-" + i + "\",\"kind\":\"action\",\"label\":\"x\",\"status\":\"pending\",\"startedAt\":1}}");
        }
        DevToolsSession session = handler.boundSession();
        Map<String, Object> snapshot = session.logSnapshot();
        assertEquals(3, ((List<?>) snapshot.get("logs")).size());
        assertEquals(2L, snapshot.get("droppedLogCount"));
    }

    @Test
    void formerlyUnimplementedMethodsNowValidateParams() {
        attach("s-8", DEBUG);
        // plan 2598 WI2：capture.upload / baseline.get 已实现，缺参先被 M0 schema 拒绝
        Map<String, Object> response = send(
                "{\"id\":\"c1\",\"method\":\"capture.upload\",\"params\":{}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorField(response, "code"));
        response = send("{\"id\":\"c2\",\"method\":\"baseline.get\",\"params\":{}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorField(response, "code"));
        // 未装配存储时显式报 store-disabled，不静默成功
        response = send("{\"id\":\"c3\",\"method\":\"baseline.get\",\"params\":{\"key\":\"k1\"}}");
        assertEquals("nop.err.devtools.store-disabled", errorField(response, "code"));
    }

    @Test
    void unknownMethodAndEventFramesRejected() {
        Map<String, Object> unknown = send("{\"id\":\"u1\",\"method\":\"nope.nothing\"}");
        assertEquals("nop.err.devtools.unknown-method", errorField(unknown, "code"));
        handler.onMessage("{\"event\":\"intercept.frame\",\"payload\":{}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorField(wsSession.lastFrame(), "code"));
        assertNull(null);
    }

    @Test
    void detachClearsSession() {
        attach("s-9", DEBUG);
        Map<String, Object> response = send("{\"id\":\"d1\",\"method\":\"session.detach\"}");
        assertTrue(((Map<?, ?>) response.get("result")).containsKey("detached"));
        Map<String, Object> after = send("{\"id\":\"d2\",\"method\":\"session.heartbeat\"}");
        assertEquals("nop.err.devtools.session-not-found", errorField(after, "code"));
    }

    private static String errorField(Map<String, Object> frame, String field) {
        Object error = frame.get("error");
        if (!(error instanceof Map<?, ?> map))
            return "<no-error>";
        Object value = map.get(field);
        return value == null ? "<missing>" : String.valueOf(value);
    }
}
