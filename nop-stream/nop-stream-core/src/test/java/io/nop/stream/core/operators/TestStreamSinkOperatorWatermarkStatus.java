package io.nop.stream.core.operators;

import io.nop.stream.core.streamrecord.watermark.WatermarkStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * Audit 2026-12-30 (data-plane finding 1): the SINK-role tail is the only chain
 * position whose {@code output} is legitimately null, and
 * {@link AbstractStreamOperator#processWatermarkStatus} forwards to it. An AR-9
 * idle status (withIdleness / markAsTemporarilyIdle) reaching a sink tail used to
 * crash the task with a bare NPE — the sink overrides processWatermark and
 * processBarrier but missed the status boundary. The override must absorb the
 * status (the InputGate idle-merge logic already consumed it).
 */
class TestStreamSinkOperatorWatermarkStatus {

    @Test
    void sinkTailAbsorbsIdleStatusWithoutNpe() {
        StreamSinkOperator<String> op = new StreamSinkOperator<>(value -> { });
        // output is null on a SINK tail (never wired); the pre-fix inherited
        // implementation NPEd here.
        assertDoesNotThrow(() -> op.processWatermarkStatus(WatermarkStatus.IDLE),
                "sink tail must absorb an idle watermark status without NPE");
    }

    @Test
    void sinkTailAbsorbsActiveStatusWithoutNpe() {
        StreamSinkOperator<String> op = new StreamSinkOperator<>(value -> { });
        assertDoesNotThrow(() -> op.processWatermarkStatus(WatermarkStatus.ACTIVE),
                "sink tail must absorb an active watermark status without NPE");
    }
}
