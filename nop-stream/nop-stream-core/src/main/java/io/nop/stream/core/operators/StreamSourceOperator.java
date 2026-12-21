/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators;

import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import io.nop.api.core.time.CoreMetrics;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.StateSnapshotContext;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.common.functions.source.CheckpointedSourceFunction;
import io.nop.stream.core.common.functions.source.ReplayableSourceFunction;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.common.functions.source.SubtaskShardedSourceFunction;
import io.nop.stream.core.common.state.CheckpointListener;
import io.nop.stream.core.execution.Mail;
import io.nop.stream.core.execution.MailboxExecutor;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_REASON;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_BARRIER_INJECTION_FAILED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CHECKPOINT_ABORTED;

/**
 * A stream operator that wraps a {@link SourceFunction} and emits elements through the
 * operator chain by calling {@code output.collect()} from within a SourceContext wrapper.
 *
 * <p>This operator is the head of any pipeline: it has no input and produces output by
 * running the user-supplied source function.
 *
 * @param <OUT> The type of elements produced by this source
 */
public class StreamSourceOperator<OUT> extends AbstractStreamOperator<OUT>
        implements SourceHeadOperator<OUT> {

    private static final Logger LOG = LoggerFactory.getLogger(StreamSourceOperator.class);

    private static final long serialVersionUID = 1L;

    public static final String SOURCE_OFFSET_KEY = "source-offset";

    /**
     * Mailbox executor used to deliver control-plane mails (trigger-checkpoint,
     * cancel) to this source's owning task thread. Wired by
     * {@link io.nop.stream.core.execution.task.StreamTaskInvokable} via
     * {@link #setMailboxExecutor(MailboxExecutor)} before {@link #run()} is invoked.
     *
     * <p>When non-null and the source is still running, checkpoint triggers are delivered
     * as control mails and drained at the {@code SourceContext.collect()} emission point
     * on the task thread (mailbox-based handoff). When null (e.g. direct unit-test usage
     * without a task), {@link #offerBarrier(CheckpointBarrier)} falls back to direct
     * injection so the operator remains usable in isolation.
     */
    private transient MailboxExecutor mailboxExecutor;

    /**
     * G52: per-record progress marker wired by the owning {@code StreamTaskInvokable}.
     * Called from {@link SourceFunction.SourceContext#collect(Object)} on every record
     * emission so that a healthy-but-slow source is not misjudged as stalled. May be
     * null (e.g. isolated unit-test usage); collect() null-checks before invoking.
     */
    private transient Runnable progressMarker;

    /**
     * Item 16 (P-REQ-1 io layer): per-record consumption counter wired by the
     * owning {@code StreamTaskInvokable}. Called from
     * {@link SourceFunction.SourceContext#collect(Object)} on every record the
     * source feeds into the pipeline. May be null (isolated unit-test usage);
     * collect() null-checks before invoking.
     */
    private transient java.util.function.LongConsumer recordCounter;

    private final SourceFunction<OUT> sourceFunction;

    /**
     * U4 (deferred-unlock, plan 2377): table identity declared on the DSL {@code <source>}
     * node, carried here through the graph generator so both emission points stamp
     * {@code withChangeMetadata(INSERT, tableId)}. Null = undeclared (historic default).
     * Must survive assembly — every executed source in a real job (any out-edge)
     * is instantiated through the provider.
     */
    private final String declaredTableId;

    private volatile boolean isRunning = true;

    /**
     * Set to true once sourceFunction.run() has returned.
     * After this point, offerBarrier() directly injects on the injector thread
     * (finished-source final-checkpoint exception; no task thread exists anymore).
     */
    private volatile boolean finished = false;

    public StreamSourceOperator(SourceFunction<OUT> sourceFunction) {
        this(sourceFunction, null);
    }

    public StreamSourceOperator(SourceFunction<OUT> sourceFunction, String declaredTableId) {
        this.sourceFunction = sourceFunction;
        this.declaredTableId = declaredTableId;
    }

    /**
     * U4: read accessor for wiring pins — the declaration must be observable on the
     * operator the graph generator builds, not only on the transformation.
     */
    String getDeclaredTableId() {
        return declaredTableId;
    }

    /**
     * Wires the mailbox executor that owns this source's control-plane mailbox. Called by
     * {@link io.nop.stream.core.execution.task.StreamTaskInvokable} before {@link #run()}.
     *
     * @param mailboxExecutor the per-task mailbox executor; must not be null
     */
    @Override
    public void emitMaxWatermark() throws Exception {
        processWatermark(io.nop.stream.core.streamrecord.watermark.Watermark.MAX_WATERMARK);
    }

    @Override
    public void runSource() throws Exception {
        run();
    }

    @Override
    public void setMailboxExecutor(MailboxExecutor mailboxExecutor) {
        if (mailboxExecutor == null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL, "MailboxExecutor must not be null");
        }
        this.mailboxExecutor = mailboxExecutor;
    }

    /**
     * G52: wires the per-record progress marker. Called by the owning
     * {@code StreamTaskInvokable} before {@link #run()} so that
     * {@link SourceFunction.SourceContext#collect(Object)} can refresh the
     * invokable's {@code lastProgressTime} on every emitted record.
     */
    public void setProgressMarker(Runnable progressMarker) {
        this.progressMarker = progressMarker;
    }

    /**
     * Item 16 (P-REQ-1 io layer): wires the per-record consumption counter.
     * Called by the owning {@code StreamTaskInvokable} before {@link #run()}.
     */
    public void setRecordCounter(java.util.function.LongConsumer recordCounter) {
        this.recordCounter = recordCounter;
    }

    /**
     * Delivers a checkpoint barrier to this source for injection.
     *
     * <p>Two paths:
     * <ul>
     *   <li><b>Source still running ({@code finished == false})</b>: if a mailbox
     *       executor is wired, a control-priority trigger-checkpoint mail is put into the
     *       task mailbox. The mail is drained and executed (snapshotState + emitBarrier)
     *       on the task thread at the next {@code SourceContext.collect()} emission point.
     *       If no mailbox is wired (isolated unit-test usage), the barrier is injected
     *       directly on the caller thread as a fallback.</li>
     *   <li><b>Source already finished ({@code finished == true})</b>: the barrier is
     *       injected directly on the injector thread. This is the explicit
     *       finished-source final-checkpoint exception: the task thread no longer exists,
     *       so there is no mailbox consumer. See {@code ai-dev/design/nop-stream/mailbox-design.md} §3.3.</li>
     * </ul>
     *
     * @return true if the barrier was accepted (always true; overlap is guarded at the
     *         {@link io.nop.stream.core.execution.CheckpointBarrierTracker} level)
     */
    @Override
    public boolean offerBarrier(CheckpointBarrier barrier) {
        if (finished) {
            // Finished-source final-checkpoint exception: inject directly on the
            // injector thread (no task thread exists to consume a mail).
            try {
                injectBarrier(barrier);
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_BARRIER_INJECTION_FAILED, e).param(ARG_DETAIL, "after source finished");
            }
            return true;
        }
        MailboxExecutor exec = this.mailboxExecutor;
        if (exec == null) {
            // Isolated usage (e.g. unit tests without a task): direct inject on caller
            // thread. The mailbox-based handoff requires a wired MailboxExecutor.
            try {
                injectBarrier(barrier);
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_BARRIER_INJECTION_FAILED, e).param(ARG_DETAIL, "no mailbox wired");
            }
            return true;
        }
        // Mailbox-based handoff: the mail runs snapshotState + emitBarrier on the task
        // thread when drained at the SourceContext.collect() emission point.
        exec.getMailbox().put(Mail.control(
                () -> {
                    try {
                        injectBarrier(barrier);
                    } catch (Exception e) {
                        throw new StreamException(ERR_STREAM_BARRIER_INJECTION_FAILED, e)
                                .param(ARG_DETAIL, "trigger-checkpoint mail " + barrier.getId());
                    }
                },
                "trigger-checkpoint-" + barrier.getId()));
        return true;
    }

    /**
     * Returns the wrapped source function.
     *
     * @return the source function
     */
    public SourceFunction<OUT> getSourceFunction() {
        return sourceFunction;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Source operators are copied per subtask: the source function is shared
     * across subtasks (it is generally a serializable closure), and per-subtask
     * mutable state (mailbox executor, progress marker, running flags) is fresh.
     */
    @Override
    public io.nop.stream.core.assembly.OperatorProvider provider() {
        // U4: the declared tableId must survive assembly — every executed source in a
        // real job (any out-edge) is instantiated here, not the graph-generator instance.
        // cdc-design.md §3.3 layer B: when the wrapped function implements
        // {@link SubtaskShardedSourceFunction}, each subtask's setup produces its OWN
        // function instance bound to the deterministic shard for its subtaskIndex.
        SourceFunction<OUT> fn = this.sourceFunction;
        if (fn instanceof SubtaskShardedSourceFunction) {
            SubtaskShardedSourceFunction<OUT> sharded = (SubtaskShardedSourceFunction<OUT>) fn;
            return ctx -> new StreamSourceOperator<>(sharded.forSubtaskIndex(ctx.getSubtaskIndex()), declaredTableId);
        }
        return ctx -> new StreamSourceOperator<>(sourceFunction, declaredTableId);
    }

    /**
     * Runs the source function, emitting elements through the operator chain.
     * The source function calls {@link SourceFunction.SourceContext#collect(Object)},
     * which drains the control-plane mailbox (processing trigger-checkpoint mails) before
     * emitting each record, so that source {@code snapshotState}/{@code emitBarrier} run
     * on this task thread.
     *
     * @throws Exception if the source function fails
     */
    public void run() throws Exception {
        SourceFunction.SourceContext<OUT> ctx = new SourceFunction.SourceContext<OUT>() {
            private static final long serialVersionUID = 1L;

            @Override
            public void collect(OUT element) {
                drainControlMails();
                // G52: per-record liveness marker for SOURCE / SELF_CONTAINED.
                markProgress();
                // Item 16 (P-REQ-1 io layer): count source-side consumption.
                if (recordCounter != null) {
                    recordCounter.accept(1L);
                }
                output.collect(applyChangeMetadata(new StreamRecord<>(element), element, declaredTableId));
            }

            @Override
            public void collectWithTimestamp(OUT element, long timestamp) {
                drainControlMails();
                markProgress();
                if (recordCounter != null) {
                    recordCounter.accept(1L);
                }
                output.collect(applyChangeMetadata(new StreamRecord<>(element, timestamp), element, declaredTableId));
            }

            @Override
            public void emitWatermark(long mark) {
                // WI6 (plan 2519 gating drill): an emission point is a control-plane
                // drain point — the checkpoint-trigger mail only runs on the task
                // thread at emission points, so an idle source that only emits
                // watermarks (no records) must still drain it, or checkpointing
                // starves for the whole idle window.
                drainControlMails();
                output.emitWatermark(new io.nop.stream.core.streamrecord.watermark.Watermark(mark));
            }

            @Override
            public void markAsTemporarilyIdle() {
                output.emitWatermarkStatus(io.nop.stream.core.streamrecord.watermark.WatermarkStatus.IDLE);
            }

            @Override
            public long getProcessingTime() {
                return CoreMetrics.currentTimeMillis();
            }

            /**
             * Production cancel accessor: reflects this task's mailbox cancel flag —
             * the same truth source as the cooperative abort exception thrown by
             * {@link #drainControlMails()} at the collect() emission point. A source
             * body that does not collect on every iteration polls this accessor to
             * observe cancellation and exit its loop gracefully.
             */
            @Override
            public boolean isCancelled() {
                MailboxExecutor exec = StreamSourceOperator.this.mailboxExecutor;
                return exec != null && exec.isCancelled();
            }
        };

        isRunning = true;
        sourceFunction.run(ctx);
        // Mark finished BEFORE draining so that concurrent offerBarrier() calls will
        // either (a) see finished=true and inject directly, or (b) see finished=false,
        // put a trigger-checkpoint mail, and we drain it here on the task thread.
        finished = true;
        // Drain any trigger-checkpoint mail that arrived between the last collect() and
        // finished=true. Mirrors the legacy cap-1 drainAndInjectPendingBarriers().
        drainControlMails();
    }

    /**
     * Drains and runs all pending control-plane mails (trigger-checkpoint, cancel marker)
     * on this task thread. Replaces the legacy cap-1 {@code pendingBarriers} handoff with
     * a mailbox drain at the {@code SourceContext} emission point. If the mailbox
     * executor reports the task has been cooperatively cancelled (abort path), a
     * checkpoint-aborted exception is thrown to unwind the source function cooperatively
     * rather than relying solely on {@link InterruptedException} from interrupt.
     */
    private void drainControlMails() {
        MailboxExecutor exec = this.mailboxExecutor;
        if (exec != null) {
            exec.processAvailableMails();
            if (exec.isCancelled()) {
                throw new StreamException(ERR_STREAM_CHECKPOINT_ABORTED)
                        .param(ARG_REASON, "source cancelled via mailbox (cooperative abort)");
            }
        }
    }

    /**
     * WI7 (plan 2336): stamp engine-level change metadata from an optional
     * {@code ChangeSemanticView} value. No-op for plain values (the historic default).
     */
    static <T> StreamRecord<T> applyChangeMetadata(StreamRecord<T> record, Object value) {
        return applyChangeMetadata(record, value, null);
    }

    /**
     * U4 (deferred-unlock, plan 2377): stamps engine-level change metadata with the
     * declared-tableId precedence: a value-provided {@code ChangeSemanticView} WINS
     * (per-record CDC identity is richer than the static declaration — overriding it
     * would corrupt real change streams); otherwise a non-null declared tableId stamps
     * {@code withChangeMetadata(INSERT, tableId)}; otherwise the record is untouched.
     * The FLIP-27 path ({@code SourceReaderOperator}) keeps calling the 2-arg form —
     * declared tableId does not apply there (successor registered).
     */
    static <T> StreamRecord<T> applyChangeMetadata(StreamRecord<T> record, Object value,
                                                   String declaredTableId) {
        if (value instanceof io.nop.api.core.stream.ChangeSemanticView) {
            io.nop.api.core.stream.ChangeSemanticView view = (io.nop.api.core.stream.ChangeSemanticView) value;
            record.withChangeMetadata(view.getRowKind(), view.getTableId());
        } else if (declaredTableId != null) {
            record.withChangeMetadata(io.nop.api.core.stream.RowKind.INSERT, declaredTableId);
        }
        return record;
    }

    /**
     * G52: invokes the wired progress marker (if any). Called from
     * {@link SourceFunction.SourceContext#collect} so the owning invokable's
     * {@code lastProgressTime} tracks every emitted record.
     */
    private void markProgress() {
        Runnable m = this.progressMarker;
        if (m != null) {
            m.run();
        }
    }

    @Override
    public void open() throws Exception {
    }

    @Override
    public void finish() throws Exception {
        isRunning = false;
    }

    @Override
    public void close() throws Exception {
        isRunning = false;
        try {
            sourceFunction.cancel();
        } catch (Exception e) {
            LOG.warn("Error cancelling source function during close", e);
        }
        // BS-6 (WI18 host close-chain): the operator layer is the minimal common
        // close point — every function-backed source (connector factories wrap
        // AvroWireFormat/registry-client closures into valueDeserializer) funnels
        // through here, whereas injection surfaces stay per-connector. AutoCloseable
        // function closures (wire format + JDK HttpClient) are released at task
        // teardown; failures are WARN-contained and never mask cancel/close errors.
        if (sourceFunction instanceof AutoCloseable) {
            // Close ownership: for non-sharded functions the SAME function instance
            // is shared by every subtask's operator (see provider()), so parallelism>1
            // would otherwise close it N times — and possibly while a sibling subtask
            // still runs. The close-once set guarantees a single close per function
            // instance (first subtask teardown wins); weak keys avoid retaining
            // functions after their job ends. Sharded functions get one operator per
            // subtask instance, so the guard is a no-op for them.
            if (SHARED_CLOSED_FUNCTIONS.add((AutoCloseable) sourceFunction)) {
                try {
                    ((AutoCloseable) sourceFunction).close();
                } catch (Exception e) {
                    LOG.warn("Error closing AutoCloseable source function during close", e);
                }
            }
        }
    }

    /**
     * AutoCloseable source functions already closed during task teardown, keyed
     * weakly so the set never pins function instances.
     */
    private static final java.util.Set<AutoCloseable> SHARED_CLOSED_FUNCTIONS =
            java.util.Collections.synchronizedSet(
                    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    @Override
    public void notifyCheckpointComplete(long checkpointId) throws Exception {
        if (sourceFunction instanceof CheckpointListener) {
            ((CheckpointListener) sourceFunction).notifyCheckpointComplete(checkpointId);
        }
    }

    @Override
    public OperatorSnapshotResult snapshotState(StateSnapshotContext context) throws Exception {
        OperatorSnapshotResult result = super.snapshotState(context);
        if (sourceFunction instanceof ReplayableSourceFunction) {
            long offset = ((ReplayableSourceFunction<?>) sourceFunction).getCurrentOffset();
            result.putOperatorState(SOURCE_OFFSET_KEY, offset);
        }
        if (sourceFunction instanceof CheckpointedSourceFunction) {
            OperatorSnapshotResult sourceResult =
                    ((CheckpointedSourceFunction<?>) sourceFunction).snapshotState(context.getCheckpointId());
            if (sourceResult != null) {
                result.merge(sourceResult);
            }
        }
        return result;
    }

    @Override
    public void restoreState(OperatorSnapshotResult snapshotResult) throws Exception {
        super.restoreState(snapshotResult);
        if (sourceFunction instanceof ReplayableSourceFunction && snapshotResult != null) {
            Object offsetObj = snapshotResult.getOperatorState(SOURCE_OFFSET_KEY);
            if (offsetObj != null) {
                long offset;
                if (offsetObj instanceof Number) {
                    offset = ((Number) offsetObj).longValue();
                } else {
                    offset = Long.parseLong(String.valueOf(offsetObj));
                }
                ((ReplayableSourceFunction<?>) sourceFunction).seek(offset);
            }
        }
        if (sourceFunction instanceof CheckpointedSourceFunction) {
            TaskStateSnapshot taskState = new TaskStateSnapshot(new TaskLocation("", "", "", 0));
            if (snapshotResult != null) {
                for (Map.Entry<String, Object> entry : snapshotResult.getOperatorStates().entrySet()) {
                    taskState.putOperatorState(entry.getKey(), entry.getValue());
                }
                for (Map.Entry<String, Object> entry : snapshotResult.getKeyedStates().entrySet()) {
                    taskState.putKeyedState(entry.getKey(), entry.getValue());
                }
            }
            ((CheckpointedSourceFunction<?>) sourceFunction).initializeState(taskState);
        }
    }

    public void injectBarrier(CheckpointBarrier barrier) throws Exception {
        OperatorSnapshotResult snapshotResult = null;
        if (barrier.snapshot()) {
            StateSnapshotContext context = new StateSnapshotContext(barrier.getId(), barrier.getTimestamp());
            snapshotResult = snapshotState(context);
            this.lastSnapshotResult = snapshotResult;
        }
        if (snapshotCallback != null && snapshotResult != null) {
            snapshotCallback.accept(snapshotResult);
        }
        if (output != null) {
            output.emitBarrier(barrier);
        }
    }
}
