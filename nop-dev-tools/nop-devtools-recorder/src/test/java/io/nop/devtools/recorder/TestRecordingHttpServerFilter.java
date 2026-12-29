/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.context.BaseContext;
import io.nop.api.core.context.IContext;
import io.nop.api.core.util.IOrdered;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_INTERACTION_ID;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_NOP_ID;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_CLIENT_SEQ;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_INTERACTION_ID;
import static io.nop.devtools.recorder.RecordingConstants.HEADER_RECORDING_SESSION;
import static io.nop.devtools.recorder.RecordingConstants.META_ALLOW_CROSS_USER;
import static io.nop.api.core.ApiConstants.HEADER_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RecordingHttpServerFilter} 采集语义（plan 2598 Phase 3）：零开销短路、防伪造
 * 静默忽略、ownerUserId 归属核验、属性槽写入/恢复、不回写 nop-id、多会话并发隔离、
 * 请求头脱敏。
 */
class TestRecordingHttpServerFilter {
    private RecordingSessionManager manager = new RecordingSessionManager();

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    private IContext newContext(String userId) {
        BaseContext ctx = new BaseContext();
        ctx.setUserId(userId);
        return ctx;
    }

    private void runFilter(LiveRecordingSession session, IContext ctx, String claimedSessionId) {
        runFilter(session, ctx, claimedSessionId, true);
    }

    private void runFilter(LiveRecordingSession session, IContext ctx, String claimedSessionId,
                           boolean expectAttached) {
        FakeHttpContext http = new FakeHttpContext();
        http.context = ctx;
        if (claimedSessionId != null)
            http.headers.put(HEADER_RECORDING_SESSION, claimedSessionId);

        RecordingHttpServerFilter filter = new RecordingHttpServerFilter(manager);
        boolean[] nextCalled = {false};
        filter.filterAsync(http, () -> {
            nextCalled[0] = true;
            // 请求内属性槽可见性
            Object value = ctx.getAttribute(ATTR_RECORDING_CONTEXT);
            if (expectAttached) {
                assertTrue(value instanceof RecordingContext);
                assertEquals(session.recordingSessionId(), ((RecordingContext) value).recordingSessionId());
            } else {
                assertNull(value);
            }
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().join();
        assertTrue(nextCalled[0]);
    }

    @Test
    void zeroOverheadShortCircuitWhenNoActiveSession() {
        IContext ctx = newContext("u1");
        FakeHttpContext http = new FakeHttpContext();
        http.context = ctx;
        http.headers.put(HEADER_RECORDING_SESSION, "not-exists");

        RecordingHttpServerFilter filter = new RecordingHttpServerFilter(manager);
        filter.filterAsync(http, () -> CompletableFuture.completedFuture(null)).toCompletableFuture().join();

        assertNull(ctx.getAttribute(ATTR_RECORDING_CONTEXT));
        assertFalse(http.responseHeaders.containsKey(HEADER_NOP_ID));
    }

    @Test
    void forgedSessionHeaderIsSilentlyIgnored() {
        IContext ctx = newContext("u1");
        runFilter(null, ctx, "forged-session-id", false);
        assertNull(ctx.getAttribute(ATTR_RECORDING_CONTEXT));
    }

    @Test
    void ownerMismatchIsSilentlyIgnored() {
        LiveRecordingSession session = manager.create("gw-1", "owner-a");
        runFilter(session, newContext("owner-b"), session.recordingSessionId(), false);

        assertEquals(0, session.activeRequestCount());
        assertEquals(0, session.size());
    }

    @Test
    void allowCrossUserMetadataAcceptsOtherUser() {
        LiveRecordingSession session = manager.create("gw-1", "owner-a");
        session.setMetadata(META_ALLOW_CROSS_USER, true);
        runFilter(session, newContext("owner-b"), session.recordingSessionId());

        // R2.3（plan 2717）：start + body（post-handler 捕获）+ end = 3 条目
        assertEquals(3, session.size());
    }

    @Test
    void clientSeqHeaderPopulatesContextAndEntry() {
        LiveRecordingSession session = manager.create("gw-cs", "u1");
        FakeHttpContext http = new FakeHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());
        http.headers.put(HEADER_CLIENT_SEQ, "7");
        http.headers.put(HEADER_INTERACTION_ID, "it-42");
        java.util.concurrent.atomic.AtomicReference<RecordingContext> attached =
                new java.util.concurrent.atomic.AtomicReference<>();
        new RecordingHttpServerFilter(manager)
                .filterAsync(http, () -> {
                    attached.set((RecordingContext) http.context.getAttribute(ATTR_RECORDING_CONTEXT));
                    return CompletableFuture.completedFuture(null);
                })
                .toCompletableFuture().join();

        // R2.2（plan 2716）：nop-client-seq 从未消费 → 服务端消费 Fix
        assertEquals(Long.valueOf(7), attached.get().clientSeq());
        List<Map<String, Object>> entries = session.entriesSnapshot();
        assertEquals(Long.valueOf(7), Long.valueOf(String.valueOf(entries.get(0).get("clientSeq"))));
        assertEquals("it-42", entries.get(0).get("interactionId"));
    }

    @Test
    void activeRequestWritesSlotButNeverOverwritesResponseNopId() {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        FakeHttpContext http = new FakeHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());
        new RecordingHttpServerFilter(manager)
                .filterAsync(http, () -> CompletableFuture.completedFuture(null))
                .toCompletableFuture().join();

        assertEquals(0, session.activeRequestCount());
        List<Map<String, Object>> entries = session.entriesSnapshot();
        assertEquals("http-request-start", entries.get(0).get("kind"));
        assertEquals("http-request-end", entries.get(entries.size() - 1).get("kind"));

        // nop-id 是入站 requestId，不是响应头；录制层不得用入口序覆盖/回写。
        assertFalse(http.responseHeaders.containsKey(HEADER_NOP_ID));
        // 验证 serverSeq 单调
        long first = (Long) entries.get(0).get("serverSeq");
        long last = (Long) entries.get(entries.size() - 1).get("serverSeq");
        assertTrue(last > first);
    }

    @Test
    void concurrentSessionsAreIsolatedPerRequest() {
        LiveRecordingSession s1 = manager.create("gw-1", "u1");
        LiveRecordingSession s2 = manager.create("gw-2", "u2");

        runFilter(s1, newContext("u1"), s1.recordingSessionId());
        runFilter(s2, newContext("u2"), s2.recordingSessionId());

        for (Map<String, Object> entry : s1.entriesSnapshot())
            assertEquals(s1.recordingSessionId(), entry.get("recordingSessionId"));
        for (Map<String, Object> entry : s2.entriesSnapshot())
            assertEquals(s2.recordingSessionId(), entry.get("recordingSessionId"));
    }

    @Test
    void sensitiveHeadersAreMasked() {
        Map<String, Object> masked = RecordingHttpServerFilter.maskHeaders(Map.of(
                "Authorization", "Bearer secret",
                "cookie", "sid=123",
                "x-requested-with", "xhr"));
        assertEquals("***", masked.get("Authorization"));
        assertEquals("***", masked.get("cookie"));
        assertEquals("xhr", masked.get("x-requested-with"));
    }

    @Test
    void sealedSessionHeaderIsIgnored() {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        manager.stop(session.recordingSessionId());
        runFilter(session, newContext("u1"), session.recordingSessionId(), false);
        assertEquals(0, session.activeRequestCount());
    }

    @Test
    void orderIsSysSegmentAfterAuthFilter() {
        assertEquals(IOrdered.NORMAL_PRIORITY - 50, new RecordingHttpServerFilter(manager).order());
    }

    /** FT1.1：因果键（nop-interaction-id / nop-id）解析进 RecordingContext 与入口条目。 */
    @Test
    void causalKeysParsedIntoRecordingContextAndEntry() {
        LiveRecordingSession session = manager.create("gw-ck", "u1");
        FakeHttpContext http = new FakeHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());
        http.headers.put(HEADER_INTERACTION_ID, "it-ck");
        http.headers.put(HEADER_ID, "req-ck");

        RecordingHttpServerFilter filter = new RecordingHttpServerFilter(manager);
        RecordingContext[] seen = new RecordingContext[1];
        filter.filterAsync(http, () -> {
            seen[0] = (RecordingContext) http.context.getAttribute(ATTR_RECORDING_CONTEXT);
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().join();

        assertEquals("it-ck", seen[0].interactionId());
        assertEquals("req-ck", seen[0].requestId());

        Map<String, Object> entry = session.entriesSnapshot().get(0);
        assertEquals("http-request-start", entry.get("kind"));
        assertEquals("it-ck", entry.get("interactionId"));
        assertEquals("req-ck", entry.get("requestId"));
    }

    // ==== FT2.2（plan 2604）：http-raw 请求体捕获 ====

    /** 类名含 Vertx 的桩（auto 模式能力探测命中路径）。 */
    static class FakeVertxHttpContext extends FakeHttpContext {
    }

    private RecordingHttpServerFilter forcedModeFilter(RecordingSessionManager manager) {
        return new RecordingHttpServerFilter(manager) {
            @Override
            protected String httpRawCaptureMode() {
                return "on";
            }
        };
    }

    private static String lastEntryBody(LiveRecordingSession session) {
        // R2.3（plan 2717）：body 捕获移到 finish()——独立 http-request-body 条目
        Map<String, Object> entry = session.entriesSnapshot().stream()
                .filter(e -> "http-request-body".equals(e.get("kind"))).findFirst().orElseThrow();
        return String.valueOf(entry.get("requestBody"));
    }

    @Test
    void bufferedBodyCapturedAndMasked() {
        LiveRecordingSession session = manager.create("gw-b1", "u1");
        FakeVertxHttpContext http = new FakeVertxHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());
        http.requestBodyText = "{\"password\":\"raw\",\"name\":\"n\"}";

        RecordingHttpServerFilter filter = new RecordingHttpServerFilter(manager);
        filter.filterAsync(http, () -> CompletableFuture.completedFuture(null))
                .toCompletableFuture().join();

        String body = lastEntryBody(session);
        assertTrue(body.contains("***"), "敏感字段必须掩码, got " + body);
        assertTrue(body.contains("n"), "非敏感内容保留");
    }

    @Test
    void unbufferedStreamNeverReadAndGapRegistered() {
        LiveRecordingSession session = manager.create("gw-b2", "u1");
        FakeHttpContext http = new FakeHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());
        // requestBodyText == null → getRequestBody 抛 UnsupportedOperationException（一次性流模拟）

        RecordingHttpServerFilter filter = new RecordingHttpServerFilter(manager);
        boolean[] businessRan = new boolean[1];
        filter.filterAsync(http, () -> {
            businessRan[0] = true;
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().join();

        assertTrue(businessRan[0], "不可缓冲路径下游业务必须照常执行（不可消费流红线）");
        Map<String, Object> entry = session.entriesSnapshot().stream()
                .filter(e -> "http-request-start".equals(e.get("kind"))).findFirst().orElseThrow();
        assertNull(entry.get("requestBody"), "未读取体时不得伪造 requestBody");
        assertEquals("request-body-stream-not-buffered-by-container", entry.get("requestBodyCaptureGap"),
                "未捕获体必须登记 requestBodyCaptureGap");
    }

    @Test
    void oversizeBodyTruncatedWithGap() {
        LiveRecordingSession session = manager.create("gw-b3", "u1");
        FakeVertxHttpContext http = new FakeVertxHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());
        http.requestBodyText = "x".repeat(200_000);

        RecordingHttpServerFilter filter = forcedModeFilter(manager);
        filter.filterAsync(http, () -> CompletableFuture.completedFuture(null))
                .toCompletableFuture().join();

        String body = lastEntryBody(session);
        assertTrue(body.length() < 200_000, "超长体必须截断");
        Map<String, Object> bodyEntry = session.entriesSnapshot().stream()
                .filter(e -> "http-request-body".equals(e.get("kind"))).findFirst().orElseThrow();
        assertEquals("http-raw-body-truncated", bodyEntry.get("requestBodyCaptureGap"),
                "截断必须在 body 条目登记 requestBodyCaptureGap");
    }

    @Test
    void pendingAsyncBodyMustNotBlockFilterThread() throws Exception {
        // R2.2（plan 2716 / ISS-0002）：body future 未完成时 syncGet 会 park vert.x
        // IO 线程（真宿主随机挂死）——filter 必须非阻塞降级并登记 captureGap。
        LiveRecordingSession session = manager.create("gw-pending", "u1");
        FakeVertxHttpContext http = new FakeVertxHttpContext() {
            @Override
            public io.nop.http.api.server.IAsyncBody getRequestBody() {
                return new io.nop.http.api.server.IAsyncBody() {
                    @Override
                    public java.util.concurrent.CompletionStage<String> getTextAsync() {
                        return new java.util.concurrent.CompletableFuture<>(); // 永不完成
                    }
                };
            }
        };
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());

        RecordingHttpServerFilter filter = forcedModeFilter(manager);
        boolean[] businessRan = new boolean[1];
        // 1s 超时守护：若 filter 阻塞在 IO 线程 syncGet，join 将超时失败
        filter.filterAsync(http, () -> {
            businessRan[0] = true;
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().get(1, java.util.concurrent.TimeUnit.SECONDS);

        assertTrue(businessRan[0], "非阻塞降级后业务必须继续");
        assertTrue(session.entriesSnapshot().stream()
                .anyMatch(e -> "http-raw-body-pending".equals(e.get("kind"))),
                "pending body 必须登记 http-raw-body-pending warn gap");
        assertTrue(session.entriesSnapshot().stream()
                .noneMatch(e -> "http-request-body".equals(e.get("kind"))),
                "pending body 不得产出 body 条目");
    }

    @Test
    void captureFailureDegradesWithoutBreakingBusiness() {
        LiveRecordingSession session = manager.create("gw-b4", "u1");
        FakeVertxHttpContext http = new FakeVertxHttpContext() {
            @Override
            public io.nop.http.api.server.IAsyncBody getRequestBody() {
                throw new IllegalStateException("simulated container failure");
            }
        };
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());

        RecordingHttpServerFilter filter = forcedModeFilter(manager);
        boolean[] businessRan = new boolean[1];
        filter.filterAsync(http, () -> {
            businessRan[0] = true;
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().join();

        assertTrue(businessRan[0], "捕获故障不得中断业务（故障隔离红线）");
        Map<String, Object> entry = session.entriesSnapshot().stream()
                .filter(e -> "http-request-start".equals(e.get("kind"))).findFirst().orElseThrow();
        assertTrue(session.entriesSnapshot().stream()
                .anyMatch(e -> "http-raw-body-capture-failed".equals(e.get("kind"))),
                "捕获故障必须登记 http-raw-body-capture-failed warn gap");
    }

    /** FT1.1：因果键头缺失时 RecordingContext 字段为 null（不凭空造键）。 */
    @Test
    void missingCausalKeysYieldNullFields() {
        LiveRecordingSession session = manager.create("gw-ck2", "u1");
        FakeHttpContext http = new FakeHttpContext();
        http.context = newContext("u1");
        http.headers.put(HEADER_RECORDING_SESSION, session.recordingSessionId());

        RecordingHttpServerFilter filter = new RecordingHttpServerFilter(manager);
        RecordingContext[] seen = new RecordingContext[1];
        filter.filterAsync(http, () -> {
            seen[0] = (RecordingContext) http.context.getAttribute(ATTR_RECORDING_CONTEXT);
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().join();

        assertNull(seen[0].interactionId());
        assertNull(seen[0].requestId());
    }
}
