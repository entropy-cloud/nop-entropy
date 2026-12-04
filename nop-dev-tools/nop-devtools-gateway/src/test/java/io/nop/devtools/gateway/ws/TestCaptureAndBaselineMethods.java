/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.auth.IActionAuthChecker;
import io.nop.api.core.auth.ISecurityContext;
import io.nop.core.lang.json.JsonTool;
import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.correlate.SpanCorrelator;
import io.nop.devtools.gateway.store.DevToolsVfsStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * capture / baseline / correlate 三类 M0 方法的行为测试（plan 2598 WI2）。
 *
 * <p>覆盖：媒体按内容摘要落地并可回读、同内容去重、baseline put→get 往返（经 VFS 模型
 * 加载）、不存在 key 返回 {@code null}、schema 校验拒绝非法参数、未装配存储时显式失败、
 * 无 {@code devtools:debug} 权限位时拒绝。
 */
class TestCaptureAndBaselineMethods {
    @TempDir
    Path tempDir;

    private DevToolsGatewayRuntime runtime;
    private MockWsSession connection;
    private DevToolsGatewayHandler handler;

    @BeforeEach
    void setUp() {
        io.nop.core.initialize.CoreInitialization.initializeTo(
                io.nop.core.CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT + 1);
        // 覆盖目录指向临时目录，使 baseline 写入即可被 VFS 解析（生产由 nop.core.resource.dir-override-vfs 配置）
        io.nop.api.core.config.AppConfig.getConfigProvider().updateConfigValue(
                io.nop.core.CoreConfigs.CFG_RESOURCE_DIR_OVERRIDE_VFS, tempDir.toString());
        if (io.nop.core.resource.VirtualFileSystem.isInitialized())
            io.nop.core.resource.VirtualFileSystem.instance().refresh(true);
        io.nop.devtools.gateway.store.DevToolsModelInitializer initializer =
                new io.nop.devtools.gateway.store.DevToolsModelInitializer();
        if (initializer.isEnabled())
            initializer.initialize();
        SpanCorrelator correlator = new SpanCorrelator(8, 16);
        runtime = new DevToolsGatewayRuntime(
                headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                60_000L, 10, 3_000L, correlator,
                new DevToolsVfsStore(tempDir.toFile()));
        connection = new MockWsSession();
        handler = new DevToolsGatewayHandler(runtime, connection);
        handler.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"cap-1\","
                + "\"permissions\":[\"devtools:debug\"],\"user\":\"u1\"}}");
    }

    @AfterEach
    void tearDown() {
        if (runtime != null)
            runtime.shutdown();
    }

    @Test
    void captureUploadStoresMediaUnderContentDigest() {
        byte[] payload = "png-bytes-here".getBytes(StandardCharsets.UTF_8);
        String base64 = Base64.getEncoder().encodeToString(payload);
        handler.onMessage("{\"id\":\"c1\",\"method\":\"capture.upload\",\"params\":{\"id\":\"shot-1\","
                + "\"kind\":\"screenshot\",\"encoding\":\"base64\",\"mime\":\"image/png\",\"bytes\":\""
                + base64 + "\"}}");
        Map<String, Object> result = result();
        String mediaId = (String) result.get("mediaId");
        String url = (String) result.get("url");
        assertNotNull(mediaId);
        assertEquals(64, mediaId.length());
        assertTrue(url.startsWith(DevToolsVfsStore.VFS_MEDIA_DIR), url);
        assertTrue(url.endsWith(".png"), url);
        // 同内容再传一次得到同一 mediaId（去重）
        handler.onMessage("{\"id\":\"c2\",\"method\":\"capture.upload\",\"params\":{\"id\":\"shot-2\","
                + "\"kind\":\"screenshot\",\"encoding\":\"base64\",\"mime\":\"image/png\",\"bytes\":\""
                + base64 + "\"}}");
        assertEquals(mediaId, result().get("mediaId"));
    }

    @Test
    void captureUploadRejectsInvalidBase64AndMissingFields() {
        handler.onMessage("{\"id\":\"c1\",\"method\":\"capture.upload\",\"params\":{\"id\":\"x\","
                + "\"kind\":\"screenshot\",\"encoding\":\"base64\",\"mime\":\"image/png\",\"bytes\":\"@@@\"}}");
        assertEquals("nop.err.devtools.media-invalid-base64", errorCode());
        // 缺 kind → M0 schema 拒绝
        handler.onMessage("{\"id\":\"c2\",\"method\":\"capture.upload\",\"params\":{\"id\":\"x\","
                + "\"encoding\":\"base64\",\"mime\":\"image/png\",\"bytes\":\"YQ==\"}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorCode());
        // 非 base64 编码声明 → schema 拒绝
        handler.onMessage("{\"id\":\"c3\",\"method\":\"capture.upload\",\"params\":{\"id\":\"x\","
                + "\"kind\":\"video\",\"encoding\":\"raw\",\"mime\":\"video/mp4\",\"bytes\":\"YQ==\"}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorCode());
    }

    @Test
    void baselinePutThenGetRoundTripsThroughVfsModel() {
        Map<String, Object> baselineContract = new LinkedHashMap<>();
        baselineContract.put("key", "home-1280");
        baselineContract.put("imageRef", "/nop/devtools/media/abc.png");
        baselineContract.put("createdAt", 1764800000000L);
        baselineContract.put("schemaFingerprint", "fp-1");
        baselineContract.put("viewport", Map.of("width", 1280, "height", 720));
        baselineContract.put("ignoreRegions", List.of(Map.of(
                "reason", "dynamic-clock", "cid", "clock",
                "rect", Map.of("x", 0, "y", 0, "width", 10, "height", 10))));
        handler.onMessage(JsonTool.stringify(Map.of(
                "id", "b1", "method", "baseline.put", "params", Map.of("baseline", baselineContract))));
        assertEquals(Boolean.TRUE, result().get("ok"));

        handler.onMessage("{\"id\":\"b2\",\"method\":\"baseline.get\",\"params\":{\"key\":\"home-1280\"}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> baseline = (Map<String, Object>) result().get("baseline");
        assertNotNull(baseline, "put 后 get 必须读回模型");
        assertEquals("home-1280", baseline.get("key"));
        assertEquals("/nop/devtools/media/abc.png", baseline.get("imageRef"));
    }

    @Test
    void baselineGetReturnsNullForUnknownKey() {
        handler.onMessage("{\"id\":\"g1\",\"method\":\"baseline.get\",\"params\":{\"key\":\"never-written\"}}");
        @SuppressWarnings("unchecked")
        Map<String, Object> result = result();
        assertTrue(result.containsKey("baseline"));
        assertNull(result.get("baseline"));
    }

    @Test
    void baselinePutRejectsContractViolation() {
        // 缺 createdAt（visual-baseline v1 必填）
        handler.onMessage("{\"id\":\"b1\",\"method\":\"baseline.put\",\"params\":{\"baseline\":{"
                + "\"key\":\"k\",\"imageRef\":\"ref\"}}}");
        assertEquals("nop.err.devtools.protocol-invalid", errorCode());
    }

    @Test
    void correlateSpansQueryReturnsRecordedSpansAndDropCount() {
        SpanCorrelator correlator = runtime.spanCorrelator();
        for (int i = 0; i < 10; i++) {
            Map<String, Object> span = new LinkedHashMap<>();
            span.put("service", "order.create");
            span.put("durationMs", i);
            correlator.record("ix-1", span);
        }
        handler.onMessage("{\"id\":\"s1\",\"method\":\"correlate.spansQuery\","
                + "\"params\":{\"interactionId\":\"ix-1\"}}");
        Map<String, Object> result = result();
        List<?> spans = (List<?>) result.get("spans");
        assertEquals(8, spans.size(), "每 interaction 上限 8 条");
        long dropped = ((Number) result.get("droppedSpanCount")).longValue();
        assertEquals(2L, dropped, "超限丢弃数必须如实上报");
    }

    @Test
    void correlateSpansQueryWithoutInteractionReturnsAll() {
        runtime.spanCorrelator().record("ix-a", Map.of("service", "a"));
        runtime.spanCorrelator().record("ix-b", Map.of("service", "b"));
        handler.onMessage("{\"id\":\"s1\",\"method\":\"correlate.spansQuery\",\"params\":{}}");
        List<?> spans = (List<?>) result().get("spans");
        assertEquals(2, spans.size());
    }

    @Test
    void interceptAuditQueryReturnsBoundedEntriesWithDropCount() {
        io.nop.devtools.gateway.intercept.InterceptAuditLog audit = runtime.interceptEngine().auditLog();
        for (int i = 0; i < 5; i++)
            audit.record("cap-1", "ev-" + i, "svc.a", "before:handler", "continue", null, 1L);
        handler.onMessage("{\"id\":\"q1\",\"method\":\"intercept.auditQuery\",\"params\":{}}");
        Map<String, Object> result = result();
        List<?> entries = (List<?>) result.get("entries");
        assertEquals(5, entries.size());
        assertEquals(0L, ((Number) result.get("droppedAuditCount")).longValue());
        // 最新在前
        assertEquals("ev-4", ((Map<?, ?>) entries.get(0)).get("eventId"));
        // 有界：超容量后丢弃计数如实上报
        io.nop.devtools.gateway.intercept.InterceptAuditLog tiny =
                new io.nop.devtools.gateway.intercept.InterceptAuditLog(2);
        tiny.record("s", "a", "svc", "before:handler", "continue", null, 1L);
        tiny.record("s", "b", "svc", "before:handler", "continue", null, 1L);
        tiny.record("s", "c", "svc", "before:handler", "continue", null, 1L);
        Map<String, Object> bounded = tiny.query(10);
        assertEquals(2, ((List<?>) bounded.get("entries")).size());
        assertEquals(1L, ((Number) bounded.get("droppedAuditCount")).longValue());
    }

    @Test
    void methodsRequireDebugPermission() {
        DevToolsGatewayRuntime strict = new DevToolsGatewayRuntime(
                headers -> new TestUserContext("u2"),
                new AllowChecker(Set.of()),
                60_000L, 10, 3_000L, new SpanCorrelator(8, 16),
                new DevToolsVfsStore(tempDir.toFile()));
        try {
            MockWsSession conn = new MockWsSession();
            DevToolsGatewayHandler h = new DevToolsGatewayHandler(strict, conn);
            h.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s\","
                    + "\"user\":\"u2\"}}");
            @SuppressWarnings("unchecked")
            Map<String, Object> error = (Map<String, Object>) conn.lastFrame().get("error");
            assertEquals("nop.err.devtools.permission-denied", error.get("code"));
            assertNull(h.boundSession());
        } finally {
            strict.shutdown();
        }
    }

    @Test
    void storeDisabledFailsExplicitly() {
        DevToolsGatewayRuntime noStore = new DevToolsGatewayRuntime(
                headers -> new TestUserContext("u1"),
                new AllowChecker(Set.of(DevToolsPermissions.DEBUG)),
                60_000L, 10, 3_000L);
        try {
            MockWsSession conn = new MockWsSession();
            DevToolsGatewayHandler h = new DevToolsGatewayHandler(noStore, conn);
            h.onMessage("{\"id\":\"a1\",\"method\":\"session.attach\",\"params\":{\"sessionId\":\"s\","
                    + "\"permissions\":[\"devtools:debug\"],\"user\":\"u1\"}}");
            h.onMessage("{\"id\":\"g1\",\"method\":\"baseline.get\",\"params\":{\"key\":\"k\"}}");
            @SuppressWarnings("unchecked")
            Map<String, Object> error = (Map<String, Object>) conn.lastFrame().get("error");
            assertEquals("nop.err.devtools.store-disabled", error.get("code"));
        } finally {
            noStore.shutdown();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> result() {
        Map<String, Object> frame = connection.lastFrame();
        assertNotNull(frame.get("result"), "expected a result frame, got " + frame);
        assertFalse(frame.containsKey("error"));
        return (Map<String, Object>) frame.get("result");
    }

    @SuppressWarnings("unchecked")
    private String errorCode() {
        Map<String, Object> frame = connection.lastFrame();
        Map<String, Object> error = (Map<String, Object>) frame.get("error");
        assertNotNull(error, "expected an error frame, got " + frame);
        return (String) error.get("code");
    }

    private record AllowChecker(Set<String> allowed) implements IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, ISecurityContext context) {
            return allowed.contains(permission);
        }
    }
}
