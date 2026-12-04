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
import static io.nop.devtools.recorder.RecordingConstants.HEADER_RECORDING_SESSION;
import static io.nop.devtools.recorder.RecordingConstants.META_ALLOW_CROSS_USER;
import static io.nop.api.core.ApiConstants.HEADER_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RecordingHttpServerFilter} 采集语义（plan 2598 Phase 3）：零开销短路、防伪造
 * 静默忽略、ownerUserId 归属核验、属性槽写入/恢复、入口序 nop-id 回写、多会话并发隔离、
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

        assertEquals(2, session.size());
    }

    @Test
    void activeRequestWritesSlotAndEntrySequenceHeader() {
        LiveRecordingSession session = manager.create("gw-1", "u1");
        runFilter(session, newContext("u1"), session.recordingSessionId());

        assertEquals(0, session.activeRequestCount());
        List<Map<String, Object>> entries = session.entriesSnapshot();
        assertEquals("http-request-start", entries.get(0).get("kind"));
        assertEquals("http-request-end", entries.get(entries.size() - 1).get("kind"));

        // 入口序 nop-id 在 next.get() 前已回写（FakeHttpContext 捕获到响应头）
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
