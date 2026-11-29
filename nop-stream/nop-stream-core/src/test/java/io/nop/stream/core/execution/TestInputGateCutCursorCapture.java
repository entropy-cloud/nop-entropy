package io.nop.stream.core.execution;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.streamrecord.StreamElement;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-11-29 audit regression (plan 2026-11-29-1 Phase 2, WIP-1/OA-2): every
 * aligned-checkpoint completion path must capture the per-channel cut cursors,
 * not only the fully-received branch of {@code handleBarrierNonRecursive}.
 *
 * <p>Pre-fix, the channel-finish completion path
 * ({@code markFinishedChannel} → {@code emitCompletedAlignment}) and the
 * pending-emission drain completed checkpoints whose snapshots carried NO
 * {@code input-channel-cursors} entry — recovery then fell back to the
 * from-start replay (duplicate commit) or, with the source replay face
 * suppressed (RecoveryTailResumeSource), under-delivery. Both paths are
 * pinned here.
 */
class TestInputGateCutCursorCapture {

    /** Channel with a deterministic per-barrier transport cursor. */
    private static class CursorChannel extends InputChannel {
        private long cursor = -1L;
        private boolean finished;

        CursorChannel() {
            super(new ResultPartition(16));
        }

        void setCursor(long cursor) {
            this.cursor = cursor;
        }

        void finishChannel() {
            this.finished = true;
        }

        void deliverBarrier(long checkpointId) throws InterruptedException {
            getPartition().write(new CheckpointBarrier(checkpointId, 0, CheckpointType.CHECKPOINT));
        }

        @Override
        public long consumedMessageCursor(long barrierId) {
            return cursor;
        }

        @Override
        public boolean isFinished() {
            return finished;
        }
    }

    /**
     * Channel-finish completion path: a finished channel completes the
     * alignment via markFinishedChannel → emitCompletedAlignment — the emitted
     * barrier MUST carry captured cut cursors (pre-fix: null).
     */
    @Test
    void testFinishedChannelCompletionCapturesCursors() throws Exception {
        CursorChannel ch0 = new CursorChannel();
        CursorChannel ch1 = new CursorChannel();
        ch0.setCursor(4200L);
        ch1.setCursor(5100L);
        ch1.finishChannel();
        List<InputChannel> channels = Arrays.asList(ch0, ch1);
        InputGate gate = new InputGate(channels, null, true);

        ch0.deliverBarrier(7L);
        // ch1 never delivers a barrier (it is finished): the read loop's
        // markFinishedChannel path completes alignment for checkpoint 7.
        Optional<StreamElement> emitted = gate.read();
        assertTrue(emitted.isPresent(), "finished-channel path must emit the barrier");
        assertTrue(emitted.get().isCheckpointBarrier());

        Map<Integer, Long> cursors = gate.consumePendingChannelCursors();
        assertNotNull(cursors, "cut cursors must be captured on the finished-channel path");
        assertEquals(2, cursors.size());
        assertEquals(4200L, cursors.get(0));
        assertEquals(5100L, cursors.get(1));
    }

    /**
     * Pending-emission drain path: two alignments completed by the same
     * channel-finish event are emitted in id order across successive reads;
     * EACH emission must carry its own cut cursors (pre-fix: both null).
     */
    @Test
    void testPendingEmissionDrainCapturesCursors() throws Exception {
        CursorChannel ch0 = new CursorChannel();
        CursorChannel ch1 = new CursorChannel();
        ch0.setCursor(100L);
        ch1.setCursor(200L);
        ch1.finishChannel();
        List<InputChannel> channels = Arrays.asList(ch0, ch1);
        InputGate gate = new InputGate(channels, null, true);

        // Both barriers delivered by ch0 BEFORE ch1 is marked finished, so a
        // single markFinishedChannel call completes both alignments (7 then 8).
        ch0.deliverBarrier(7L);
        ch0.deliverBarrier(8L);
        ch1.finishChannel();

        Optional<StreamElement> first = gate.read();
        assertTrue(first.isPresent(), "first completed alignment emitted");
        Map<Integer, Long> cursorsFirst = gate.consumePendingChannelCursors();
        assertNotNull(cursorsFirst, "first emission carries cut cursors");
        assertEquals(7L, first.get().asCheckpointBarrier().getId());

        Optional<StreamElement> second = gate.read();
        assertTrue(second.isPresent(), "second alignment emitted from pending queue");
        Map<Integer, Long> cursorsSecond = gate.consumePendingChannelCursors();
        assertNotNull(cursorsSecond, "second emission (pending-emission drain) carries cut cursors");
        assertEquals(8L, second.get().asCheckpointBarrier().getId());
    }

    /**
     * Unaligned fallback: explicit documented NO-cursor semantics — the gate
     * must not expose stale/undefined cursors after a mode switch (the cut is
     * carried by the captured ChannelState instead).
     */
    @Test
    void testUnalignedFallbackDocumentsNoCursorSemantics() throws Exception {
        CursorChannel ch0 = new CursorChannel();
        CursorChannel ch1 = new CursorChannel();
        ch0.setCursor(300L);
        ch1.setCursor(400L);
        List<InputChannel> channels = Arrays.asList(ch0, ch1);
        long alignmentTimeout = 5000L;
        InputGate gate = new InputGate(channels, null, true, alignmentTimeout, true, 100L);

        ch0.deliverBarrier(9L);
        // ch1 never delivers: alignment stalls → unaligned fallback (threshold
        // small enough for the test window).
        // Drain with a deadline; the switch fires after the unaligned threshold.
        Optional<StreamElement> emitted = Optional.empty();
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            emitted = gate.read();
            if (emitted.isPresent()) {
                break;
            }
        }
        assertTrue(emitted.isPresent(), "unaligned fallback must emit the barrier");
        assertNull(gate.consumePendingChannelCursors(),
                "unaligned-fallback snapshot carries no cursors (documented semantics)");
        assertNotNull(gate.consumePendingChannelState(),
                "unaligned-fallback snapshot carries the in-flight ChannelState");
    }
}
