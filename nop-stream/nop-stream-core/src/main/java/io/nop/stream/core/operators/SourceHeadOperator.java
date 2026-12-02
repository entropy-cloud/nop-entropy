package io.nop.stream.core.operators;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.execution.MailboxExecutor;

import java.util.function.LongConsumer;

/**
 * AR-7(i) fix (2026-12-01 audit, plan 2597 Phase 4): the unified source-head
 * contract. The engine previously hard-coded {@code instanceof
 * StreamSourceOperator} at four boundaries, silently excluding the FLIP-27
 * {@link SourceReaderOperator} (no inheritance relationship) from: EOS
 * MAX_WATERMARK emission, progress-marker injection, {@code
 * CheckpointPlan.sourceTasks} registration, and the SKIP_GAP suspend-policy
 * validation. Both source-head operators now implement this interface; the
 * engine boundaries dispatch on it.
 */
public interface SourceHeadOperator<OUT> {

    /**
     * End-of-stream flush: emits {@link io.nop.stream.core.streamrecord.watermark.Watermark#MAX_WATERMARK}
     * through the chain so pending event-time windows fire before finish().
     */
    void emitMaxWatermark() throws Exception;

    /** Drives the source lifecycle to completion (class-specific loop). */
    void runSource() throws Exception;

    /** Mailbox-driven source lifecycle wiring. */
    void setMailboxExecutor(MailboxExecutor mailboxExecutor);

    /** Liveness progress marker (task-thread aliveness signal). */
    default void setProgressMarker(Runnable progressMarker) {
        // StreamSourceOperator needs the marker for stall detection; a reader
        // that cannot honor it ignores the wiring (the liveness channel for
        // SOURCE/SELF_CONTAINED roles uses wall clock, see TaskManager).
    }

    /** Per-record consumption counter wiring. */
    void setRecordCounter(LongConsumer recordCounter);

    /**
     * Offers a checkpoint barrier to this source head for mailbox-driven (or
     * finished/direct) injection.
     *
     * @return {@code true} if the barrier was accepted; {@code false} if rejected
     */
    boolean offerBarrier(CheckpointBarrier barrier);
}
