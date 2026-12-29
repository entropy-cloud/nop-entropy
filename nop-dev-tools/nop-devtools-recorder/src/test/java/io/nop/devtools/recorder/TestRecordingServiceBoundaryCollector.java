/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.beans.ApiResponse;
import io.nop.devtools.gateway.correlate.SpanCorrelator;
import io.nop.devtools.gateway.ws.DevToolsGatewayRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务边界 span 归集（roadmap FT1.1 / plan 2603 Phase 1）：rpc/graphql 完成语自动
 * 归集进 {@code SpanCorrelator}（key = interactionId），含降级路径与故障隔离。
 */
class TestRecordingServiceBoundaryCollector {
    private RecordingSessionManager manager = new RecordingSessionManager();
    private DevToolsGatewayRuntime previousRuntime;
    private DevToolsGatewayRuntime runtime;

    @BeforeEach
    void setUp() {
        previousRuntime = DevToolsGatewayRuntime.instance();
        // Phase 2 拦截测试需要 modify/shortCircuit resolve（intercept-write 权限校验），
        // 故 runtime 必须装配放行 checker（null checker 在 resolve 写动作上 fail-closed）
        runtime = new DevToolsGatewayRuntime(null, new AllowChecker(ALL_PERMS), 60_000L, 256, 3_000L);
        DevToolsGatewayRuntime.installSingleton(runtime);
    }

    @AfterEach
    void tearDown() {
        runtime.spanCorrelator().clear();
        DevToolsGatewayRuntime.installSingleton(previousRuntime);
        manager.shutdown();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstSpan(String interactionId) {
        Map<String, Object> payload = DevToolsGatewayRuntime.instance().spanCorrelator().query(interactionId, 10);
        List<Map<String, Object>> spans = (List<Map<String, Object>>) payload.get("spans");
        assertEquals(1, spans.size(), "应恰好归集 1 条 span");
        return spans.get(0);
    }

    @Test
    void rpcBoundaryCollectsSpanWithCausalKeys() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-1", "req-9");
        stubs.installRpcMetadata("NopAuthUser__findPage", "findPage");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        ApiResponse<String> response = new ApiResponse<>();
        response.setStatus(0);
        logger.onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 5, response, null);

        Map<String, Object> span = firstSpan("it-1");
        assertEquals("NopAuthUser__findPage", span.get("service"));
        assertEquals("findPage", span.get("serviceMethod"));
        assertEquals("req-9", span.get("requestId"));
        assertEquals("it-1", span.get("interactionId"));
        assertNotNull(span.get("serverSeq"));
        assertNull(span.get("errorSummary"));
        Object duration = span.get("durationMs");
        assertTrue(duration instanceof Number && ((Number) duration).longValue() >= 0, "durationMs 应非负");
    }

    @Test
    void missingRequestIdIsAbsentNotFabricated() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-2", null);
        stubs.installRpcMetadata("Svc", "m");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 1, new ApiResponse<>(), null);

        Map<String, Object> span = firstSpan("it-2");
        // 无 nop-id 头时保持缺失，禁止以入口序/spanId 生成伪因果关系
        assertNull(span.get("requestId"));
    }

    @Test
    void missingRequestIdSkipsInterceptFramesInsteadOfSynthesizing() throws Exception {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        WsStub ws = attachWs("gw-1");
        register("Svc");

        GraphQLStubs stubs = new GraphQLStubs();
        stubs.installRecording(session, "it-no-req", null);
        stubs.installRpcMetadata("Svc", "m");

        new RecordingGraphQLLogger(manager).onRpcExecute(stubs.gqlContext,
                System.currentTimeMillis() - 1, new ApiResponse<>(), null);

        assertTrue(ws.outbound.isEmpty(), "no requestId means no intercept frame with fake eventId");
        assertNull(firstSpan("it-no-req").get("requestId"));
        assertTrue(session.entriesSnapshot().stream().noneMatch(e -> e.get("requestId") != null));
    }

    @Test
    void graphqlBoundaryCollectsOperationSpan() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-3", "req-3");
        stubs.installParsedRequest("TestQuery");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onGraphQLExecute(stubs.gqlContext, System.currentTimeMillis() - 1,
                new io.nop.api.core.beans.graphql.GraphQLResponseBean(), null);

        Map<String, Object> span = firstSpan("it-3");
        assertEquals("graphql", span.get("service"));
        assertEquals("TestQuery", span.get("serviceMethod"));
        assertEquals("req-3", span.get("requestId"));
    }

    @Test
    void errorSummaryCarriedIntoSpan() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-4", null);
        stubs.installRpcMetadata("Svc", "boom");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 1, null,
                new RuntimeException("biz exploded"));

        Map<String, Object> span = firstSpan("it-4");
        assertEquals("biz exploded", span.get("errorSummary"));
    }

    @Test
    void noInteractionIdMeansNoSpan() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, null, "req-5");
        stubs.installRpcMetadata("Svc", "m");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null);

        Map<String, Object> payload = runtime.spanCorrelator().query(null, 100);
        assertTrue(((List<?>) payload.get("spans")).isEmpty(), "无 interactionId 时不得归集 span");
    }

    @Test
    void noRuntimeSingletonMeansNoSpanAndNoFailure() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-6", null);
        stubs.installRpcMetadata("Svc", "m");
        DevToolsGatewayRuntime.installSingleton(null);

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        // runtime 未装配：零动作且不抛
        logger.onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null);
    }

    @Test
    void correlatorFailureIsIsolatedAndBusinessEntryStillRecorded() {
        // 构造 record 必抛的 SpanCorrelator：归集故障只静默丢弃，条目照常落会话
        SpanCorrelator throwing = new SpanCorrelator(256, 1024) {
            @Override
            public void record(String interactionId, Map<String, Object> span) {
                throw new IllegalStateException("simulated correlator failure");
            }
        };
        DevToolsGatewayRuntime failing = new DevToolsGatewayRuntime(null, null, 60_000L, 256, 3_000L,
                throwing, null);
        DevToolsGatewayRuntime.installSingleton(failing);

        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-7", null);
        stubs.installRpcMetadata("Svc", "m");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        ApiResponse<String> response = new ApiResponse<>();
        response.setStatus(0);
        logger.onRpcExecute(stubs.gqlContext, 1000L, response, null);

        // 业务归档条目不受归集故障影响
        List<Map<String, Object>> entries = session.entriesSnapshot();
        assertEquals("rpc-result", entries.get(entries.size() - 1).get("kind"));
        assertNotNull(response.getHeaders().get(RecordingConstants.HEADER_NOP_SERVER_SEQ));
    }

    @Test
    void interactionIdAndRequestIdLandInRecordingEntries() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-8", "req-8");
        stubs.installRpcMetadata("Svc", "m");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null);

        Map<String, Object> entry = session.entriesSnapshot().get(session.entriesSnapshot().size() - 1);
        assertEquals("it-8", entry.get("interactionId"));
        // requestId 记录在 http-request-start 入口帧（filter 采集），rpc 条目经 span 归集携带
        assertEquals("req-8", firstSpan("it-8").get("requestId"));
    }

    // ==== Phase 2：onServiceBoundary 拦截触发面织入 ====

    private static final Set<String> ALL_PERMS = Set.of(
            io.nop.devtools.gateway.auth.DevToolsPermissions.DEBUG,
            io.nop.devtools.gateway.auth.DevToolsPermissions.INTERCEPT_WRITE);

    private record AllowChecker(Set<String> allowed) implements io.nop.api.core.auth.IActionAuthChecker {
        @Override
        public boolean isPermitted(String permission, io.nop.api.core.auth.ISecurityContext context) {
            return allowed.contains(permission);
        }
    }

    /** ws 会话桩（recorder 测试集无 gateway MockWsSession，最小实现）。 */
    private static final class WsStub implements io.nop.graphql.core.ws.IWebSocketSession {
        final java.util.List<String> outbound = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public void sendMessage(String message) {
            outbound.add(message);
        }

        @Override
        public void close(short statusCode, String reason) {
            // no-op
        }

        @Override
        public boolean isClosed() {
            return false;
        }
    }

    private static io.nop.api.core.auth.IUserContext userCtx() {
        return (io.nop.api.core.auth.IUserContext) java.lang.reflect.Proxy.newProxyInstance(
                TestRecordingServiceBoundaryCollector.class.getClassLoader(),
                new Class<?>[]{io.nop.api.core.auth.IUserContext.class},
                (p, method, args) -> {
                    if (method.getName().equals("getUserId"))
                        return "u1";
                    return method.getReturnType() == boolean.class ? false : null;
                });
    }

    private WsStub attachWs(String gatewaySessionId) {
        WsStub ws = new WsStub();
        runtime.createSession(gatewaySessionId, ALL_PERMS, userCtx(), ws);
        return ws;
    }

    private static void awaitFrames(WsStub ws, int minCount) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (ws.outbound.size() < minCount && System.currentTimeMillis() < deadline)
            Thread.sleep(5);
    }

    private void register(String service) {
        runtime.interceptRegistry().register(service, Map.of());
    }

    /** 抽取既有条目后的 gaps/manual-intercept-applied 类条目数。 */
    private long countKind(LiveRecordingSession session, String kind) {
        return session.entriesSnapshot().stream().filter(e -> kind.equals(e.get("kind"))).count();
    }

    @Test
    void registeredRpcServiceDeliversAfterFrameAndRecordsModifyVerdict() throws Exception {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        WsStub ws = attachWs("gw-1");
        register("Svc");

        GraphQLStubs stubs = new GraphQLStubs();
        stubs.installRecording(session, "it-i1", "req-i1");
        stubs.installRpcMetadata("Svc", "m");

        Thread driver = new Thread(() -> new RecordingGraphQLLogger(manager)
                .onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 5, new ApiResponse<>(), null));
        driver.start();
        awaitFrames(ws, 1);
        assertEquals(1, ws.outbound.size(), "注册命中应恰好下发一条 intercept.frame");

        runtime.interceptEngine().resolve(runtime.sessionManager().require("gw-1"),
                "req-i1:after:handler", "modify",
                List.of(Map.of("op", "replace", "path", "code", "value", "PATCHED")), null);
        driver.join(5_000);

        List<Map<String, Object>> entries = session.entriesSnapshot();
        Map<String, Object> rpcEntry = entries.stream().filter(e -> "rpc-result".equals(e.get("kind")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, rpcEntry.get("intercepted"), "resolve 完成后条目应标 intercepted");

        Map<String, Object> applied = entries.stream().filter(e -> "manual-intercept-applied".equals(e.get("kind")))
                .findFirst().orElseThrow();
        assertEquals("MODIFIED", applied.get("outcome"));
        assertEquals("Svc", applied.get("service"));
        assertEquals("req-i1", applied.get("requestId"));
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) applied.get("payload");
        assertEquals("PATCHED", payload.get("code"), "patch 应落在录制观测面载荷上");
    }

    @Test
    void shortCircuitVerdictRecordedAsApplied() throws Exception {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        WsStub ws = attachWs("gw-1");
        register("Svc");

        GraphQLStubs stubs = new GraphQLStubs();
        stubs.installRecording(session, "it-i2", "req-i2");
        stubs.installRpcMetadata("Svc", "m");

        Thread driver = new Thread(() -> new RecordingGraphQLLogger(manager)
                .onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 1, new ApiResponse<>(), null));
        driver.start();
        awaitFrames(ws, 1);
        runtime.interceptEngine().resolve(runtime.sessionManager().require("gw-1"),
                "req-i2:after:handler", "shortCircuit", null, Map.of("short", true));
        driver.join(5_000);

        Map<String, Object> applied = session.entriesSnapshot().stream()
                .filter(e -> "manual-intercept-applied".equals(e.get("kind"))).findFirst().orElseThrow();
        assertEquals("SHORT_CIRCUIT", applied.get("outcome"));
    }

    @Test
    void continueVerdictMarksInterceptedWithoutAppliedEntry() throws Exception {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        WsStub ws = attachWs("gw-1");
        register("Svc");

        GraphQLStubs stubs = new GraphQLStubs();
        stubs.installRecording(session, "it-i3", "req-i3");
        stubs.installRpcMetadata("Svc", "m");

        Thread driver = new Thread(() -> new RecordingGraphQLLogger(manager)
                .onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null));
        driver.start();
        awaitFrames(ws, 1);
        runtime.interceptEngine().resolve(runtime.sessionManager().require("gw-1"),
                "req-i3:after:handler", "continue", null, null);
        driver.join(5_000);

        Map<String, Object> rpcEntry = session.entriesSnapshot().stream()
                .filter(e -> "rpc-result".equals(e.get("kind"))).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, rpcEntry.get("intercepted"));
        assertEquals(0, countKind(session, "manual-intercept-applied"), "continue 不落 applied 条目");
    }

    @Test
    void timeoutDegradedDoesNotMarkIntercepted() throws Exception {
        // 80ms 超时 runtime：降级自动 continue 必须不标 intercepted（如实语义）
        DevToolsGatewayRuntime fastTimeout = new DevToolsGatewayRuntime(
                h -> userCtx(), new AllowChecker(ALL_PERMS), 60_000L, 256, 80L);
        DevToolsGatewayRuntime.installSingleton(fastTimeout);
        try {
            LiveRecordingSession session = manager.create("gw-ft", "u1");
            WsStub ws = new WsStub();
            fastTimeout.createSession("gw-ft", ALL_PERMS, userCtx(), ws);
            fastTimeout.interceptRegistry().register("Svc", Map.of());

            GraphQLStubs stubs = new GraphQLStubs();
            stubs.installRecording(session, "it-i4", "req-i4");
            stubs.installRpcMetadata("Svc", "m");

            long start = System.currentTimeMillis();
            new RecordingGraphQLLogger(manager)
                    .onRpcExecute(stubs.gqlContext, start, new ApiResponse<>(), null);
            assertTrue(System.currentTimeMillis() - start >= 50, "命中注册的边界应等待 resolve 至超时");

            Map<String, Object> rpcEntry = session.entriesSnapshot().stream()
                    .filter(e -> "rpc-result".equals(e.get("kind"))).findFirst().orElseThrow();
            assertNull(rpcEntry.get("intercepted"), "降级 continue 不得标 intercepted");
            assertEquals(0, countKind(session, "manual-intercept-applied"));
            assertTrue(ws.outbound.stream().anyMatch(m -> m.contains("intercept.degraded")),
                    "超时应出站 intercept.degraded");
        } finally {
            DevToolsGatewayRuntime.installSingleton(runtime);
        }
    }

    @Test
    void noRegistrationMeansNoFrameNoMarker() {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        WsStub ws = attachWs("gw-1");

        GraphQLStubs stubs = new GraphQLStubs();
        stubs.installRecording(session, "it-i5", "req-i5");
        stubs.installRpcMetadata("Other", "m");

        long start = System.currentTimeMillis();
        new RecordingGraphQLLogger(manager).onRpcExecute(stubs.gqlContext, start, new ApiResponse<>(), null);
        assertTrue(System.currentTimeMillis() - start < 50, "无注册应一次匹配即返回");
        assertTrue(ws.outbound.isEmpty(), "无注册不得产生帧");
        Map<String, Object> rpcEntry = session.entriesSnapshot().stream()
                .filter(e -> "rpc-result".equals(e.get("kind"))).findFirst().orElseThrow();
        assertNull(rpcEntry.get("intercepted"));
    }

    @Test
    void noAttachedWsSessionMeansNoTrigger() throws Exception {
        // 注册存在但录制会话的 gateway 会话未 attach：解析失败按无拦截会话跳过
        LiveRecordingSession session = manager.create("gw-none", "u1");
        register("Svc");

        GraphQLStubs stubs = new GraphQLStubs();
        stubs.installRecording(session, "it-i6", "req-i6");
        stubs.installRpcMetadata("Svc", "m");

        new RecordingGraphQLLogger(manager).onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null);
        Map<String, Object> rpcEntry = session.entriesSnapshot().stream()
                .filter(e -> "rpc-result".equals(e.get("kind"))).findFirst().orElseThrow();
        assertNull(rpcEntry.get("intercepted"));
        assertEquals(0, countKind(session, "manual-intercept-applied"));
    }

    // ==== FT2.1（plan 2604）：runProxy 请求体捕获 ====

    @Test
    @SuppressWarnings("unchecked")
    void rpcProxyRequestBodyCapturedAndMasked() {
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-b1", "req-b1");
        stubs.installRpcMetadata("Svc", "save");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", "n1");
        data.put("password", "raw-pwd");
        stubs.installRpcRequest(io.nop.api.core.beans.ApiRequest.build(data));

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null);

        Map<String, Object> entry = session.entriesSnapshot().stream()
                .filter(e -> "rpc-result".equals(e.get("kind"))).findFirst().orElseThrow();
        Map<String, Object> body = (Map<String, Object>) entry.get("requestBody");
        assertEquals("n1", body.get("name"), "非敏感字段原样捕获");
        assertEquals("***", body.get("password"), "请求体敏感字段必须掩码");
    }

    @Test
    void rpcEntryCompleteWhenRequestBodyAttrMissing() {
        // 旧引擎/非代理入口：无 ATTR_RPC_REQUEST 时条目完整（requestBody 缺失），
        // 导出期由装配器统一登记 request-body-not-captured（logger 不重复登记）
        GraphQLStubs stubs = new GraphQLStubs();
        LiveRecordingSession session = manager.create("gw-1", "u1");
        stubs.installRecording(session, "it-b2", "req-b2");
        stubs.installRpcMetadata("Svc", "save");

        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
        logger.onRpcExecute(stubs.gqlContext, 1000L, new ApiResponse<>(), null);

        Map<String, Object> entry = session.entriesSnapshot().stream()
                .filter(e -> "rpc-result".equals(e.get("kind"))).findFirst().orElseThrow();
        assertNull(entry.get("requestBody"));
        assertEquals(0, countKind(session, "request-body-not-captured"), "logger 侧不重复登记装配器 gap");
    }

    // ==== Phase 3（FT1.3 Proof）：并发 span 归集 ====

    @Test
    void concurrentRequestsSpansCollectedAndIsolated() throws Exception {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);

        Thread[] drivers = new Thread[3];
        for (int i = 0; i < 3; i++) {
            final String interactionId = "it-c" + i;
            final String requestId = "req-c" + i;
            final String method = "m" + i;
            drivers[i] = new Thread(() -> {
                GraphQLStubs stubs = new GraphQLStubs();
                stubs.installRecording(session, interactionId, requestId);
                stubs.installRpcMetadata("Svc", method);
                logger.onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 1,
                        new ApiResponse<>(), null);
            });
            drivers[i].start();
        }
        for (Thread driver : drivers)
            driver.join(5_000);

        for (int i = 0; i < 3; i++) {
            Map<String, Object> span = firstSpan("it-c" + i);
            assertEquals("req-c" + i, span.get("requestId"), "不同 interactionId 不得串线");
            assertEquals("it-c" + i, span.get("interactionId"));
        }
        assertEquals(0, ((Number) runtime.spanCorrelator().query("it-c0", 10).get("droppedSpanCount")).intValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void boundedDropCountReportedFaithfully() {
        // 超限场景：每 interactionId 最多 2 条 span，第 3 条如实计入 droppedSpanCount
        SpanCorrelator tiny = new SpanCorrelator(2, 1024);
        DevToolsGatewayRuntime smallRuntime = new DevToolsGatewayRuntime(null,
                new AllowChecker(ALL_PERMS), 60_000L, 256, 3_000L, tiny, null);
        DevToolsGatewayRuntime.installSingleton(smallRuntime);
        try {
            LiveRecordingSession session = manager.create("gw-1", "u1");
            RecordingGraphQLLogger logger = new RecordingGraphQLLogger(manager);
            for (int i = 0; i < 3; i++) {
                GraphQLStubs stubs = new GraphQLStubs();
                stubs.installRecording(session, "it-drop", "req-d" + i);
                stubs.installRpcMetadata("Svc", "m");
                logger.onRpcExecute(stubs.gqlContext, System.currentTimeMillis() - 1,
                        new ApiResponse<>(), null);
            }
            Map<String, Object> payload = smallRuntime.spanCorrelator().query("it-drop", 10);
            assertEquals(2, ((List<?>) payload.get("spans")).size(), "超限后只保留上限条数");
            assertEquals(1, ((Number) payload.get("droppedSpanCount")).intValue(), "丢弃计数必须如实");
        } finally {
            DevToolsGatewayRuntime.installSingleton(runtime);
        }
    }
}
