package io.nop.stream.core.execution;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.operators.AbstractStreamOperator;
import io.nop.stream.core.operators.SourceHeadOperator;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-6 regression pin: {@link CheckpointBarrierTracker#triggerCheckpoint} must
 * dispatch {@code offerBarrier} via {@link SourceHeadOperator} rather than
 * hard-coding {@code instanceof StreamSourceOperator / SourceReaderOperator}.
 */
class TestBarrierTrackerSourceHeadDispatch {

    private static final class CustomSourceHeadOperator
            extends AbstractStreamOperator<String> implements SourceHeadOperator<String> {

        private final AtomicBoolean acceptBarriers;
        private final AtomicReference<CheckpointBarrier> lastBarrier = new AtomicReference<>();

        CustomSourceHeadOperator(boolean acceptBarriers) {
            this.acceptBarriers = new AtomicBoolean(acceptBarriers);
        }

        void setAcceptBarriers(boolean accept) {
            this.acceptBarriers.set(accept);
        }

        CheckpointBarrier getLastBarrier() {
            return lastBarrier.get();
        }

        @Override
        public void emitMaxWatermark() {
        }

        @Override
        public void runSource() {
        }

        @Override
        public void setMailboxExecutor(MailboxExecutor mailboxExecutor) {
        }

        @Override
        public void setRecordCounter(LongConsumer recordCounter) {
        }

        @Override
        public boolean offerBarrier(CheckpointBarrier barrier) {
            lastBarrier.set(barrier);
            return acceptBarriers.get();
        }
    }

    @Test
    void dispatchesOfferBarrierViaSourceHeadInterface() throws Exception {
        CustomSourceHeadOperator head = new CustomSourceHeadOperator(true);
        CheckpointBarrierTracker tracker = new CheckpointBarrierTracker(
                new TaskLocation("job-ar6", "v1", "task-0", 0),
                List.of(head),
                snapshot -> {
                });

        boolean triggered = tracker.triggerCheckpoint(42L, 1000L, CheckpointType.CHECKPOINT);

        assertTrue(triggered);
        assertNotNull(head.getLastBarrier(), "SourceHeadOperator#offerBarrier must be invoked");
        assertEquals(42L, head.getLastBarrier().getId());
    }

    @Test
    void rollsBackInFlightWhenSourceHeadRejectsBarrier() throws Exception {
        CustomSourceHeadOperator head = new CustomSourceHeadOperator(false);
        CheckpointBarrierTracker tracker = new CheckpointBarrierTracker(
                new TaskLocation("job-ar6", "v1", "task-0", 0),
                List.of(head),
                snapshot -> {
                });

        assertFalse(tracker.triggerCheckpoint(7L, 1000L, CheckpointType.CHECKPOINT));
        assertNotNull(head.getLastBarrier());

        // Registration must have been rolled back so the same checkpoint id can be retried.
        head.setAcceptBarriers(true);
        assertTrue(tracker.triggerCheckpoint(7L, 1001L, CheckpointType.CHECKPOINT));
    }
}
