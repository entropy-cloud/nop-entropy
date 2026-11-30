package io.nop.stream.core.checkpoint;

import io.nop.stream.core.execution.InputChannel;
import io.nop.stream.core.execution.ResultPartition;
import io.nop.stream.core.streamrecord.StreamElement;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 43, Phase 2: channel-state capture + persistence unit tests.
 *
 * <p>Verifies {@link InputChannel#captureInFlightData(boolean)} per-channel
 * semantics, {@link ChannelState} JSON round-trip, and {@link TaskEpochSnapshot}
 * backward compatibility (existing aligned snapshots without channel state must
 * still deserialize).
 */
class TestChannelStateCapture {

    /**
     * AR-1 fix regression pin (2026-12-01 audit): capture from a non-aligned
     * channel (barrierReceived=false) is NON-destructive — the records are
     * COPIED into the snapshot and remain in the live buffer for the read path.
     * The previous behavior (drain) silently dropped in-flight records during
     * normal operation after an unaligned switch.
     */
    @Test
    void testCaptureCopiesBufferedForNonAlignedChannelAndKeepsLive() throws Exception {
        ResultPartition partition = new ResultPartition();
        partition.write(new StreamRecord<>("a"));
        partition.write(new StreamRecord<>("b"));
        InputChannel channel = new InputChannel(partition);

        List<StreamElement> captured = channel.captureInFlightData(false);

        assertEquals(2, captured.size(), "Snapshot must contain the buffered records");
        assertEquals("a", captured.get(0).asRecord().getValue());
        assertEquals("b", captured.get(1).asRecord().getValue());
        // Copy, not drain: the live buffer still holds them.
        List<StreamElement> live = partition.drainBufferedElements();
        assertEquals(2, live.size(),
                "capture must NOT remove records from the live buffer (copy, not drain) — AR-1");
        assertEquals("a", live.get(0).asRecord().getValue());
    }

    /**
     * AR-1 fix regression pin: for an aligned channel (barrierReceived=true)
     * every buffered record is post-barrier (next epoch) — capture NOTHING.
     * The old behavior captured them into the wrong epoch's snapshot.
     */
    @Test
    void testCaptureNothingForAlignedChannel() throws Exception {
        ResultPartition partition = new ResultPartition();
        // Simulate post-barrier records (barrier already read out by InputGate).
        partition.write(new StreamRecord<>("post1"));
        partition.write(new StreamRecord<>("post2"));
        InputChannel channel = new InputChannel(partition);

        List<StreamElement> captured = channel.captureInFlightData(true);

        assertTrue(captured.isEmpty(), "Aligned channel must capture nothing (post-barrier records stay live)");
        // The records remain live for the next epoch.
        assertEquals(2, partition.drainBufferedElements().size(),
                "Post-barrier records must remain in the live buffer");
    }

    /**
     * Capture excludes the end-of-stream sentinel (it is a terminal signal, not data).
     */
    @Test
    void testCaptureExcludesEndOfStreamSentinel() throws Exception {
        ResultPartition partition = new ResultPartition();
        partition.write(new StreamRecord<>("x"));
        partition.close(); // places EOS sentinel
        InputChannel channel = new InputChannel(partition);

        List<StreamElement> captured = channel.captureInFlightData(false);
        assertEquals(1, captured.size(), "EOS sentinel must NOT be captured as data");
        assertEquals("x", captured.get(0).asRecord().getValue());
        // AR-1: copy semantics — the record (and sentinel) stay in the live buffer.
        assertEquals(1, partition.drainBufferedElements().size(),
                "Snapshot must not consume the live buffer");
    }

    /**
     * ChannelState round-trips through its serializable form: records (with type
     * info), barriers, and watermarks survive encode → JSON-like map → decode.
     */
    @Test
    void testChannelStateSerializableRoundTrip() {
        ChannelState original = new ChannelState();
        original.putRecords(0, Arrays.asList(
                new StreamRecord<>("hello"),
                new Watermark(42L)
        ));
        original.putRecords(2, Arrays.asList(
                new StreamRecord<>(99)
        ));

        Map<String, Object> form = original.toSerializableForm();
        assertNotNull(form);
        ChannelState restored = ChannelState.fromSerializableForm(form);

        assertEquals(3, restored.getTotalRecordCount());
        List<StreamElement> ch0 = restored.getRecords(0);
        assertEquals(2, ch0.size());
        assertTrue(ch0.get(0).isRecord());
        assertEquals("hello", ch0.get(0).asRecord().getValue());
        assertTrue(ch0.get(1).isWatermark());
        assertEquals(42L, ch0.get(1).asWatermark().getTimestamp());

        List<StreamElement> ch2 = restored.getRecords(2);
        assertEquals(1, ch2.size());
        assertEquals(99, ch2.get(0).asRecord().getValue());
    }

    /**
     * Empty channel state yields null serializable form (compact for aligned
     * checkpoints). fromSerializableForm(null) yields an empty state.
     */
    @Test
    void testEmptyChannelStateSerializableIsNullAndBackwardCompatible() {
        ChannelState empty = new ChannelState();
        assertNull(empty.toSerializableForm(), "Empty state should serialize to null");
        assertTrue(ChannelState.fromSerializableForm(null).isEmpty());
        assertTrue(ChannelState.fromSerializableForm(new java.util.HashMap<>()).isEmpty());
    }

    /**
     * TaskEpochSnapshot carries channel state, and a snapshot WITH channel state
     * plus one WITHOUT are both constructible — backward compatible.
     */
    @Test
    void testTaskEpochSnapshotCarriesChannelState() {
        TaskLocation loc = new TaskLocation("job", "pipe", "v", 0);

        // Without channel state (aligned checkpoint).
        TaskEpochSnapshot withoutCs = new TaskEpochSnapshot(loc, 1L);
        assertNull(withoutCs.getChannelState(), "Aligned snapshot has null channel state");

        // With channel state (unaligned checkpoint).
        ChannelState cs = new ChannelState();
        cs.putRecords(1, Arrays.asList(new StreamRecord<>("in-flight")));
        TaskEpochSnapshot withCs = new TaskEpochSnapshot(loc, 1L);
        withCs.setChannelState(cs);

        assertNotNull(withCs.getChannelState());
        assertEquals(1, withCs.getChannelState().getRecords(1).size());
        assertNotSame(withoutCs, withCs);
    }

    /**
     * HG-01 (2026-08-14): side-output elements survive the checkpoint snapshot round-trip —
     * the envelope field-enumeration layer (envelopeToMap/mapToEnvelope) must carry
     * outputTagId; fixing only the codec call sites (ChannelState:145/:193) would lose the
     * tag on restore.
     */
    @Test
    void testSideOutputElementRoundTripPreservesTagId() {
        ChannelState original = new ChannelState();
        original.putRecords(0, Arrays.asList(
                new io.nop.stream.core.streamrecord.SideOutputElement("side-tag-ckpt",
                        new StreamRecord<>("side-in-flight", 7L))
        ));

        Map<String, Object> form = original.toSerializableForm();
        ChannelState restored = ChannelState.fromSerializableForm(form);

        List<StreamElement> ch0 = restored.getRecords(0);
        assertEquals(1, ch0.size());
        assertTrue(ch0.get(0).isSideOutput());
        io.nop.stream.core.streamrecord.SideOutputElement side = ch0.get(0).asSideOutput();
        assertEquals("side-tag-ckpt", side.getOutputTagId(), "outputTagId must survive snapshot round-trip");
        assertEquals("side-in-flight", side.getRecord().getValue());
        assertEquals(7L, side.getRecord().getTimestamp());
    }
}
