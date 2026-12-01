/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.common.functions.sink;

import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_OPERATION;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_UNSUPPORTED;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.annotations.core.Internal;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.checkpoint.participant.CheckpointParticipant;
import io.nop.stream.core.common.functions.SinkFunction;

@Internal
public abstract class TwoPhaseCommitSinkFunction<IN> implements SinkFunction<IN>, CheckpointParticipant {

    public static final String PENDING_COMMITS_KEY = "pending-commits";

    protected static final Logger LOG = LoggerFactory.getLogger(TwoPhaseCommitSinkFunction.class);

    private Map<Long, Object> pendingCommits;

    /**
     * CRA 8.41 W-03（C2-007）：per-instance in-flight epoch 守卫——finishCommit 的并发双提交
     * check-then-act（containsKey→commit→remove 窗口）使同一 epoch 可能被两个线程各提交一次。
     * 基类守卫保证「运行期并发双提交不可能」（fail-fast 底线）；子类 commit 幂等仍由子类负责
     * （守卫不覆盖持久化重放面——restore 重放/崩溃后重复提交）。与 W-06 的两层关系：W-06 修复
     * 恢复 fanout 单线程调用方串行契约后，本守卫为其 fail-fast 底线，两层防线不互替。
     */
    private final Set<Long> inFlightCommits = ConcurrentHashMap.newKeySet();

    /**
     * WI6 gating defect fix: restored-epoch barrier fence (see
     * {@link #restoreFromEpoch}). Epochs at or below this value are pre-kill
     * history on THIS copy — their stale barriers must not snapshot post-restore
     * records, and their replayed commit notifications must not touch pending
     * state. {@code Long.MIN_VALUE} = no fence (fresh start).
     */
    private volatile long restoredEpochFence = Long.MIN_VALUE;

    /** True when {@code epochId} is pre-kill history on this copy (fenced). */
    protected boolean isFencedEpoch(long epochId) {
        return epochId <= restoredEpochFence;
    }

    /** Package-private test/observability accessor for the fence value. */
    long restoredEpochFence() {
        return restoredEpochFence;
    }

    protected TwoPhaseCommitSinkFunction() {
        this.pendingCommits = Collections.synchronizedMap(new TreeMap<>());
    }

    public abstract void beginTransaction() throws Exception;

    @Override
    public void consume(IN value) throws Exception {
        invoke(value);
    }

    public abstract void invoke(IN value) throws Exception;

    public abstract void preCommit(long checkpointId) throws Exception;

    public abstract void commit(long checkpointId) throws Exception;

    public abstract void rollback() throws Exception;

    /**
     * Abort a transaction that was prepared for an epoch strictly greater than the
     * durable epoch {@code epochId} (i.e. non-durable, in-flight work that the runtime
     * never durably committed). The default implementation delegates to {@link #rollback()}
     * so existing subclasses (including the 13+ test sinks) keep their pre-existing
     * behavior without override. Subclasses that distinguish per-epoch transactions
     * should override this to abort exactly the transaction for {@code epochId}.
     *
     * <p>See {@code checkpoint-design.md} §6.4: durable-but-not-committed transactions
     * must NOT be aborted here — they are re-committed by {@link #restoreFromEpoch}.
     */
    public void abort(long epochId) throws Exception {
        rollback();
    }

    public void recover(long checkpointId) throws Exception {
        rollback();
        beginTransaction();
    }

    public Map<Long, Object> getPendingCommits() {
        return pendingCommits;
    }

    public void setPendingCommits(Map<Long, Object> pending) {
        // RL-5 (R16-AR-11): defensively wrap the incoming map so the class-internal
        // synchronization contract (invariant #2) holds no matter what the caller passes.
        // Callers that already pass a synchronized map (e.g. StreamSinkOperator.restoreState)
        // simply get a harmless double wrap.
        //
        // Key normalization: the local-storage JSON checkpoint round-trip turns the
        // TreeMap<Long, Object> keys into Strings (JSON object keys are strings); a
        // restored map with String keys would blow up later with ClassCastException
        // in restoreFromEpoch/commit. Normalize every key to Long here.
        Map<Long, Object> normalized = new TreeMap<>();
        for (Map.Entry<?, ?> entry : pending.entrySet()) {
            Object key = entry.getKey();
            Long epochId;
            if (key instanceof Number) {
                epochId = ((Number) key).longValue();
            } else {
                epochId = Long.parseLong(String.valueOf(key));
            }
            normalized.put(epochId, entry.getValue());
        }
        this.pendingCommits = Collections.synchronizedMap(new TreeMap<>(normalized));
    }

    /**
     * Returns the sink-function instance to be used by the parallel subtask identified by
     * {@code subtaskIndex} (the per-subtask instantiation face consumed by the
     * wrapping operator's {@code OperatorProvider} inside {@code setup(SubtaskCtx)}).
     *
     * <p>A two-phase-commit sink holds per-subtask mutable state (the current-epoch buffer
     * and the {@code pendingCommits} map keyed by epoch). Sharing one instance across
     * subtasks makes every subtask's {@code saveState(epochId)} write the SAME
     * {@code pendingCommits[epochId]} entry, so later subtasks silently overwrite earlier
     * subtasks' batches — exactly-once is broken. Subclasses deployed with
     * {@code parallelism > 1} must therefore return an independent copy whose mutable
     * state (buffer, pendingCommits) is fresh, carrying the subtask identity for
     * per-subtask commit keys / output paths.
     *
     * <p><strong>Default behavior:</strong> returns {@code this} for subtask 0 (the
     * template instance is never shared with another subtask in that case) and throws
     * {@link StreamException} with {@code ERR_STREAM_UNSUPPORTED} for
     * {@code subtaskIndex > 0} — No-Silent-No-Op:
     * a subclass that would be silently shared across subtasks fails loudly instead
     * (mirroring {@code StreamOperator#provider()}).
     *
     * @param subtaskIndex the runtime subtask/task index (0..parallelism-1)
     * @return the sink instance for the given subtask (independent copy for subclasses
     *         with per-subtask state)
     * @throws StreamException ({@code ERR_STREAM_UNSUPPORTED}) if {@code subtaskIndex > 0}
     *         and the subclass did not override this method
     */
    public TwoPhaseCommitSinkFunction<IN> forSubtaskIndex(int subtaskIndex) {
        if (subtaskIndex > 0) {
            throw new StreamException(ERR_STREAM_UNSUPPORTED).param(ARG_OPERATION, getClass().getName() + " does not implement forSubtaskIndex(int). "
                            + "Parallel subtasks would silently share the 2PC pendingCommits state, "
                            + "overwriting each other's batches (exactly-once violation). "
                            + "Override forSubtaskIndex(int) to return an independent copy.");
        }
        return this;
    }

    /**
     * Identity-aware variant of {@link #forSubtaskIndex(int)}: produces the sink instance
     * for the parallel subtask identified by the deployment {@link TaskLocation}.
     * Sinks that key external state by job/vertex identity (e.g. the JDBC 2PC sink's
     * ledger namespace) override this variant; the default delegates to
     * {@link #forSubtaskIndex(int)} with the location's task index so index-only
     * subclasses (file 2PC sink) keep their behavior unchanged.
     *
     * @param location the deployment task location (non-null)
     * @return the sink instance for the given task location
     */
    @Internal
    public TwoPhaseCommitSinkFunction<IN> forTaskLocation(TaskLocation location) {
        return forSubtaskIndex(location.getTaskIndex());
    }

    @Override
    public TaskStateSnapshot saveState(long epochId) throws Exception {
        TaskStateSnapshot snapshot = new TaskStateSnapshot(new TaskLocation(), epochId);
        // RL-4 (R16-AR-1): the defensive copy iterates pendingCommits, so it must hold the
        // monitor — otherwise a concurrent commit/abort mutation can throw CME or tear the
        // snapshot (checkpoint snapshot is the sole recovery source for the 2PC sink).
        Map<Long, Object> copy;
        synchronized (pendingCommits) {
            copy = new TreeMap<>(pendingCommits);
        }
        snapshot.putOperatorState(PENDING_COMMITS_KEY, copy);
        return snapshot;
    }

    @Override
    public void prepareCommit(long epochId) throws Exception {
        preCommit(epochId);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void finishCommit(long epochId, boolean success) throws Exception {
        // Restored-epoch fence: the coordinator's failed-commit retry replays
        // pre-kill epochs at the recovered subtask; touching pending state for a
        // fenced epoch would either no-op (correct) or pair a stale epoch id with
        // post-restore data (the Parallel2Pc data-loss face).
        if (isFencedEpoch(epochId)) {
            return;
        }
        Map<Long, Object> pending = getPendingCommits();

        if (success) {
            if (pending != null && !pending.isEmpty()) {
                TreeMap<Long, Object> toCommit;
                synchronized (pending) {
                    toCommit = new TreeMap<>();
                    for (Map.Entry<Long, Object> entry : pending.entrySet()) {
                        if (entry.getKey() <= epochId) {
                            toCommit.put(entry.getKey(), entry.getValue());
                        }
                    }
                }
                for (Map.Entry<Long, Object> entry : toCommit.entrySet()) {
                    Long eid = entry.getKey();
                    synchronized (pending) {
                        if (!pending.containsKey(eid))
                            continue;
                    }
                    if (!beginInFlight(eid)) {
                        continue;
                    }
                    try {
                        commit(eid);
                        synchronized (pending) {
                            pending.remove(eid);
                        }
                    } finally {
                        endInFlight(eid);
                    }
                }
            } else {
                if (beginInFlight(epochId)) {
                    try {
                        commit(epochId);
                    } finally {
                        endInFlight(epochId);
                    }
                }
            }
        }
    }

    /**
     * CRA 8.41 W-03：in-flight 守卫登记——add 失败 = 另一线程正在提交同一 epoch（或同 epoch 在飞）
     * → 本线程跳过（去重达成，WARN 可观测）。与 {@link #endInFlight} 必须成对（finally 承载）。
     */
    private boolean beginInFlight(long epochId) {
        if (!inFlightCommits.add(epochId)) {
            LOG.warn("Concurrent commit skipped for epoch={} (already in flight by another thread)", epochId);
            return false;
        }
        return true;
    }

    private void endInFlight(long epochId) {
        inFlightCommits.remove(epochId);
    }

    /**
     * Restore the sink from a given durable {@code epochId}.
     *
     * <p>This method consumes the in-memory {@link #getPendingCommits()} map that the
     * upstream {@code StreamSinkOperator.restoreState} has already rebuilt from the
     * durable checkpoint (the {@code participant-" + PENDING_COMMITS_KEY} operator-state
     * entry). It then separates durable-but-not-committed pending transactions
     * ({@code epochId <= N}, committed on restore to honor exactly-once) from non-durable
     * in-flight transactions ({@code epochId > N}, aborted since they were never durable).
     *
     * <p>Implements {@code checkpoint-design.md} §6.4 invariant: durable-but-not-committed
     * sink transactions MUST be re-committed, not blindly rolled back. The prior
     * implementation blindly called {@link #rollback()} N times on the same current tx
     * and then {@code pending.clear()} — that silently dropped durable pending
     * transactions and broke exactly-once.
     *
     * <p>Signature strategy: a new {@link #abort(long)} method (with a default
     * implementation delegating to {@link #rollback()}) is added so 13+ existing test
     * subclasses that only override {@code rollback()} continue to work — the per-epoch
     * abort path stays equivalent to the previous rollback path for them, but durable
     * pending transactions ({@code epochId <= N}) are now committed via {@link #commit(long)}.
     *
     * @param epochId the durable epoch restored from the checkpoint
     * @param state   the task-level state snapshot (not used by this base implementation;
     *                the per-sink pending map has already been rebuilt upstream)
     */
    @Override
    public void restoreFromEpoch(long epochId, TaskStateSnapshot state) throws Exception {
        // WI6 gating defect fix (plan 2591 / Parallel2Pc drill): after an in-place
        // recovery the upstream still replays PRE-KILL in-flight barriers (cpId
        // 0..restoredEpoch). Without a fence those stale barriers snapshot the
        // POST-restore records into pendingCommits[staleEpoch], and the
        // coordinator's failed-commit retry then commits that key — the ledger
        // guard sees the epoch as already committed and silently DROPS the new
        // data (exactly-once loss). Everything at or below the restored epoch is
        // pre-kill history: fenced out of snapshot/commit faces.
        //
        // 2026-11-29 audit OA-5 fix: the fence is MONOTONIC. Vision invariant #6
        // allows an explicit-savepoint restore from an OLDER retained epoch
        // (S < N) after an in-place recovery to N; a direct assignment would
        // lower the fence and reopen the stale-barrier window for epochs in
        // (S, N]. max() keeps the fence at the highest epoch this instance has
        // ever restored from.
        this.restoredEpochFence = Math.max(this.restoredEpochFence, epochId);
        Map<Long, Object> pending = getPendingCommits();
        if (pending != null && !pending.isEmpty()) {
            TreeMap<Long, Object> toCommit = new TreeMap<>();
            TreeMap<Long, Object> toAbort = new TreeMap<>();
            synchronized (pending) {
                for (Map.Entry<Long, Object> entry : pending.entrySet()) {
                    Long eid = entry.getKey();
                    if (eid <= epochId) {
                        toCommit.put(eid, entry.getValue());
                    } else {
                        toAbort.put(eid, entry.getValue());
                    }
                }
            }

            for (Map.Entry<Long, Object> entry : toCommit.entrySet()) {
                Long eid = entry.getKey();
                if (!beginInFlight(eid)) {
                    continue;
                }
                try {
                    commit(eid);
                } catch (Exception e) {
                    LOG.error("Commit failed for durable pending transaction epoch={} on restore; "
                            + "retaining in pending for subsuming commit", eid, e);
                    continue;
                } finally {
                    endInFlight(eid);
                }
                synchronized (pending) {
                    pending.remove(eid);
                }
            }

            for (Map.Entry<Long, Object> entry : toAbort.entrySet()) {
                Long eid = entry.getKey();
                try {
                    abort(eid);
                } catch (Exception e) {
                    LOG.warn("Abort failed for non-durable pending transaction epoch={} on restore", eid, e);
                }
                synchronized (pending) {
                    pending.remove(eid);
                }
            }
        }
        beginTransaction();
    }
}
