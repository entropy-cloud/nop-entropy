package io.nop.stream.core.execution;

import io.nop.stream.core.checkpoint.ChannelState;
import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.streamrecord.StreamElement;
import io.nop.stream.core.streamrecord.StreamRecord;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-1 regression pins (2026-12-01 audit, plan 2597 Phase 1).
 *
 * <p>The adjudicated P0 had three faces: (1) destructive drain of live queues
 * during an unaligned switch silently dropped in-flight records in normal
 * operation; (2) a late barrier on a non-aligned channel re-opened a spurious
 * alignment for the already-emitted epoch (deadlock until alignment timeout);
 * (3) post-barrier records on aligned channels were captured into the wrong
 * epoch's snapshot. These tests verify the fixed semantics — mutation note:
 * reverting {@code InputGate#switchToUnalignedAndEmit} to destructive drain /
 * missing {@code lastAcceptedBarrierIds} advancement must turn these red.
 */
class TestUnalignedSwitchDataLossRegression {

    /**
     * Pin 1 — non-destructive capture: a pre-barrier record buffered on the
     * stalled (non-aligned) channel at switch time must still be delivered to
     * the task after the unaligned barrier is emitted (no silent data loss in
     * normal operation).
     */
    @Test
    void testRecordOnStalledChannelSurvivesUnalignedSwitch() throws Exception {
        ResultPartition p0 = new ResultPartition();
        ResultPartition p1 = new ResultPartition(64);
        // Channel 1 simulates backpressure: its records stay buffered (read is
        // suppressed) until the test releases them, so the gate cannot drain
        // them during the alignment stall — the deterministic equivalent of a
        // slow consumer.
        SuppressingChannel held = new SuppressingChannel(p1);
        InputGate gate = new InputGate(Arrays.asList(new InputChannel(p0), held),
                null, true, 5000L, true, 100L);

        // Channel 0 completes its side; channel 1 stalls holding two records.
        p0.write(new CheckpointBarrier(1, 0, CheckpointType.CHECKPOINT));
        p1.write(new StreamRecord<>("pre-1"));
        p1.write(new StreamRecord<>("pre-2"));

        CheckpointBarrier emitted = null;
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < 3000L) {
            Optional<StreamElement> opt = gate.read();
            if (opt.isPresent() && opt.get().isCheckpointBarrier()) {
                emitted = opt.get().asCheckpointBarrier();
                break;
            }
        }
        assertNotNull(emitted, "Unaligned barrier must be emitted instead of timeout");

        // Release the backpressure: the buffered records must still be
        // consumable live (non-destructive capture — AR-1 face 1).
        held.release();
        Optional<StreamElement> first = gate.read();
        assertTrue(first.isPresent() && first.get().isRecord(), "pre-1 must survive the switch");
        assertEquals("pre-1", first.get().asRecord().getValue());
        Optional<StreamElement> second = gate.read();
        assertTrue(second.isPresent() && second.get().isRecord(), "pre-2 must survive the switch");
        assertEquals("pre-2", second.get().asRecord().getValue());

        // Snapshot contains the same pre-barrier records (for the checkpoint cut).
        ChannelState cs = gate.consumePendingChannelState();
        assertNotNull(cs, "Unaligned switch must capture channel state");
        List<StreamElement> ch1 = cs.getRecords(1);
        assertEquals(2, ch1.size(), "Snapshot must carry the pre-barrier records");
        assertEquals("pre-1", ch1.get(0).asRecord().getValue());
    }

    /**
     * Pin 2 — late barrier idempotence: after the unaligned switch, the barrier
     * arriving late on the stalled channel must be DISCARDED (not re-open an
     * alignment that would block the channel until ERR_STREAM_BARRIER_ALIGNMENT_TIMEOUT).
     */
    @Test
    void testLateBarrierAfterUnalignedSwitchIsDiscarded() throws Exception {
        ResultPartition p0 = new ResultPartition();
        ResultPartition p1 = new ResultPartition(64);
        SuppressingChannel held = new SuppressingChannel(p1);
        InputGate gate = new InputGate(Arrays.asList(new InputChannel(p0), held),
                null, true, 400L, true, 80L);

        p0.write(new CheckpointBarrier(1, 0, CheckpointType.CHECKPOINT));
        p1.write(new StreamRecord<>("late-channel-record"));

        CheckpointBarrier emitted = null;
        long start = System.currentTimeMillis();
        while (System.currentTimeMillis() - start < 3000L) {
            Optional<StreamElement> opt = gate.read();
            if (opt.isPresent() && opt.get().isCheckpointBarrier()) {
                emitted = opt.get().asCheckpointBarrier();
                break;
            }
        }
        assertNotNull(emitted);

        // Now the straggler barrier finally arrives on channel 1, and the
        // backpressure is released so the gate can read its records.
        p1.write(new CheckpointBarrier(1, 0, CheckpointType.CHECKPOINT));
        p1.write(new StreamRecord<>("post-late-barrier"));
        held.release();

        // Read past it: the late barrier must be swallowed, the following
        // record must flow, and no alignment timeout (400ms) may fire while
        // the gate keeps delivering. If the late barrier were accepted, the
        // gate would block channel 1 and eventually throw within this window.
        long deadline = System.currentTimeMillis() + 1500L;
        boolean sawPostRecord = false;
        while (System.currentTimeMillis() < deadline) {
            Optional<StreamElement> opt = gate.read();
            if (opt.isPresent() && opt.get().isRecord()
                    && "post-late-barrier".equals(opt.get().asRecord().getValue())) {
                sawPostRecord = true;
                break;
            }
        }
        assertTrue(sawPostRecord,
                "Post-late-barrier record must flow — the late barrier itself must be discarded, not re-aligned");
    }

    /**
     * Channel whose read side is held back (simulating downstream backpressure)
     * until {@link #release()} — buffer content is real and is what the
     * unaligned switch snapshots. The late barrier arrives on the queue and,
     * after release, is processed by the gate's barrier handler.
     */
    private static class SuppressingChannel extends InputChannel {
        private volatile boolean released = false;

        SuppressingChannel(ResultPartition partition) {
            super(partition);
        }

        void release() {
            this.released = true;
        }

        @Override
        public StreamElement read() throws InterruptedException {
            if (!released) {
                // Hold everything back (including barriers) — deterministic stall.
                Thread.sleep(5);
                return null;
            }
            return super.read();
        }

        @Override
        public StreamElement read(long timeout, java.util.concurrent.TimeUnit unit)
                throws InterruptedException {
            if (!released) {
                // The gate's multi-channel sweep uses the timeout path.
                Thread.sleep(1);
                return null;
            }
            return super.read(timeout, unit);
        }
    }
}
