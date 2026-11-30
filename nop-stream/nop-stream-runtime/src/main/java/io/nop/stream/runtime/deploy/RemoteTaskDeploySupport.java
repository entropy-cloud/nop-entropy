/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.deploy;

import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.stream.core.checkpoint.CheckpointPlan;
import io.nop.stream.core.checkpoint.OperatorStateMapping;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.common.state.backend.IStateBackend;
import io.nop.stream.core.common.state.backend.memory.MemoryStateBackend;
import io.nop.stream.core.execution.CheckpointBarrierTracker;
import io.nop.stream.core.execution.CheckpointFailureListener;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.StreamTaskInvokable;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.model.StreamModelFingerprint;
import io.nop.stream.core.operators.AbstractStreamOperator;
import io.nop.stream.core.operators.StreamOperator;
import io.nop.stream.runtime.checkpoint.CheckpointPlanBuilder;
import io.nop.stream.runtime.execution.GraphModelCheckpointExecutor;
import io.nop.stream.runtime.protocol.TaskDeploymentDescriptor;
import io.nop.stream.runtime.taskmanager.TaskManager;

import java.util.Map;

/**
 * Item 14 (composite-scenario distributed): TM-side checkpoint wiring for the
 * remote-deploy path. Before this, {@code TaskManager.deployTask} built the
 * invokable via {@code SubtaskPlanBuilder} but never attached a
 * {@link CheckpointBarrierTracker} — the {@code triggerCheckpoint} RPC's barrier
 * was silently dropped ("No barrier tracker for ..."), checkpoint ACKs never
 * flowed back, and operator state was never restored from the shared checkpoint
 * storage on recovery redeploy. This class closes those three gaps so that a
 * remotely-deployed subtask is checkpoint-reachable exactly like a LOCAL one:
 *
 * <ol>
 *   <li><b>State backend provisioning</b> — operators with managed keyed state
 *       get a {@link MemoryStateBackend} (the LOCAL default when the checkpoint
 *       config carries none), sized with the descriptor's key-group bound so
 *       routing/ownership parity holds. R6 plan 2324 correction: provisioning
 *       sets the operator's state-backend FACTORY, not a created keyed backend
 *       (keyed backends only materialize in open()); the restore-side rescale
 *       detection therefore does NOT depend on any plan-time keyed marker — it
 *       is driven by the checkpoint payload itself
 *       ({@code GraphModelCheckpointExecutor.snapshotHasKeyedState}).</li>
 *   <li><b>Barrier tracker + ACK wiring</b> — a tracker is attached to the
 *       invokable whose completion callback sends the
 *       {@code io.nop.stream.runtime.protocol.CheckpointAckMessage} back to
 *       the coordinator over the control RPC (the TM analog of the LOCAL
 *       {@code wireTaskCheckpointPipeline} callback that calls
 *       {@code coordinator.acknowledgeTask} in-process).</li>
 *   <li><b>Restore-on-deploy</b> — when the deployment descriptor carries a
 *       {@code checkpointRestorePath}, the subtask's operator state is restored
 *       from the latest durable epoch in the shared
 *       {@code LocalFileCheckpointStorage} directory (manifest-first), honoring
 *       restore-time parallelism rescale via KeyGroupRange routing. Restore runs
 *       BEFORE {@code setInvokable} so the task thread never processes a record
 *       against pre-restore state.</li>
 * </ol>
 *
 * <p>Commit notification completes the loop coordinator→TM: see
 * {@code TaskManager.notifyCheckpointComplete} (drives the local 2PC sink
 * participants) and {@code JobCoordinator.registerDistributedCommitForwarder}
 * (fans the notification out on every durable checkpoint).
 */
public final class RemoteTaskDeploySupport {

    private static final Logger LOG = LoggerFactory.getLogger(RemoteTaskDeploySupport.class);

    /** The pipeline id used by the coordinator's TaskLocation family. */
    static final String DEFAULT_PIPELINE_ID = "pipeline-0";

    private RemoteTaskDeploySupport() {
    }

    /**
     * Wires one deployed subtask's checkpoint pipeline. Must be called BEFORE
     * {@code RunningTask.setInvokable} so the tracker is attached and state
     * restored before the task thread starts invoking.
     *
     * @param taskManager the owning TaskManager (provides the ACK send path)
     * @param descriptor  the deployment descriptor (jobId / vertexId / subtaskIndex /
     *                    fencing epoch / checkpointRestorePath)
     * @param deployedGraph the CARRIED or spec-rebuilt JobGraph backing this deployment
     *                    (its StreamModel provides the restore fingerprint)
     * @param localPlan   the full locally-built execution plan (all subtasks, mirrors
     *                    the global topology — needed for the checkpoint plan and the
     *                    rescale-aware restore)
     * @param invokable   the invokable that will run on this TM
     */
    public static void wireDeployedSubtask(TaskManager taskManager,
                                           TaskDeploymentDescriptor descriptor,
                                           io.nop.stream.core.jobgraph.JobGraph deployedGraph,
                                           GraphExecutionPlan localPlan,
                                           StreamTaskInvokable invokable) {
        String jobId = descriptor.getJobId();
        String pipelineId = resolvePipelineId(descriptor);
        String vertexId = descriptor.getVertexId();
        int subtaskIndex = descriptor.getSubtaskIndex();

        // 1. Provision state backends (before the checkpoint plan build so the
        //    mappings detect keyed state — the rescale-routing marker).
        provisionStateBackends(invokable, descriptor.getMaxParallelism());

        // 2. Build the checkpoint plan from the full local plan. WI6: the deployed
        //    JobGraph carries the source IR when IR-compiled — checkpoint semantics
        //    derive from IR declarations with live discovery as bidirectional check.
        CheckpointPlan checkpointPlan = CheckpointPlanBuilder.build(localPlan, jobId, pipelineId,
                deployedGraph != null ? deployedGraph.getGraphIR() : null);

        // WI6 恢复收敛专项：TM 侧重建 plan 的链可能小于实际部署的 invokable 链
        // （carried JobGraph 的 provider-held 顶点不携带模板链）——此时 checkpoint
        // 映射只覆盖链头（恢复期实证：index 0 正常、index 1 "No mapping found"
        // 跳过 keyed 状态 → 恢复后 keyed 语义丢失）。以实际部署 invokable 的链为
        // 权威，重写本 subtask 的映射（per-operator + keyed 标记 + 2PC 标记，
        // 与 CheckpointPlanBuilder.collectSubtaskStates 同一形状）。
        {
            OperatorChain deployedChain = invokable.getOperatorChain();
            java.util.List<io.nop.stream.core.execution.task.Subtask> planSubtasks =
                    localPlan.getSubtasks(vertexId);
            io.nop.stream.core.execution.task.Subtask target = null;
            if (planSubtasks != null) {
                for (io.nop.stream.core.execution.task.Subtask st : planSubtasks) {
                    if (st.getTaskIndex() == subtaskIndex) {
                        target = st;
                        break;
                    }
                }
            }
            int planChainLength = 1;
            if (target != null && target.getInvokable() != null
                    && target.getInvokable().getOperatorChain() != null) {
                java.util.List<StreamOperator<?>> planOps =
                        target.getInvokable().getOperatorChain().getOperators();
                planChainLength = planOps == null ? 0 : planOps.size();
            }
            java.util.List<StreamOperator<?>> deployedOps = deployedChain == null
                    ? java.util.Collections.emptyList() : deployedChain.getOperators();
            if (deployedOps.size() > planChainLength) {
                TaskLocation location = new TaskLocation(jobId, pipelineId, vertexId, subtaskIndex);
                java.util.List<OperatorStateMapping> authoritative =
                        new java.util.ArrayList<>();
                for (int i = 0; i < deployedOps.size(); i++) {
                    StreamOperator<?> op = deployedOps.get(i);
                    boolean is2pc = op instanceof io.nop.stream.core.operators.AbstractUdfStreamOperator
                            && ((io.nop.stream.core.operators.AbstractUdfStreamOperator<?, ?>) op)
                                    .getUserFunction() instanceof io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction;
                    authoritative.add(new OperatorStateMapping(i, "operator-" + i,
                            "operator-" + i + "-keyed", is2pc));
                }
                checkpointPlan.getStateMappings().put(location, authoritative);
                LOG.info("Checkpoint mappings rebuilt from the deployed chain for {}/{}: "
                                + "plan had {} operator mappings, deployed chain has {} operators",
                        vertexId, subtaskIndex, planChainLength, deployedOps.size());
            }
        }

        // 3. Attach the barrier tracker with the RPC ACK callback. The
        //    TaskLocation MUST come from the (jobId, pipelineId) family the
        //    coordinator registered via setTasksToAcknowledge — NOT from the
        //    locally-built plan's locations (those derive from the JobGraph
        //    name, which differs from the coordinator's jobId).
        TaskLocation taskLocation = new TaskLocation(jobId, pipelineId, vertexId, subtaskIndex);
        OperatorChain chain = invokable.getOperatorChain();
        java.util.List<StreamOperator<?>> operators = chain.getOperators();
        java.util.List<OperatorStateMapping> mappings = checkpointPlan.getStateMappings(taskLocation);
        if (mappings == null || mappings.size() < operators.size()) {
            // 运维诊断（WI6 恢复收敛专项沉淀）：映射数少于链长 = 恢复面会跳过尾部
            // 算子的 keyed 状态——保留为常驻 INFO 诊断（生产部署面同样适用）。
            LOG.info("wireDeployedSubtask {}/{}: chainOps={} mappings={} indexes={}",
                    vertexId, subtaskIndex, operators.size(), mappings == null ? -1 : mappings.size(),
                    mappings == null ? "[]" : mappings.stream()
                            .map(m -> String.valueOf(m.getOperatorIndex())).toList());
        }

        CheckpointBarrierTracker tracker = new CheckpointBarrierTracker(
                taskLocation,
                operators,
                mappings,
                snapshot -> taskManager.sendCheckpointAck(snapshot.getCheckpointId(), snapshot),
                remoteAbortListener(jobId, vertexId, subtaskIndex));
        invokable.setBarrierTracker(tracker);

        // 4. Restore from the shared checkpoint storage (no-op on a fresh job).
        if (descriptor.getCheckpointRestorePath() != null
                && !descriptor.getCheckpointRestorePath().isBlank()) {
            try {
                // Item 14: the fingerprint comes from the RESOLVED graph (carried
                // or spec-rebuilt on this TM) — the descriptor's own jobGraph is
                // null in spec mode.
                StreamModelFingerprint fingerprint = deployedGraph.getStreamModel() != null
                        ? deployedGraph.getStreamModel().computeFingerprint()
                        : null;
                // R6 plan 2324: thread the descriptor's key-group bound so the
                // restore-side maxParallelism resolution falls back to the job's
                // real value instead of the engine default (KR-2 phantom mismatch).
                GraphModelCheckpointExecutor.RestoredSubtaskState restored =
                        GraphModelCheckpointExecutor.restoreDeployedSubtaskFromStorageDetailed(
                                localPlan, checkpointPlan, descriptor.getCheckpointRestorePath(),
                                jobId, pipelineId, vertexId, subtaskIndex, fingerprint,
                                descriptor.getMaxParallelism());
                long restoredEpoch = restored.epochId();
                // Parallel2Pc recovery protocol (2026-11-29 residual fix): the
                // restore-path deploy deferred the input-channel subscriptions —
                // they MUST always be activated here (a restore-path deploy
                // with no durable manifest yet is a fresh start: activate with
                // the legacy from-start cursor).
                activateRestoredInputSubscriptions(invokable, restored.taskState(), restoredEpoch,
                        descriptor.getFencingEpoch());
                if (restoredEpoch >= 0) {
                    LOG.info("Deployed subtask {}/{} of job {} restored from durable epoch {}",
                            vertexId, subtaskIndex, jobId, restoredEpoch);
                    // The durable edge queues are the authoritative recovery
                    // replay face once durable state exists: suppress the
                    // source's own replay — its restored cursor covers the same
                    // post-cut records the queue face delivers, and dual-face
                    // delivery double-derives downstream outputs. A fresh start
                    // (no durable state) keeps the source replay face — it is
                    // then the ONLY face. (2026-11-29 audit re-adjudication: the
                    // convergence flip trialed overnight — END-bootstrap +
                    // source-replay-authoritative — under-delivered because the
                    // recovered source emitted nothing on the redeploy path; the
                    // proven fix4 state (queue face from cut cursor + source
                    // suppression, 60/60 convergence) is restored. Residual
                    // flaky face = data-plane topic prefix mismatch + sub-0
                    // starvation, successor roadmap item.)
                    suppressSourceRecoveryReplay(invokable);
                }
            } catch (Exception e) {
                // Fail loud (no silent no-op): a restore failure means the subtask
                // would run against wrong state. Propagating lets deployTask report
                // FAILED and trigger recovery instead of silently corrupting output.
                throw new StreamException(ERR_STREAM_INVALID_STATE, e).param(ARG_DETAIL, "Failed to restore deployed subtask " + vertexId + "/" + subtaskIndex
                                + " of job " + jobId + " from "
                                + descriptor.getCheckpointRestorePath());
            }
        }
    }

    /**
     * Parallel2Pc recovery protocol (2026-11-29 residual fix; audit OA-1/WIP-2
     * amendments): activates every restore-deferred input channel of the
     * deployed subtask with the checkpointed per-channel consumption cursor
     * carried by the restored snapshot
     * ({@code CheckpointBarrierTracker.INPUT_CHANNEL_CURSORS_KEY},
     * channelIndex → dispatch cursor). JSON round-trips turn the map keys into
     * Strings — normalized here. A channel without a checkpointed cursor
     * activates with {@code -1} (legacy from-start fallback, WARN-logged).
     *
     * <p>OA-1 (2026-11-30 RC-2b re-adjudication): the data-plane fence raised
     * onto every {@link io.nop.stream.runtime.transport.RemoteInputChannel}
     * BEFORE activation is {@code dataPlaneFenceEpoch} — the CURRENT deployment
     * generation (the descriptor fencing epoch the TaskManager validated at
     * deployTask entry; a stale generation is rejected there, so this is the
     * producer stamping domain). Producers stamp every envelope — DATA,
     * CHECKPOINT_BARRIER and the EOS CONTROL face — with their descriptor
     * fencing epoch, NOT the restore manifest epoch. Raising the fence to the
     * manifest epoch instead (the original OA-1 form) conflates the two epoch
     * domains: whenever manifest epoch &gt; deployment generation, every
     * current-generation envelope — including barriers and EOS — is fenced out
     * and the recovery alignment chain dies (E2E evidence: expected=14 vs
     * got=3 barriers discarded, checkpoints 17-22 all timeout-abort,
     * pendingCommits never committed). The manifest epoch stays authoritative
     * on the COMMIT face only (2PC restored-epoch fence). The S1 zero-output
     * failure this raise originally addressed is the stale-generation case:
     * descriptor epoch 1 vs live generation 3 — covered by raising to the
     * deployment generation.
     */
    private static void activateRestoredInputSubscriptions(StreamTaskInvokable invokable,
                                                           io.nop.stream.core.checkpoint.TaskStateSnapshot taskState,
                                                           long restoredEpochId,
                                                           long dataPlaneFenceEpoch) {
        if (invokable.getInputGate() == null) {
            // Only source-only vertices have no input gate; nothing to
            // activate (no deferred channels exist). Documented no-op.
            return;
        }
        java.util.Map<Integer, Long> cursorsByIndex = new java.util.TreeMap<>();
        boolean snapshotHasCursorEntry = false;
        if (taskState != null) {
            Object raw = taskState.getOperatorState(CheckpointBarrierTracker.INPUT_CHANNEL_CURSORS_KEY);
            if (raw instanceof Map) {
                snapshotHasCursorEntry = true;
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
                    try {
                        int index = Integer.parseInt(String.valueOf(entry.getKey()));
                        Object value = entry.getValue();
                        long cursor = value instanceof Number
                                ? ((Number) value).longValue()
                                : Long.parseLong(String.valueOf(value));
                        cursorsByIndex.put(index, cursor);
                    } catch (NumberFormatException e) {
                        LOG.warn("Ignoring unparsable input-channel cursor entry {}={}",
                                entry.getKey(), entry.getValue());
                    }
                }
            }
        }
        java.util.List<io.nop.stream.core.execution.InputChannel> channels =
                invokable.getInputGate().getChannels();
        // OA-1 (RC-2b re-adjudication): align the data-face fencing epoch with
        // the CURRENT deployment generation BEFORE any subscription activates
        // (see method javadoc for the manifest-vs-generation domain ruling).
        // Applied to every remote channel of the gate, deferred or not.
        for (io.nop.stream.core.execution.InputChannel channel : channels) {
            if (channel instanceof io.nop.stream.runtime.transport.RemoteInputChannel remote) {
                remote.advanceExpectedEpoch(dataPlaneFenceEpoch);
            }
        }
        if (!snapshotHasCursorEntry && restoredEpochId >= 0) {
            // WIP-1/OA-2 amendment: a durable snapshot without the cursors
            // entry means this epoch was completed by a path that does not
            // carry a cursor cut (e.g. unaligned fallback — documented
            // no-cursor semantics, or a pre-protocol snapshot). Recovery
            // degrades to from-start replay: honest WARN, not INFO.
            LOG.warn("Restored snapshot of epoch {} carries no input-channel-cursors entry; "
                    + "restore-deferred channels will fall back to from-start replay "
                    + "(pre-cut records will be re-delivered)", restoredEpochId);
        }
        for (int i = 0; i < channels.size(); i++) {
            io.nop.stream.core.execution.InputChannel channel = channels.get(i);
            if (channel instanceof io.nop.stream.core.execution.RestoreDeferrableInputChannel deferrable
                    && deferrable.isRestoreDeferredChannel()) {
                long cursor = cursorsByIndex.getOrDefault(i, -1L);
                deferrable.activateRestoredSubscription(cursor);
                LOG.info("Activated restored input subscription channel={} topic={} startCursor={}",
                        i, deferrable.channelTopic(), cursor);
            }
        }
    }

    /**
     * Parallel2Pc recovery protocol: suppresses the source replay face on the
     * recovery restore path (see
     * {@link io.nop.stream.core.common.functions.source.RecoveryTailResumeSource}
     * for the protocol rationale — the durable edge queues are the single
     * authoritative replay face in the distributed topology; dual-face delivery
     * double-derives downstream outputs). No-op for sources that do not
     * implement the interface and for non-source chains.
     */
    private static void suppressSourceRecoveryReplay(StreamTaskInvokable invokable) {
        java.util.List<StreamOperator<?>> operators = invokable.getOperatorChain().getOperators();
        for (StreamOperator<?> op : operators) {
            Object fn = null;
            if (op instanceof io.nop.stream.core.operators.StreamSourceOperator) {
                fn = ((io.nop.stream.core.operators.StreamSourceOperator<?>) op).getSourceFunction();
            } else if (op instanceof io.nop.stream.core.operators.AbstractUdfStreamOperator) {
                fn = ((io.nop.stream.core.operators.AbstractUdfStreamOperator<?, ?>) op).getUserFunction();
            }
            if (fn instanceof io.nop.stream.core.common.functions.source.RecoveryTailResumeSource) {
                ((io.nop.stream.core.common.functions.source.RecoveryTailResumeSource) fn).resumeAtTail();
                LOG.info("Suppressed source recovery replay on restore (queue face authoritative): {}",
                        fn.getClass().getName());
            }
        }
    }

    /**
     * Provisioning counterpart of
     * {@code GraphModelCheckpointExecutor.wireTaskCheckpointPipeline} — but NOT
     * an exact mirror. Known divergence: the LOCAL wiring first honors
     * {@code checkpointConfig.getStateBackend()} and only falls back to
     * {@link MemoryStateBackend} when unset, while this remote path ALWAYS
     * provisions a {@link MemoryStateBackend} — the TaskManager-side deploy
     * path has no access to the job's CheckpointConfig. Consequence: a job
     * explicitly configured with a non-memory backend (e.g. RocksDB) that runs
     * through remote deploy gets a memory backend on its operators. Unifying
     * the backend TYPE is a semantic change — still under owner adjudication.
     * R5 KR-1/AR-12: the maxParallelism SCALAR no longer diverges — the
     * coordinator ships the graph-frozen keyBy bound in the descriptor and the
     * backend is provisioned with it, so routing/ownership parity holds in the
     * DISTRIBUTED form. Spec-mode note: when the TM rebuilds the graph from a
     * {@code RemotePipelineSpec}, keyBy resolves M from the TM-side default
     * (no DSL backend declaration exists yet, so both sides are 128 — if DSL
     * backend declaration lands, coordinator and TM M must share one source).
     */
    private static void provisionStateBackends(StreamTaskInvokable invokable, int maxParallelism) {
        for (StreamOperator<?> op : invokable.getOperatorChain().getOperators()) {
            if (op instanceof AbstractStreamOperator) {
                AbstractStreamOperator<?> abstractOp = (AbstractStreamOperator<?>) op;
                if (abstractOp.getStateBackend() == null) {
                    IStateBackend backend = maxParallelism >= 1
                            ? new MemoryStateBackend(maxParallelism)
                            : new MemoryStateBackend();
                    abstractOp.setStateBackend(backend);
                }
            }
        }
    }

    /**
     * Snapshot-failure channel for the remote path. There is no coordinator RPC
     * for per-task snapshot failure; the failure is surfaced here (observable)
     * and the coordinator's checkpoint timeout + distributed abort handler
     * cancel the stalled task (checkpoint-design §13.2 independent control
     * channel), after which failure detection drives recovery.
     */
    private static CheckpointFailureListener remoteAbortListener(String jobId, String vertexId, int subtaskIndex) {
        return (checkpointId, error) -> LOG.error(
                "Operator snapshot failed for checkpoint {} on job {} subtask {}/{} — "
                        + "waiting for coordinator-side timeout abort + recovery",
                checkpointId, jobId, vertexId, subtaskIndex, error);
    }

    private static String resolvePipelineId(TaskDeploymentDescriptor descriptor) {
        if (descriptor.getDeploymentPlan() != null
                && descriptor.getDeploymentPlan().getPipelineId() != null
                && !descriptor.getDeploymentPlan().getPipelineId().isEmpty()) {
            return descriptor.getDeploymentPlan().getPipelineId();
        }
        return DEFAULT_PIPELINE_ID;
    }
}
