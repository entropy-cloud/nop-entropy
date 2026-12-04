/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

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
        assertEquals(RecordingState.ABORTED, manager.require(id).state());
    }
}
