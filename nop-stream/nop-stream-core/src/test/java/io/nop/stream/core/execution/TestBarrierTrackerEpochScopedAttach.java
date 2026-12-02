package io.nop.stream.core.execution;

import io.nop.stream.core.checkpoint.ChannelState;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.TaskLocation;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * AR-11 regression pins (2026-12-01 audit, plan 2597 Phase 4): channel state
 * and durable cursors must attach to the epoch of the barrier being read, not
 * to "most recent in-flight" — with maxConcurrent>1 epoch N's cut previously
 * landed on the newest registered epoch N+1 (N lost its durable cursor and N+1
 * inherited a stale one). Mutation note: reverting the *ForEpoch resolution to
 * mostRecentInFlight() turns both tests red.
 *
 * <p>Observation note: the in-flight snapshots are internal state; this pin
 * reads them via reflection (structural access, NOT behavior substitution —
 * the assertions verify which snapshot carries the cut, the AR-11 invariant
 * itself).
 */
class TestBarrierTrackerEpochScopedAttach {

    @SuppressWarnings("unchecked")
    private static Map<Long, Object> inFlightOf(CheckpointBarrierTracker tracker) {
        try {
            Field f = CheckpointBarrierTracker.class.getDeclaredField("inFlight");
            f.setAccessible(true);
            return (Map<Long, Object>) f.get(tracker);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static io.nop.stream.core.checkpoint.TaskStateSnapshot snapshotOf(
            Map<Long, Object> inFlight, long checkpointId) {
        try {
            Field f = inFlight.get(checkpointId).getClass().getDeclaredField("snapshot");
            f.setAccessible(true);
            return (io.nop.stream.core.checkpoint.TaskStateSnapshot) f.get(inFlight.get(checkpointId));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void cursorsAttachToTheReadBarrierEpoch() throws Exception {
        CheckpointBarrierTracker tracker = new CheckpointBarrierTracker(
                new TaskLocation("job", "pipe", "v", 0), List.of(), snap -> {
        });
        // Two epochs concurrently in flight (maxConcurrent>1 shape).
        tracker.triggerCheckpoint(1L, 1L, CheckpointType.CHECKPOINT);
        tracker.triggerCheckpoint(2L, 2L, CheckpointType.CHECKPOINT);

        Map<Integer, Long> cursors = new LinkedHashMap<>();
        cursors.put(0, 41L);
        tracker.setChannelCursorsForEpoch(1L, cursors);

        Map<Long, Object> inFlight = inFlightOf(tracker);
        io.nop.stream.core.checkpoint.TaskStateSnapshot snap1 = snapshotOf(inFlight, 1L);
        io.nop.stream.core.checkpoint.TaskStateSnapshot snap2 = snapshotOf(inFlight, 2L);
        assertNotNull(snap1.getOperatorState(CheckpointBarrierTracker.INPUT_CHANNEL_CURSORS_KEY),
                "AR-11: epoch N must carry its own cursors");
        assertNull(snap2.getOperatorState(CheckpointBarrierTracker.INPUT_CHANNEL_CURSORS_KEY),
                "AR-11: epoch N+1 must NOT inherit epoch N's cursors (pre-fix: mostRecentInFlight attached them here)");
    }

    @Test
    void fallbackPrefersEarlierEpochsOverLaterOnes() throws Exception {
        CheckpointBarrierTracker tracker = new CheckpointBarrierTracker(
                new TaskLocation("job", "pipe", "v", 0), List.of(), snap -> {
        });
        tracker.triggerCheckpoint(5L, 5L, CheckpointType.CHECKPOINT);
        tracker.triggerCheckpoint(9L, 9L, CheckpointType.CHECKPOINT);

        ChannelState cs = new ChannelState();
        cs.putRecords(0, List.of(new io.nop.stream.core.streamrecord.StreamRecord<>("x")));
        tracker.setChannelStateForEpoch(6L, cs); // 6 not in flight; earlier=5, later=9

        Map<Long, Object> inFlight = inFlightOf(tracker);
        io.nop.stream.core.checkpoint.ChannelState on5 = io.nop.stream.core.checkpoint.TaskEpochSnapshot
                .fromTaskStateSnapshot(snapshotOf(inFlight, 5L)).getChannelState();
        io.nop.stream.core.checkpoint.ChannelState on9 = io.nop.stream.core.checkpoint.TaskEpochSnapshot
                .fromTaskStateSnapshot(snapshotOf(inFlight, 9L)).getChannelState();
        assertNull(on9, "AR-11: a later epoch must never inherit an unknown epoch's channel state");
        assertNotNull(on5, "AR-11: unknown epoch's state lands on the newest EARLIER epoch");
    }

    /**
     * EPOCH-ATTACH-C pin (plan 2026-12-02 Phase 4): the last-resort fallback in
     * {@code resolveEpochForAttach} previously returned
     * {@code mostRecentInFlight()} — when the ONLY in-flight epochs were LATER
     * than the attach id, the cut landed on a later epoch, violating the
     * "never lands on a later epoch" invariant. The fallback must now DROP the
     * attachment (no-op). Mutation note: re-introducing the
     * mostRecentInFlight() fallback turns this test red.
     */
    @Test
    void fallbackDropsWhenOnlyLaterEpochsInFlight() throws Exception {
        CheckpointBarrierTracker tracker = new CheckpointBarrierTracker(
                new TaskLocation("job", "pipe", "v", 0), List.of(), snap -> {
        });
        tracker.triggerCheckpoint(9L, 9L, CheckpointType.CHECKPOINT);

        Map<Integer, Long> cursors = new LinkedHashMap<>();
        cursors.put(0, 7L);
        tracker.setChannelCursorsForEpoch(3L, cursors); // 3 not in flight; only LATER epoch 9 exists

        Map<Long, Object> inFlight = inFlightOf(tracker);
        io.nop.stream.core.checkpoint.TaskStateSnapshot snap9 = snapshotOf(inFlight, 9L);
        assertNull(snap9.getOperatorState(CheckpointBarrierTracker.INPUT_CHANNEL_CURSORS_KEY),
                "EPOCH-ATTACH-C: a later epoch must never inherit the cut when no <= epoch is in flight");
    }

}
