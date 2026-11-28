/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.correlate;

import io.nop.devtools.gateway.auth.DevToolsPermissions;
import io.nop.devtools.gateway.ws.DevToolsSession;
import io.nop.devtools.gateway.ws.MockWsSession;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** plan 2597 Phase 2：span 记录 / interactionId 过滤 / 溢出丢弃计数 / 会话推送。 */
class TestTraceCorrelator {
    private DevToolsSession sessionWith(MockWsSession ws) {
        return new DevToolsSession("s1",
                Set.of(DevToolsPermissions.DEBUG, DevToolsPermissions.INTERCEPT_WRITE), 30_000L, 4, ws);
    }

    @Test
    void recordsAndFiltersByInteractionId() {
        TraceCorrelator correlator = new TraceCorrelator(10);
        MockWsSession ws = new MockWsSession();
        DevToolsSession session = sessionWith(ws);
        correlator.recordSpan(session, "t1", "svc/a", 5L, null, false);
        correlator.recordSpan(session, "t2", "svc/b", 7L, null, false);

        assertEquals(2, ((List<?>) correlator.snapshot(null).get("spans")).size());
        List<?> t1 = (List<?>) correlator.snapshot("t1").get("spans");
        assertEquals(1, t1.size());
        assertEquals("svc/a", ((Map<?, ?>) t1.get(0)).get("service"));
        assertEquals(0L, correlator.snapshot("t1").get("droppedSpanCount"));
        // 增量推送
        assertEquals(2, ws.outbound.size());
        assertEquals(TraceCorrelator.EVENT_CORRELATE_SPAN,
                io.nop.core.lang.json.JsonTool.parseMap(ws.lastMessage()).get("event"));
    }

    @Test
    void recordsErrorAndDegraded() {
        TraceCorrelator correlator = new TraceCorrelator(10);
        correlator.recordSpan(null, "t1", "svc/x", 3L, new IllegalStateException("boom"), true);
        Map<?, ?> span = (Map<?, ?>) ((List<?>) correlator.snapshot("t1").get("spans")).get(0);
        assertEquals(Boolean.TRUE, span.get("degraded"));
        assertEquals("java.lang.IllegalStateException", ((Map<?, ?>) span.get("error")).get("type"));
        assertEquals("boom", ((Map<?, ?>) span.get("error")).get("message"));
    }

    @Test
    void ringOverflowDropsOldest() {
        TraceCorrelator correlator = new TraceCorrelator(3);
        for (int i = 0; i < 5; i++)
            correlator.recordSpan(null, "t" + i, "svc", 1L, null, false);
        assertEquals(3, correlator.size());
        assertEquals(2L, correlator.droppedCount());
        List<?> spans = (List<?>) correlator.snapshot(null).get("spans");
        assertEquals("t2", ((Map<?, ?>) spans.get(0)).get("interactionId")); // 最旧两条被丢弃
        assertNull(((Map<?, ?>) spans.get(0)).get("error"));
    }
}
