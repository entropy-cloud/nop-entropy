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
                headers -> new TestUserContext("u1"),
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
                + "\"user\":\"u1\"}}");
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
                headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.RECORD)),
                1L, 10, 3_000L);
        FakeRecordingSpi leaseSpi = new FakeRecordingSpi();
        shortLease.setRecordingSpi(leaseSpi);
        try {
            MockWsSession conn = new MockWsSession();
            DevToolsGatewayHandler h = new DevToolsGatewayHandler(shortLease, conn);
            h.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"lease-1\","
                    + "\"permissions\":[\"devtools:debug\",\"devtools:record\"],\"user\":\"u1\"}}");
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
                headers -> new TestUserContext("u2"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                60_000L, 10, 3_000L);
        runtime.setRecordingSpi(spi);
        MockWsSession conn = new MockWsSession();
        DevToolsGatewayHandler h = new DevToolsGatewayHandler(runtime, conn);
        h.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"p-1\","
                + "\"permissions\":[\"devtools:debug\"],\"user\":\"u2\"}}");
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

    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    /** 记录调用轨迹的假 SPI。 */
    static class FakeRecordingSpi implements IRecordingGatewaySpi {
        String lastOwner;
        final List<String> marks = new ArrayList<>();
        final List<String> ended = new ArrayList<>();
        String stopped;
        boolean exported;
        String abortReason;
        private int seq;

        @Override
        public String start(String sessionId, String ownerUserId, Map<String, Object> options) {
            lastOwner = ownerUserId;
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
    }
}
