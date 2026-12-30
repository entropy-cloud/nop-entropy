/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.participant.CheckpointParticipant;
import io.nop.stream.core.checkpoint.StateSnapshotContext;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.common.functions.sink.CdcChangeAwareSink;
import io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.common.state.CheckpointListener;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.streamrecord.watermark.Watermark;
import io.nop.stream.core.streamrecord.watermark.WatermarkStatus;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ROW_KIND;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_TYPE_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_SINK_NOT_CHANGE_AWARE;

/**
 * A stream operator that wraps a {@link SinkFunction} and consumes elements from the stream.
 * This is a terminal operator — it has no output and simply passes each element to the
 * user-supplied sink function.
 *
 * @param <IN> The type of elements consumed by this sink
 */
public class StreamSinkOperator<IN> extends AbstractUdfStreamOperator<Void, SinkFunction<IN>>
        implements OneInputStreamOperator<IN, Void> {

    private static final long serialVersionUID = 1L;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(StreamSinkOperator.class);

    public StreamSinkOperator(SinkFunction<IN> sinkFunction) {
        super(sinkFunction);
    }

    /**
     * Returns the provider for this sink operator (graph-ir design §3.5).
     *
     * <p>Plain sink functions: the user function is shared (results stay visible to
     * the test caller), each subtask gets a fresh operator instance. A
     * {@link TwoPhaseCommitSinkFunction}: a 2PC sink buffers the current epoch and keys
     * {@code pendingCommits} by epoch, so sharing one instance across subtasks makes
     * every subtask's {@code saveState(epochId)} overwrite the previous subtask's batch
     * (silent data loss under {@code parallelism > 1}). The per-subtask function
     * instance is produced inside {@code setup} via
     * {@link TwoPhaseCommitSinkFunction#forTaskLocation}, carrying the full deployment
     * {@link TaskLocation} (jobId + vertexId + taskIndex) so sinks that key external
     * state by job/vertex identity (e.g. the JDBC sink's idempotent commit ledger
     * namespace) can namespace it per sink branch.
     */
    @Override
    @SuppressWarnings("unchecked")
    public io.nop.stream.core.assembly.OperatorProvider provider() {
        // Task-identity pipeline (plan 368 Phase 4, R5-CON-01): a 2PC sink gets an
        // independent per-subtask instance carrying the full deployment TaskLocation
        // (jobId + vertexId + taskIndex) so sinks that key external state by job/vertex
        // identity (e.g. the JDBC sink's idempotent commit ledger namespace) can
        // namespace it per sink branch. Plain sink functions are shared (their results
        // stay visible to the caller regardless of which subtask produced them).
        return providerFor(userFunction);
    }

    /**
     * Single dispatch point for sink operator instantiation (also used by
     * {@code StreamJobBuilder} assembly so the 2PC per-subtask contract cannot
     * drift between the operator and builder paths).
     */
    public static <T> io.nop.stream.core.assembly.OperatorProvider providerFor(SinkFunction<T> fn) {
        if (fn instanceof TwoPhaseCommitSinkFunction) {
            TwoPhaseCommitSinkFunction<T> tpc = (TwoPhaseCommitSinkFunction<T>) fn;
            return ctx -> new StreamSinkOperator<>(tpc.forTaskLocation(ctx.getLocation()));
        }
        return ctx -> new StreamSinkOperator<>(fn);
    }

    @Override
    public void processElement(StreamRecord<IN> element) throws Exception {
        // WI7 (plan 2336): a record carrying non-INSERT change semantics may only reach
        // a sink that declares itself able to handle (or reject) changes — anything else
        // would silently treat a DELETE as an append (No-Silent-No-Op).
        io.nop.api.core.stream.RowKind rowKind = element.getRowKind();
        if (rowKind != null && !rowKind.isInsertOnly() && !(userFunction instanceof CdcChangeAwareSink)) {
            throw new StreamException(ERR_STREAM_SINK_NOT_CHANGE_AWARE)
                    .param(ARG_TYPE_NAME, userFunction.getClass().getName())
                    .param(ARG_ROW_KIND, rowKind.name());
        }
        userFunction.consume(element.getValue());
    }

    @Override
    public void processWatermark(Watermark mark) throws Exception {
        // Sink is the chain tail: advance timers but do not forward (no downstream).
        if (timeServiceManager != null) {
            timeServiceManager.advanceWatermark(mark);
        }
    }

    @Override
    public void processWatermarkStatus(WatermarkStatus watermarkStatus) {
        // Sink is the chain tail: absorb the idle/active status like processWatermark
        // absorbs watermarks — the gate's idle-merge logic already consumed it. The
        // inherited AbstractStreamOperator implementation forwards to `output`, which
        // is legitimately null for a SINK-role tail, so an IDLE status emitted by an
        // upstream source (AR-9 withIdleness / markAsTemporarilyIdle) crashed the
        // sink task with a bare NPE (audit 2026-12-30).
    }

    @Override
    public void processBarrier(CheckpointBarrier barrier) throws Exception {
        OperatorSnapshotResult snapshotResult = null;
        Exception snapshotError = null;
        if (barrier.snapshot()) {
            try {
                StateSnapshotContext context = new StateSnapshotContext(barrier.getId(), barrier.getTimestamp());
                snapshotResult = snapshotState(context);

                if (userFunction instanceof CheckpointParticipant) {
                    TaskStateSnapshot participantState = ((CheckpointParticipant) userFunction).saveState(barrier.getId());
                    if (participantState != null && snapshotResult != null) {
                        for (Map.Entry<String, Object> entry : participantState.getOperatorStates().entrySet()) {
                            snapshotResult.putOperatorState("participant-" + entry.getKey(), entry.getValue());
                        }
                        for (Map.Entry<String, Object> entry : participantState.getKeyedStates().entrySet()) {
                            snapshotResult.putKeyedState("participant-" + entry.getKey(), entry.getValue());
                        }
                    }

                    ((CheckpointParticipant) userFunction).prepareCommit(barrier.getId());
                }

                this.lastSnapshotResult = snapshotResult;
            } catch (Exception e) {
                snapshotError = e;
                LOG.error("Snapshot failed for sink operator at checkpoint {}", barrier.getId(), e);
            }
        }
        if (snapshotCallback != null) {
            // R6 AR-01 (plan 2325): error priority FIRST. A saveState/prepareCommit
            // failure AFTER a successful snapshotState must route the TAGGED
            // FAILURE, never a success ACK. Previously the null-check on
            // snapshotResult won the race, so the coordinator durably recorded a
            // checkpoint whose sink-side pending commits never existed — on
            // restore, records past the restored cursor were neither committed
            // nor pending (silent exactly-once loss, "两头落空").
            if (snapshotError != null) {
                OperatorSnapshotResult failureResult = new OperatorSnapshotResult();
                // Stage 45: tag the failure result so the tracker routes the abort
                // to the correct epoch (design §2.8.1 D2).
                failureResult.setCheckpointId(barrier.getId());
                failureResult.setError(snapshotError);
                snapshotCallback.accept(failureResult);
            } else if (snapshotResult != null) {
                snapshotCallback.accept(snapshotResult);
            }
        }
    }

    @Override
    public void close() throws Exception {
        super.close();
        if (userFunction instanceof AutoCloseable) {
            ((AutoCloseable) userFunction).close();
        }
    }

    @Override
    public void notifyCheckpointComplete(long checkpointId) throws Exception {
        if (userFunction instanceof CheckpointParticipant) {
            // Commit is handled by CheckpointCoordinator via finishCommit(epochId, true) path.
            // Skip direct commit() to avoid double commit.
        } else if (userFunction instanceof CheckpointListener) {
            ((CheckpointListener) userFunction).notifyCheckpointComplete(checkpointId);
        }
    }

    @Override
    public void notifyCheckpointAborted(long checkpointId) throws Exception {
        if (userFunction instanceof CheckpointParticipant) {
            // Abort is handled by CheckpointCoordinator via finishCommit(epochId, false) path.
            // Skip direct rollback() — prepared transactions are kept for subsuming commit.
        } else if (userFunction instanceof CheckpointListener) {
            ((CheckpointListener) userFunction).notifyCheckpointAborted(checkpointId);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void restoreState(OperatorSnapshotResult snapshotResult) throws Exception {
        super.restoreState(snapshotResult);
        // P0-3: previously this method invoked restoreFromEpoch with sentinel
        // arguments (-1, null) that immediately cleared the just-restored
        // pendingCommits map, breaking the downstream restoreFromEpoch call
        // dispatched by GraphModelCheckpointExecutor.restoreOperatorsFromState
        // (udf branch). The real epochId restore is now owned solely by that
        // executor path, so here we only rebuild the pendingCommits map from
        // the durable snapshot.
        if (userFunction instanceof TwoPhaseCommitSinkFunction) {
            TwoPhaseCommitSinkFunction<Object> tpcSink = (TwoPhaseCommitSinkFunction<Object>) userFunction;
            if (snapshotResult != null && !snapshotResult.isEmpty()) {
                String pendingKey = "participant-" + TwoPhaseCommitSinkFunction.PENDING_COMMITS_KEY;
                Object raw = snapshotResult.getOperatorState(pendingKey);
                if (raw instanceof Map) {
                    Map<Long, Object> pending = (Map<Long, Object>) raw;
                    tpcSink.setPendingCommits(Collections.synchronizedMap(new TreeMap<>(pending)));
                }
            }
        }
    }
}
