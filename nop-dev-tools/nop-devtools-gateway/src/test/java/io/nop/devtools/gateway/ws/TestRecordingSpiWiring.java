/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.ISecurityContext;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.spi.IRecordingGatewaySpi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 录制 SPI 接线验证（plan 2598 Phase 2 Exit Criteria「接线验证」）：
 * {@code session.attach(capabilities=["recording.v1"])} → {@code record.*} 委派至
 * {@link IRecordingGatewaySpi} → 连接终结触发 {@code onSessionEnded} 全链连通；
 * 未装配 SPI 时 {@code record.*} 显式返回 {@code method-not-implemented}（无静默跳过）。
 */
class TestRecordingSpiWiring {
    private DevToolsGatewayRuntime runtime;
    private MockWsSession connection;
    private DevToolsGatewayHandler handler;
    private FakeRecordingSpi spi;

    @BeforeEach
    void setUp() {
        spi = new FakeRecordingSpi();
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.RECORD)),
                60_000L, 10, 3_000L);
        runtime.setRecordingSpi(spi);
        connection = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, connection);
    }

    @AfterEach
    void tearDown() {
        if (runtime != null)
            runtime.shutdown();
    }

    private void attachWithCapabilities() {
        handler.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"rec-1\","
                + "\"permissions\":[\"devtools:debug\",\"devtools:record\"],\"capabilities\":[\"recording.v1\"],"
                + "\"token\":\"u1\"}}");
    }

    @Test
    void attachNegotiatesRecordingCapabilityWhenSpiPresent() {
        attachWithCapabilities();
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) connection.lastFrame().get("result");
        @SuppressWarnings("unchecked")
        List<String> capabilities = (List<String>) result.get("capabilities");
        assertEquals(List.of("recording.v1"), capabilities);
    }

    @Test
    void attachOmitsCapabilityWhenSpiAbsent() {
        runtime.setRecordingSpi(null);
        attachWithCapabilities();
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) connection.lastFrame().get("result");
        @SuppressWarnings("unchecked")
        List<String> capabilities = (List<String>) result.get("capabilities");
        assertTrue(capabilities.isEmpty(), "未装配 SPI 时不得声称支持 recording.v1");
    }

    @Test
    void recordLifecycleDelegatesToSpi() {
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"r1\",\"method\":\"record.start\",\"params\":{\"options\":{}}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> started = (Map<String, Object>) connection.lastFrame().get("result");
        String recordingSessionId = (String) started.get("recordingSessionId");
        assertNotNull(recordingSessionId);
        assertEquals("u1", spi.lastOwner);

        handler.onMessage("{\"id\":\"r2\",\"method\":\"record.mark\",\"params\":{\"recordingSessionId\":\""
                + recordingSessionId + "\",\"label\":\"step-1\"}}");
        assertEquals(List.of("step-1"), spi.marks);

        handler.onMessage("{\"id\":\"r3\",\"method\":\"record.status\",\"params\":{\"recordingSessionId\":\""
                + recordingSessionId + "\"}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> status = (Map<String, Object>) connection.lastFrame().get("result");
        assertEquals("ACTIVE", status.get("state"));

        handler.onMessage("{\"id\":\"r4\",\"method\":\"record.stop\",\"params\":{\"recordingSessionId\":\""
                + recordingSessionId + "\"}}");
        assertEquals("SEALED", spi.stopped);

        handler.onMessage("{\"id\":\"r5\",\"method\":\"record.export\",\"params\":{\"recordingSessionId\":\""
                + recordingSessionId + "\",\"options\":{}}}");
        assertTrue(spi.exported);

        handler.onMessage("{\"id\":\"r6\",\"method\":\"record.abort\",\"params\":{\"recordingSessionId\":\""
                + recordingSessionId + "\",\"reason\":\"user-cancel\"}}");
        assertEquals("user-cancel", spi.abortReason);
    }

    @Test
    void sessionEndNotifiesSpi() {
        attachWithCapabilities();
        handler.onClose();
        assertEquals(List.of("rec-1:detached"), spi.ended);
    }

    @Test
    void leaseExpiryNotifiesSpi() throws Exception {
        DevToolsGatewayRuntime shortLease = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.RECORD)),
                1L, 10, 3_000L);
        FakeRecordingSpi leaseSpi = new FakeRecordingSpi();
        shortLease.setRecordingSpi(leaseSpi);
        try {
            MockWsSession conn = new MockWsSession();
            DevToolsGatewayHandler h = new DevToolsGatewayHandler(shortLease, conn);
            h.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"lease-1\","
                    + "\"permissions\":[\"devtools:debug\",\"devtools:record\"],\"token\":\"u1\"}}");
            boolean notified = false;
            for (int i = 0; i < 100 && !notified; i++) {
                notified = leaseSpi.ended.stream().anyMatch(r -> r.startsWith("lease-1:lease-expired"));
                if (!notified)
                    Thread.sleep(20);
            }
            assertTrue(notified, "租约超期必须回调 onSessionEnded，实际: " + leaseSpi.ended);
        } finally {
            shortLease.shutdown();
        }
    }

    @Test
    void recordingMethodsFailExplicitlyWithoutSpi() {
        runtime.setRecordingSpi(null);
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"r1\",\"method\":\"record.start\",\"params\":{\"options\":{}}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) connection.lastFrame().get("error");
        assertEquals("nop.err.devtools.method-not-implemented", error.get("code"));
    }

    @Test
    void recordingMethodsRequireRecordPermission() {
        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                60_000L, 10, 3_000L);
        runtime.setRecordingSpi(spi);
        MockWsSession conn = new MockWsSession();
        DevToolsGatewayHandler h = new DevToolsGatewayHandler(runtime, conn);
        h.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"p-1\","
                + "\"permissions\":[\"devtools:debug\"],\"token\":\"u2\"}}");
        // 无 devtools:record：不协商能力
        @SuppressWarnings("unchecked")
        Map<String, Object> attachResult = (Map<String, Object>) conn.lastFrame().get("result");
        @SuppressWarnings("unchecked")
        List<String> capabilities = (List<String>) attachResult.get("capabilities");
        assertTrue(capabilities.isEmpty());
        // record.* 被拒绝
        h.onMessage("{\"id\":\"r1\",\"method\":\"record.start\",\"params\":{}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) conn.lastFrame().get("error");
        assertEquals("nop.err.devtools.permission-denied", error.get("code"));
        assertFalse(spi.marks.contains("started"));
    }

    @Test
    void recordStartSetsCrossUserOptionOnlyWithPermission() {
        // P2 triage F-05：devtools:record:cross-user 在 record.start 实际核验并置位
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"r1\",\"method\":\"record.start\",\"params\":{\"options\":{}}}");
        assertTrue(spi.lastStartOptions == null
                || !spi.lastStartOptions.containsKey(IRecordingGatewaySpi.OPTION_ALLOW_CROSS_USER),
                "无 cross-user 权限位不得置位 allowCrossUser");

        runtime = new DevToolsGatewayRuntime(
                TestUserContext.TOKEN_EXTRACTOR,
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.RECORD,
                        DevToolsPermissions.RECORD_CROSS_USER)),
                60_000L, 10, 3_000L);
        runtime.setRecordingSpi(spi);
        connection = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, connection);
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"r2\",\"method\":\"record.start\",\"params\":{\"options\":{}}}");
        assertEquals(Boolean.TRUE, spi.lastStartOptions.get(IRecordingGatewaySpi.OPTION_ALLOW_CROSS_USER),
                "持有 cross-user 权限位时 record.start 必须置位 allowCrossUser");
    }

    @Test
    void captureUploadSessionInvalidBase64FailsExplicitly() {
        // P2 triage F-13：kind=session 的 base64 非法显式错误码，不再落入 unhandled gateway error
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"c1\",\"method\":\"capture.upload\",\"params\":{"
                + "\"id\":\"m1\",\"kind\":\"session\",\"encoding\":\"base64\",\"mime\":\"application/json\",\"bytes\":\"!!!not-base64!!!\"}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) connection.lastFrame().get("error");
        assertEquals("nop.err.devtools.media-invalid-base64", error.get("code"));
    }

    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    /** 记录调用轨迹的假 SPI。 */
    static class FakeRecordingSpi implements IRecordingGatewaySpi {
        String lastOwner;
        Map<String, Object> lastStartOptions;
        final List<String> marks = new ArrayList<>();
        final List<String> ended = new ArrayList<>();
        String stopped;
        boolean exported;
        String abortReason;
        private int seq;

        @Override
        public String start(String sessionId, String ownerUserId, Map<String, Object> options) {
            lastOwner = ownerUserId;
            lastStartOptions = options;
            return "rec-" + (++seq);
        }

        @Override
        public void mark(String recordingSessionId, String label, Map<String, Object> payload) {
            marks.add(label);
        }

        @Override
        public Map<String, Object> status(String recordingSessionId) {
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("recordingSessionId", recordingSessionId);
            status.put("state", "ACTIVE");
            status.put("currentSeq", 1);
            status.put("droppedAuditCount", 0);
            return status;
        }

        @Override
        public Map<String, Object> stop(String recordingSessionId) {
            stopped = "SEALED";
            return Map.of("recordingSessionId", recordingSessionId, "state", stopped);
        }

        @Override
        public Map<String, Object> export(String recordingSessionId, Map<String, Object> options) {
            exported = true;
            return Map.of("bundleRef", "file:///tmp/" + recordingSessionId);
        }

        @Override
        public void abort(String recordingSessionId, String reason) {
            abortReason = reason;
        }

        @Override
        public void onSessionEnded(String sessionId, String reason) {
            ended.add(sessionId + ":" + reason);
        }

        // ==== FT4.2/FT4.3（plan 2606）====
        List<Map<String, Object>> clientEntries = new ArrayList<>();
        String clientGatewaySession;
        String clientOwner;

        String lastResumed;

        @Override
        public Map<String, Object> resume(String recordingSessionId, String gatewaySessionId) {
            lastResumed = recordingSessionId;
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("resumed", true);
            result.put("state", "ACTIVE");
            return result;
        }

        @Override
        public Map<String, Object> appendClientEntries(String gatewaySessionId, String ownerUserId,
                                                       List<Map<String, Object>> entries) {
            clientGatewaySession = gatewaySessionId;
            clientOwner = ownerUserId;
            clientEntries.addAll(entries);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("acceptedCount", entries.size());
            result.put("lastServerSeq", entries.size());
            return result;
        }
    }

    // ==== FT4.2/FT4.3（plan 2606）：capture.upload(kind=session) 会话合并 ====

    private void uploadSession(String payloadBase64) {
        handler.onMessage("{\"id\":\"u1\",\"method\":\"capture.upload\",\"params\":{"
                + "\"id\":\"cap-1\",\"kind\":\"session\",\"encoding\":\"base64\","
                + "\"mime\":\"application/json\",\"bytes\":\"" + payloadBase64 + "\"}}");
    }

    private static String b64(String json) {
        return java.util.Base64.getEncoder().encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void captureUploadSessionRoutesToSpiAppend() {
        attachWithCapabilities();
        String json = "[{\"kind\":\"client-action\",\"label\":\"click-save\"}]";
        uploadSession(b64(json));
        Map<?, ?> frame = connection.lastFrame();
        assertEquals("u1", frame.get("id"));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) frame.get("result");
        assertEquals(1, ((Number) result.get("acceptedCount")).intValue(), "条目必须经 SPI 合并");
        assertEquals("u1", spi.clientOwner, "归属用户随会话上下文传递");
        assertEquals(1, spi.clientEntries.size());
        assertEquals("click-save", spi.clientEntries.get(0).get("label"));
    }

    @Test
    void captureUploadSessionInvalidPayloadFailsExplicitly() {
        attachWithCapabilities();
        // 非 JSON 数组载荷 → protocol-invalid 显式失败（不静默成功）
        uploadSession(b64("\"not-an-array\""));
        assertEquals("nop.err.devtools.protocol-invalid",
                ((Map<?, ?>) connection.lastFrame().get("error")).get("code"));
    }

    @Test
    void captureUploadSessionWithoutSpiFailsExplicitly() {
        runtime.setRecordingSpi(null);
        attachWithCapabilities();
        uploadSession(b64("[{}]"));
        assertEquals("nop.err.devtools.method-not-implemented",
                ((Map<?, ?>) connection.lastFrame().get("error")).get("code"));
    }

    // ==== FT4.4（plan 2606）：宽限到期反向通知 + record.resume 路由 ====

    @Test
    void graceExpiryDetachesAndPushesForceDetach() {
        attachWithCapabilities();
        runtime.expireDetachedSession("rec-1");
        // 连接收到 forceDetach(grace-expired)
        boolean pushed = connection.outbound.stream()
                .anyMatch(m -> m.contains("session.forceDetach") && m.contains("grace-expired"));
        assertTrue(pushed, "宽限到期必须向连接推送 forceDetach: " + connection.outbound);
        // SPI 收到 onSessionEnded(grace-expired)
        assertTrue(spi.ended.stream().anyMatch(e -> e.contains("grace-expired")),
                "宽限到期必须回调 SPI onSessionEnded");
    }

    @Test
    void recordResumeRoutesToSpi() {
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"r1\",\"method\":\"record.resume\",\"params\":{"
                + "\"recordingSessionId\":\"rec-9\"}}");
        Map<?, ?> frame = connection.lastFrame();
        assertEquals("r1", frame.get("id"));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) frame.get("result");
        assertEquals(Boolean.TRUE, result.get("resumed"), "resume 必须经 SPI 路由");
        assertEquals("rec-9", spi.lastResumed);
    }

    @Test
    void recordResumeWithoutSpiFailsExplicitly() {
        runtime.setRecordingSpi(null);
        attachWithCapabilities();
        handler.onMessage("{\"id\":\"r2\",\"method\":\"record.resume\",\"params\":{"
                + "\"recordingSessionId\":\"rec-9\"}}");
        assertEquals("nop.err.devtools.method-not-implemented",
                ((Map<?, ?>) connection.lastFrame().get("error")).get("code"));
    }
}
