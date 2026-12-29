/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 网关 SPI 默认实现测试：控制面委派 + 导出未实现时显式抛错（禁止空实现）。
 */
class TestRecordingGatewaySpi {
    private final RecordingSessionManager manager = new RecordingSessionManager();
    private final RecordingGatewaySpi spi = new RecordingGatewaySpi(manager);

    @AfterEach
    void tearDown() {
        manager.shutdown();
    }

    @Test
    void startMarkStatusStopDelegate() {
        String id = spi.start("gw-1", "u1", Map.of("profile", "smoke"));
        spi.mark(id, "step-1", Map.of());
        Map<String, Object> status = spi.status(id);
        assertEquals("ACTIVE", status.get("state"));
        assertEquals(1L, ((Number) status.get("currentSeq")).longValue());

        Map<String, Object> stopped = spi.stop(id);
        assertEquals("SEALED", stopped.get("state"));
    }

    @Test
    void exportWithoutExporterConfiguredFailsExplicitly() {
        String id = spi.start("gw-1", "u1", Map.of());
        // Phase 4 起：未装配导出器时显式 unsupported（NopException），不静默成功
        io.nop.api.core.exceptions.NopException error = assertThrows(
                io.nop.api.core.exceptions.NopException.class,
                () -> spi.export(id, Map.of()));
        assertTrue(error.getErrorCode() != null);
    }

    @Test
    void abortAndSessionEndedDelegate() {
        String id = spi.start("gw-1", "u1", Map.of());
        spi.abort(id, "user");
        // T-4d：ABORTED 终态从会话表移除（fail-closed：后续 require 显式 not-found）
        assertThrows(io.nop.api.core.exceptions.NopException.class, () -> manager.require(id));
        assertEquals(0, manager.activeSessionCount());
    }

    // ==== FT4.2/FT4.3（plan 2606）：appendClientEntries 会话合并 ====

    private java.util.List<Map<String, Object>> entries(String... labels) {
        java.util.List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (String label : labels) {
            Map<String, Object> e = new java.util.LinkedHashMap<>();
            e.put("kind", "client-action");
            e.put("label", label);
            out.add(e);
        }
        return out;
    }

    @Test
    void appendClientEntriesMergesWithFrontendSourceAndMonotonicSeq() {
        String id = spi.start("gw-m", "u1", Map.of());
        Map<String, Object> result = spi.appendClientEntries("gw-m", "u1", entries("a", "b"));

        assertEquals(2, ((Number) result.get("acceptedCount")).intValue());
        List<Map<String, Object>> all = manager.require(id).entriesSnapshot();
        long frontend = all.stream().filter(e -> "frontend".equals(e.get("source"))).count();
        assertEquals(2, frontend, "条目必须标 source=frontend");
        long seqA = ((Number) all.stream().filter(e -> "a".equals(e.get("label"))).findFirst()
                .orElseThrow().get("serverSeq")).longValue();
        long seqB = ((Number) all.stream().filter(e -> "b".equals(e.get("label"))).findFirst()
                .orElseThrow().get("serverSeq")).longValue();
        assertTrue(seqB > seqA, "serverSeq 会话内单调");
        assertEquals(((Number) result.get("lastServerSeq")).longValue(),
                ((Number) manager.require(id).currentSeq()).longValue(), "lastServerSeq 必须如实");
    }

    @Test
    void appendClientEntriesWrongOwnerFailsClosedWithoutCrossUser() {
        spi.start("gw-o", "owner", Map.of());
        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> spi.appendClientEntries("gw-o", "attacker", entries("x")));
        // 会话声明 cross-user 后放行
        String id = spi.start("gw-o2", "owner", Map.of());
        manager.require(id).setMetadata(RecordingConstants.META_ALLOW_CROSS_USER, true);
        Map<String, Object> result = spi.appendClientEntries("gw-o2", "attacker", entries("y"));
        assertEquals(1, ((Number) result.get("acceptedCount")).intValue());
    }

    @Test
    void appendClientEntriesNoActiveSessionFailsExplicitly() {
        spi.start("gw-n", "u1", Map.of());
        spi.stop(manager.snapshot().keySet().iterator().next().toString());
        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> spi.appendClientEntries("gw-n", "u1", entries("x")));
        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> spi.appendClientEntries("gw-none", "u1", entries("x")));
    }

    @Test
    void appendClientEntriesEmptyPayloadFailsExplicitly() {
        spi.start("gw-e", "u1", Map.of());
        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> spi.appendClientEntries("gw-e", "u1", java.util.List.of()));
    }
    @Test
    void resumeOnNonGraceStateFailsExplicitly() {
        // R2.2（plan 2716 / 真宿主演练发现）：ACTIVE→ACTIVE 静默重绑 = 会话劫持面；
        // resume 必须仅接受 GRACE（FT4.4 契约）。
        LiveRecordingSession session = manager.create("gw-resume-neg", "u1");
        io.nop.devtools.gateway.spi.IRecordingGatewaySpi spi = new RecordingGatewaySpi(manager);
        assertThrows(io.nop.api.core.exceptions.NopException.class,
                () -> spi.resume(session.recordingSessionId(), "other-gw"));
    }

}
