/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.execution;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.annotations.core.Internal;
import io.nop.stream.core.checkpoint.CheckpointBarrier;
import io.nop.stream.core.checkpoint.CheckpointType;
import io.nop.stream.core.checkpoint.ChannelState;
import io.nop.stream.core.checkpoint.OperatorSnapshotResult;
import io.nop.stream.core.checkpoint.OperatorStateMapping;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.core.checkpoint.TaskEpochSnapshot;
import io.nop.stream.core.operators.AbstractStreamOperator;
import io.nop.stream.core.operators.StreamOperator;
import io.nop.stream.core.operators.StreamSourceOperator;

/**
 * Tracks ACK state for {@code >= 1} in-flight checkpoints
 * simultaneously. Each in-flight epoch owns an independent {@link EpochAckState}
 * (ACK counter + snapshot), keyed by {@code checkpointId}. ACK routing is driven
 * by {@link OperatorSnapshotResult#getCheckpointId()} (design §2.8.1); when the
 * result carries no id (legacy/test callers), the tracker falls back to the
 * most-recently-triggered in-flight epoch (single-in-flight back-compat).
 */
@Internal
public class CheckpointBarrierTracker {

    private static final Logger LOG = LoggerFactory.getLogger(CheckpointBarrierTracker.class);

    /**
     * Parallel2Pc recovery protocol: operator-state key under which the
     * per-channel durable consumption cursors ride the checkpoint snapshot
     * (see {@link #setChannelCursors}). Shared with the runtime restore path
     * ({@code RemoteTaskDeploySupport}).
     */
    public static final String INPUT_CHANNEL_CURSORS_KEY = "input-channel-cursors";

    private final TaskLocation taskLocation;
    private final List<StreamOperator<?>> operators;
    private final List<OperatorStateMapping> stateMappings;
    private final Consumer<TaskStateSnapshot> completionCallback;
    /**
     * Error channel invoked when an operator snapshot reports
     * {@link OperatorSnapshotResult#hasError()}. Receives the checkpointId and the
     * cause so the coordinator can abort the matching runtime-side pending
     * checkpoint (runtime.checkpoint.PendingCheckpoint). When set, the tracker
     * forwards the error to this callback instead of treating the failed ACK as a
     * successful snapshot. Nullable for back-compat with test constructors
     * that do not inject an abort sink.
     */
    private final CheckpointFailureListener abortCallback;

    /**
     * Per-epoch in-flight ACK tracking. LinkedHashMap preserves trigger
     * order so the "most-recent in-flight" fallback and channel-state attach
     * (single-in-flight unaligned) are well-defined.
     */
    private final Map<Long, EpochAckState> inFlight = new LinkedHashMap<>();

    public CheckpointBarrierTracker(TaskLocation taskLocation,
                                    List<StreamOperator<?>> operators,
                                    List<OperatorStateMapping> stateMappings,
                                    Consumer<TaskStateSnapshot> completionCallback) {
        this(taskLocation, operators, stateMappings, completionCallback, null);
    }

    public CheckpointBarrierTracker(TaskLocation taskLocation,
                                    List<StreamOperator<?>> operators,
                                    Consumer<TaskStateSnapshot> completionCallback) {
        this(taskLocation, operators, Collections.emptyList(), completionCallback, null);
    }

    /**
     * Full constructor with an explicit abort/error channel.
     *
     * <p>When {@code abortCallback} is non-null, an operator ACK whose
     * {@link OperatorSnapshotResult} carries an error routes the error through the
     * abort callback (and does NOT deliver {@code snapshotToDeliver} as a successful
     * snapshot). This closes the silent-corruption path where snapshot failures
     * were treated as successful ACKs.
     */
    public CheckpointBarrierTracker(TaskLocation taskLocation,
                                    List<StreamOperator<?>> operators,
                                    List<OperatorStateMapping> stateMappings,
                                    Consumer<TaskStateSnapshot> completionCallback,
                                    CheckpointFailureListener abortCallback) {
        this.taskLocation = taskLocation;
        this.operators = operators;
        this.stateMappings = stateMappings;
        this.completionCallback = completionCallback;
        this.abortCallback = abortCallback;
    }

    /**
     * Registers a new in-flight epoch. Does not reject when another
     * checkpoint is in-flight — each epoch gets its own {@link EpochAckState}.
     * Concurrent in-flight count is bounded by the Coordinator-side
     * {@code maxConcurrentCheckpoints} gating (this tracker does not enforce a cap).
     *
     * @return {@code false} only if {@code checkpointId} is already in-flight
     *         (duplicate trigger) or the source operator rejects the barrier
     */
    public boolean triggerCheckpoint(long checkpointId, long timestamp, CheckpointType type) throws Exception {
        // CRA 8.41 W-08（C2-008 审计面/C10-013）：拆两段——登记段（锁内：纯登记簿操作，裁定①「锁内禁
        // 未知代码/阻塞调用」叶锁纪律成立）+ 执行段（锁外：offerBarrier 直通分支的 injectBarrier→
        // snapshotState 可能持源锁数秒，ACK 线程（acknowledgeOperator synchronized）不再被快照时长
        // 串行化）。登记先于 offerBarrier——出锁执行期间到达的 ACK 按 id 命中正常路由；拒绝回滚对齐
        // 既有 :133/:143 形状，回滚窗口内已到达 ACK 走既有 stale/duplicate 丢弃分支（trigger 返回
        // false、无消费者期待，可接受）。
        TaskStateSnapshot snapshot;
        CheckpointBarrier barrier;
        StreamOperator<?> head = null;
        synchronized (this) {
            if (inFlight.containsKey(checkpointId)) {
                LOG.debug("Duplicate trigger for checkpoint {} (already in-flight); ignoring", checkpointId);
                return false;
            }

            int count = 0;
            for (StreamOperator<?> op : operators) {
                if (op instanceof AbstractStreamOperator) {
                    count++;
                }
            }
            snapshot = new TaskStateSnapshot(taskLocation, checkpointId);
            inFlight.put(checkpointId, new EpochAckState(checkpointId, count, snapshot));

            barrier = new CheckpointBarrier(checkpointId, timestamp, type);

            if (!operators.isEmpty()) {
                head = operators.get(0);
            }
        }

        // 执行段（锁外）：barrier 投递与快照副作用不再持有 TRK 监视器
        if (head instanceof StreamSourceOperator) {
            boolean accepted = ((StreamSourceOperator<?>) head).offerBarrier(barrier);
            if (!accepted) {
                rollbackRegistration(checkpointId, "source operator rejected barrier");
                return false;
            }
        } else if (head instanceof io.nop.stream.core.operators.SourceReaderOperator) {
            // FLIP-27 style source path — deliver the barrier via the
            // SourceReaderOperator's mailbox-driven handoff.
            boolean accepted = ((io.nop.stream.core.operators.SourceReaderOperator<?>) head)
                    .offerBarrier(barrier);
            if (!accepted) {
                rollbackRegistration(checkpointId, "source reader operator rejected barrier");
                return false;
            }
        }

        return true;
    }

    private void rollbackRegistration(long checkpointId, String reason) {
        synchronized (this) {
            inFlight.remove(checkpointId);
        }
        LOG.warn("Checkpoint {} rejected: {}", checkpointId, reason);
    }

    public void acknowledgeOperator(int operatorIndex, OperatorSnapshotResult snapshot) {
        Consumer<TaskStateSnapshot> callbackToFire = null;
        TaskStateSnapshot snapshotToDeliver = null;
        long abortCheckpointId = -1L;
        Exception abortError = null;

        synchronized (this) {
            // Route the ACK to its epoch (by carried id, most-recent fallback).
            EpochAckState state = routeAckToEpoch(operatorIndex, snapshot);

            // Validate: stale/duplicate epoch, over-acknowledged epoch, and
            // per-operator duplicate ACKs are all ignored (logged, no state change).
            if (state == null) {
                LOG.debug("Ignoring stale/duplicate ACK from operator {} (cpId={}; no matching in-flight epoch)",
                        operatorIndex, (snapshot != null) ? snapshot.getCheckpointId() : -1L);
                return;
            }

            if (state.operatorsToAck.get() <= 0) {
                LOG.debug("Ignoring duplicate ACK from operator {} for checkpoint {} (already fully acknowledged)",
                        operatorIndex, state.checkpointId);
                return;
            }

            // De-duplicate ACKs PER OPERATOR. The counter
            // counts DISTINCT operators; a duplicate snapshot callback / at-least-once
            // redelivery for an already-acknowledged operator must be ignored —
            // otherwise N-1 real ACKs + 1 duplicate completed the epoch with a missing
            // operator snapshot (silent exactly-once break).
            if (!state.acknowledgedOperators.add(operatorIndex)) {
                LOG.debug("Ignoring duplicate ACK from operator {} for checkpoint {} (operator already acknowledged)",
                        operatorIndex, state.checkpointId);
                return;
            }

            // Fail-fast on snapshot error, routed to the correct epoch.
            if (snapshot != null && snapshot.hasError()) {
                abortError = snapshot.getError();
                abortCheckpointId = state.checkpointId;
                LOG.error("Operator {} reported snapshot failure for checkpoint {} (abortError={})",
                        operatorIndex, abortCheckpointId,
                        abortError == null ? "n/a" : abortError.getMessage(), abortError);
                // Remove ONLY this epoch (mirrors notifyCheckpointAborted semantics).
                inFlight.remove(state.checkpointId);
            } else {
                // Successful ACK — a real snapshot, or null (= empty success ACK).
                if (snapshot != null) {
                    migrateOperatorStates(state, operatorIndex, snapshot);
                }
                callbackToFire = completeEpochIfLastAck(state);
                if (callbackToFire != null) {
                    snapshotToDeliver = state.snapshot;
                }
            }
        }

        fireAckCallbacks(operatorIndex, abortCheckpointId, abortError, callbackToFire, snapshotToDeliver);
    }

    /**
     * Routes an operator ACK to its in-flight epoch.
     *
     * <p>Route by the checkpoint id carried on the result (design
     * §2.8.1). Valid ids are &gt;= 0 (the coordinator's counter starts at 0);
     * -1 means unset (legacy caller that did not tag the result) — those route to
     * the most-recently-triggered in-flight epoch. The fallback is only correct
     * for the single-in-flight legacy contract; production snapshotState always
     * tags the result (design §2.8.1 D2).
     *
     * @return the owning epoch, or {@code null} when no epoch matches
     */
    private EpochAckState routeAckToEpoch(int operatorIndex, OperatorSnapshotResult snapshot) {
        long cpId = (snapshot != null) ? snapshot.getCheckpointId() : -1L;
        if (cpId >= 0) {
            return inFlight.get(cpId);
        }
        EpochAckState state = mostRecentInFlight();
        if (state != null && inFlight.size() > 1) {
            LOG.warn("ACK from operator {} carries no checkpointId while {} epochs are in-flight; "
                    + "routing to most-recent epoch {} (ambiguous — production path should tag the result)",
                    operatorIndex, inFlight.size(), state.checkpointId);
        }
        return state;
    }

    /**
     * Migrates an operator snapshot's states into the owning epoch's
     * {@link TaskStateSnapshot}. Operator states are namespaced under the
     * operator's state key; keyed states under the operator's keyed-state storage
     * key when one is mapped, under their raw keys otherwise.
     */
    private void migrateOperatorStates(EpochAckState state, int operatorIndex,
                                       OperatorSnapshotResult snapshot) {
        TaskStateSnapshot snap = state.snapshot;
        String opStateKey = getOperatorStateKey(operatorIndex);
        if (snapshot.getOperatorStates() != null && !snapshot.getOperatorStates().isEmpty()) {
            for (Map.Entry<String, Object> entry : snapshot.getOperatorStates().entrySet()) {
                snap.putOperatorState(opStateKey + "-" + entry.getKey(), entry.getValue());
            }
        }
        String keyedKey = getKeyedStateStorageKey(operatorIndex);
        if (keyedKey != null && snapshot.getKeyedStates() != null) {
            for (Map.Entry<String, Object> entry : snapshot.getKeyedStates().entrySet()) {
                snap.putKeyedState(keyedKey + "-" + entry.getKey(), entry.getValue());
            }
        } else if (snapshot.getKeyedStates() != null) {
            // R6 KR-07 (plan 2324): namespace under the operator prefix instead of
            // the raw key. The raw key ("keyed-state" from
            // AbstractStreamOperator.snapshotState) is IDENTICAL for every keyed
            // operator in the chain — process->process, cep->process and
            // join->process chains all have more than one, and putKeyedState would
            // let the last writer erase every earlier operator's keyed snapshot.
            // The restore side (RescaleStateAssembler.buildSnapshotFromTaskState)
            // reads this prefix first and falls back to the raw key for old epochs.
            for (Map.Entry<String, Object> entry : snapshot.getKeyedStates().entrySet()) {
                snap.putKeyedState(opStateKey + "-keyed-" + entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * Decrements the epoch's distinct-operator ACK counter and, when the last
     * operator has acknowledged, removes the epoch from the in-flight map.
     * Merged tail of the previously duplicated completion blocks (real snapshot
     * and empty-success ACK paths completed the epoch identically).
     *
     * @return the completion callback to fire, or {@code null} while the epoch
     *         stays in-flight (or when no completion callback is configured)
     */
    private Consumer<TaskStateSnapshot> completeEpochIfLastAck(EpochAckState state) {
        if (state.operatorsToAck.decrementAndGet() != 0) {
            return null;
        }
        inFlight.remove(state.checkpointId);
        return completionCallback;
    }

    /**
     * Fires the post-ACK callbacks OUTSIDE the tracker lock: the abort channel
     * for a failed snapshot first (a failing abort callback is logged and
     * must not prevent the completion callback), then the epoch completion
     * callback.
     */
    private void fireAckCallbacks(int operatorIndex, long abortCheckpointId, Exception abortError,
                                  Consumer<TaskStateSnapshot> callbackToFire,
                                  TaskStateSnapshot snapshotToDeliver) {
        if (abortError != null && abortCallback != null) {
            try {
                abortCallback.reportFailure(abortCheckpointId, abortError);
            } catch (Exception e) {
                LOG.error("abortCallback itself failed for checkpoint {} at operator {}",
                        abortCheckpointId, operatorIndex, e);
            }
        }
        if (callbackToFire != null && snapshotToDeliver != null) {
            callbackToFire.accept(snapshotToDeliver);
        }
    }

    private String getOperatorStateKey(int operatorIndex) {
        if (stateMappings != null) {
            for (OperatorStateMapping mapping : stateMappings) {
                if (mapping.getOperatorIndex() == operatorIndex) {
                    return mapping.getOperatorStateKey();
                }
            }
        }
        return "operator-" + operatorIndex;
    }

    private String getKeyedStateStorageKey(int operatorIndex) {
        if (stateMappings != null) {
            for (OperatorStateMapping mapping : stateMappings) {
                if (mapping.getOperatorIndex() == operatorIndex) {
                    return mapping.hasKeyedState() ? mapping.getKeyedStateStorageKey() : null;
                }
            }
        }
        return null;
    }

    public TaskLocation getTaskLocation() {
        return taskLocation;
    }

    public long getTaskId() {
        return taskLocation != null ? taskLocation.getTaskIndex() : -1;
    }

    /**
     * Returns the highest in-flight checkpoint id, or {@code -1} when no
     * checkpoint is in-flight. Preserves the legacy single-in-flight contract used
     * by existing tests (id of the active epoch, -1 after completion/abort/error).
     *
     * <p>Synchronized like its sibling readers: {@code inFlight} is a plain
     * LinkedHashMap mutated under the monitor, so an unsynchronized iteration
     * racing trigger/ack/abort would risk CME or an inconsistent max.
     */
    public synchronized long getCurrentCheckpointId() {
        long max = -1L;
        for (Long id : inFlight.keySet()) {
            if (id > max) {
                max = id;
            }
        }
        return max;
    }

    /**
     * Whether any checkpoint is currently in-flight (used by the
     * epoch-aware abort handler to decide whether to cancel the task thread).
     */
    public synchronized boolean hasInFlightCheckpoints() {
        return !inFlight.isEmpty();
    }

    /**
     * Snapshot of the currently in-flight checkpoint ids (for tests and
     * observability). Order is trigger order.
     */
    public synchronized List<Long> getInFlightCheckpointIds() {
        return new java.util.ArrayList<>(inFlight.keySet());
    }

    /**
     * Aborts a specific epoch ONLY. Removes that epoch's ACK tracking
     * without disturbing other in-flight epochs (epoch-precise abort, design
     * §2.8.1). Other pending epochs continue to receive ACKs normally.
     */
    public synchronized void notifyCheckpointAborted(long checkpointId) {
        EpochAckState removed = inFlight.remove(checkpointId);
        if (removed != null) {
            LOG.debug("Tracker aborting checkpoint {} for task {} ({} epoch(s) still in-flight)",
                    checkpointId, taskLocation, inFlight.size());
        }
    }

    /**
     * Unaligned checkpoint: attaches channel state to the current
     * in-flight snapshot. Channel state flows on the <em>barrier ACK path</em>
     * (not {@code triggerCheckpoint()}, which runs at initiation before channel
     * state exists): the task thread receives the unaligned barrier from
     * {@code InputGate.read()}, pulls the captured {@link ChannelState} off the
     * gate, and hands it here so it is persisted within the {@link TaskEpochSnapshot}.
     *
     * <p>Attaches to the most-recently-triggered in-flight epoch.
     * Unaligned stays single-in-flight (design §2.8.1), so when channel state
     * arrives there is exactly one in-flight epoch.
     *
     * <p>No-op when there is no active checkpoint or when the channel state is
     * null/empty. Promotes the snapshot to a {@link TaskEpochSnapshot} if needed
     * so the channel-state field is available.
     */
    public synchronized void setChannelState(ChannelState channelState) {
        EpochAckState state = mostRecentInFlight();
        if (state == null || channelState == null || channelState.isEmpty()) {
            return;
        }
        attachChannelState(state, channelState);
    }

    /**
     * AR-11 fix (2026-12-01 audit): epoch-EXPLICIT attach. The legacy
     * {@link #setChannelState(ChannelState)} / {@link #setChannelCursors(Map)}
     * attached to {@code mostRecentInFlight()} — with maxConcurrent>1 the
     * cursors/state of completed epoch N landed on the newest in-flight epoch
     * N+1 (epoch N lost its cut; N+1 inherited a stale one). The task thread
     * now passes the barrier id it just read.
     */
    public synchronized void setChannelStateForEpoch(long checkpointId, ChannelState channelState) {
        attachChannelState(resolveEpochForAttach(checkpointId), channelState);
    }

    public synchronized void setChannelCursorsForEpoch(long checkpointId,
                                                       java.util.Map<Integer, Long> cursors) {
        EpochAckState state = resolveEpochForAttach(checkpointId);
        if (state == null || cursors == null || cursors.isEmpty()) {
            return;
        }
        state.snapshot.putOperatorState(INPUT_CHANNEL_CURSORS_KEY, new java.util.TreeMap<>(cursors));
    }

    /**
     * AR-11 attach resolution: the entry for {@code checkpointId} exactly; if
     * that epoch is not (yet/anymore) in flight — e.g. the attach runs before
     * the tracker first observed the barrier — the newest entry whose id is
     * NOT GREATER than the checkpoint id (an earlier epoch must never inherit
     * a later epoch's cut).
     *
     * <p>EPOCH-ATTACH-C (plan 2026-12-02 Phase 4): when no in-flight entry with
     * id {@code <= checkpointId} exists (the only remaining entries are
     * LATER epochs), the resolution now returns {@code null} — the attachment
     * no-ops — instead of falling back to {@link #mostRecentInFlight()},
     * which handed the cut to a later epoch and violated the javadoc
     * invariant above. Rationale for drop-over-fail: the tracker runs on the
     * task's barrier path where a throw would abort checkpoint coordination;
     * the cut is dropped WITHOUT corrupting a later epoch, and the loss is
     * surfaced as a WARN.
     */
    private EpochAckState resolveEpochForAttach(long checkpointId) {
        EpochAckState exact = inFlight.get(checkpointId);
        if (exact != null) {
            return exact;
        }
        EpochAckState best = null;
        for (Map.Entry<Long, EpochAckState> e : inFlight.entrySet()) {
            if (e.getKey() <= checkpointId && (best == null || e.getKey() > bestEpochId(best))) {
                best = e.getValue();
            }
        }
        if (best == null && !inFlight.isEmpty()) {
            LOG.warn(
                    "EPOCH-ATTACH-C: attach for checkpoint {} has no in-flight epoch with id <= it "
                            + "(in-flight ids > cpId); dropping the cut instead of attaching it to a LATER epoch",
                    checkpointId);
        }
        return best;
    }

    private long bestEpochId(EpochAckState state) {
        for (Map.Entry<Long, EpochAckState> e : inFlight.entrySet()) {
            if (e.getValue() == state) {
                return e.getKey();
            }
        }
        return Long.MIN_VALUE;
    }

    private void attachChannelState(EpochAckState state, ChannelState channelState) {
        if (state == null || channelState == null || channelState.isEmpty()) {
            return;
        }
        TaskStateSnapshot snap = state.snapshot;
        TaskEpochSnapshot epoch = TaskEpochSnapshot.fromTaskStateSnapshot(snap);
        epoch.setChannelState(channelState);
        if (snap != epoch) {
            state.snapshot = epoch;
        }
    }

    /**
     * Parallel2Pc recovery protocol (2026-11-29 residual fix): attaches the
     * per-channel durable consumption cursors captured at aligned-barrier
     * completion (see {@code InputGate#consumePendingChannelCursors}) to the
     * current in-flight snapshot as the operator-state entry
     * {@value #INPUT_CHANNEL_CURSORS_KEY}. The recovery redeploy path reads the
     * entry back and uses it as the re-subscription start cursor of the durable
     * input channels, so the queue backlog replay delivers exactly the
     * post-cut records once (pre-cut records are already reflected in the
     * checkpointed operator state — re-delivering them re-derives committed
     * outputs, the duplicate-commit face of the Parallel2Pc convergence
     * failure).
     *
     * <p>Same most-recent-epoch attachment contract as {@link #setChannelState}.
     * No-op when there is no in-flight epoch or the map is null/empty.
     */
    public synchronized void setChannelCursors(java.util.Map<Integer, Long> cursors) {
        EpochAckState state = mostRecentInFlight();
        if (state == null || cursors == null || cursors.isEmpty()) {
            return;
        }
        state.snapshot.putOperatorState(INPUT_CHANNEL_CURSORS_KEY, new java.util.TreeMap<>(cursors));
    }

    private EpochAckState mostRecentInFlight() {
        EpochAckState last = null;
        for (EpochAckState s : inFlight.values()) {
            last = s;
        }
        return last;
    }

    /**
     * Per-epoch ACK tracking entry. Each in-flight checkpoint owns an
     * independent counter and snapshot so ACKs for different epochs never pollute
     * each other.
     *
     * <p>{@code acknowledgedOperators} records WHICH
     * operators have already ACKed this epoch — the completion counter counts
     * distinct operators only, so a duplicate ACK never double-decrements it.
     */
    private static final class EpochAckState {
        final long checkpointId;
        final AtomicInteger operatorsToAck;
        final java.util.Set<Integer> acknowledgedOperators = new java.util.HashSet<>();
        TaskStateSnapshot snapshot; // mutable: channel-state promotion may replace it

        EpochAckState(long checkpointId, int operatorsToAck, TaskStateSnapshot snapshot) {
            this.checkpointId = checkpointId;
            this.operatorsToAck = new AtomicInteger(operatorsToAck);
            this.snapshot = snapshot;
        }
    }
}
