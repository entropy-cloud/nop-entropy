/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.cluster;

import java.util.List;

/**
 * Registry for tracking cluster state: active coordinator, registered nodes,
 * node leases, and task assignments. Backed by JDBC for persistence.
 */
public interface ClusterRegistry {

    /**
     * Register or update the active coordinator for a job.
     *
     * @param jobId        the job identifier
     * @param coordinatorId unique coordinator identifier
     * @param fencingEpoch monotonic fencing epoch (Stage 39: long, replaces composite String)
     */
    void registerCoordinator(String jobId, String coordinatorId, long fencingEpoch);

    /**
     * Get the active coordinator info for a job.
     *
     * @param jobId the job identifier
     * @return coordinator info, or null if none registered
     */
    CoordinatorInfo getActiveCoordinator(String jobId);

    /**
     * Register a node in the cluster.
     *
     * @param nodeId   unique node identifier
     * @param endpoint node endpoint (host:port)
     * @param capacity max number of tasks the node can handle
     */
    void registerNode(String nodeId, String endpoint, int capacity);

    /**
     * WI6 节点替换恢复：带进程实例 id 的注册。instanceId 每次进程启动生成，
     * 同名节点重启产生新值——coordinator 据此检测节点被替换。
     */
    default void registerNode(String nodeId, String endpoint, int capacity, String instanceId) {
        registerNode(nodeId, endpoint, capacity);
    }

    /**
     * Renew the lease for a node.
     *
     * @param nodeId        the node identifier
     * @param leaseTimeoutMs lease timeout in milliseconds from now
     * @return true if the lease was successfully renewed
     */
    boolean renewLease(String nodeId, long leaseTimeoutMs);

    /**
     * WI6 节点替换恢复：续租时携带进程实例 id。实现应持久化最新 instanceId，
     * 供 coordinator 的节点替换检测比对。
     */
    default boolean renewLease(String nodeId, long leaseTimeoutMs, String instanceId) {
        return renewLease(nodeId, leaseTimeoutMs);
    }

    /**
     * Get lease information for a node.
     *
     * @param nodeId the node identifier
     * @return lease info, or null if the node is not registered
     */
    LeaseInfo getNodeLease(String nodeId);

    /**
     * Get all active nodes (nodes with valid leases).
     *
     * @return list of active node info
     */
    List<NodeInfo> getActiveNodes();

    /**
     * Assign a task to a node.
     *
     * <p>G56: assignTask <strong>preserves attempt history</strong> — successive calls
     * for the same (jobId, vertexId, subtaskIndex) with monotonically increasing
     * {@code attemptNumber} do NOT overwrite prior records. Use
     * {@link #getAttemptHistory(String, String, int)} to read the full history; use
     * {@link #getTaskAssignment(String, String, int)} to read only the latest attempt.
     *
     * @param jobId        the job identifier
     * @param vertexId     the vertex identifier within the job
     * @param subtaskIndex the subtask index
     * @param nodeId       the node to assign to
     * @param attemptId    execution attempt identifier (UUID)
     * @param fencingEpoch monotonic fencing epoch for this assignment (Stage 39: long)
     * @param attemptNumber monotonic attempt number per (job, vertex, subtask); starts at 1
     */
    void assignTask(String jobId, String vertexId, int subtaskIndex,
                    String nodeId, String attemptId, long fencingEpoch, int attemptNumber);

    /**
     * Backward-compatible overload defaulting {@code attemptNumber = 1}. Existing
     * callers that have not been migrated to attempt tracking still work; new
     * callers (JobCoordinator) must pass an explicit attempt number.
     */
    default void assignTask(String jobId, String vertexId, int subtaskIndex,
                            String nodeId, String attemptId, long fencingEpoch) {
        assignTask(jobId, vertexId, subtaskIndex, nodeId, attemptId, fencingEpoch, 1);
    }

    /**
     * Get the task assignment for a specific task. Returns the latest attempt
     * (highest {@code attemptNumber}) or null if never assigned.
     *
     * @param jobId        the job identifier
     * @param vertexId     the vertex identifier
     * @param subtaskIndex the subtask index
     * @return latest task assignment, or null if not assigned
     */
    TaskAssignment getTaskAssignment(String jobId, String vertexId, int subtaskIndex);

    /**
     * G56: Returns the full attempt history for a specific task, ordered by
     * {@code attemptNumber} monotonically increasing. Empty list if no attempts.
     *
     * @param jobId        the job identifier
     * @param vertexId     the vertex identifier
     * @param subtaskIndex the subtask index
     * @return unmodifiable list of all attempts in monotonic order
     */
    List<TaskAssignment> getAttemptHistory(String jobId, String vertexId, int subtaskIndex);

    /**
     * Remove a task assignment.
     *
     * @param jobId        the job identifier
     * @param vertexId     the vertex identifier
     * @param subtaskIndex the subtask index
     */
    void removeTaskAssignment(String jobId, String vertexId, int subtaskIndex);

    /**
     * C1-006 (plan 2510 adjudication 7, R01 ledger-retention member row): removes
     * ALL task assignment history rows for the given TERMINAL job (InMemory:
     * jobId-prefix keyed entries; JDBC: {@code job_id} predicate DELETE). Called
     * from the terminal transition point only - active jobs keep their
     * append-only attempt semantics untouched (+1 pin / monotonic pin preserved).
     */
    default void removeJobTaskAssignments(String jobId) {
        // Default no-op so lightweight test doubles stay compile-compatible; both
        // production implementations (InMemory / Jdbc) override this with the real
        // terminal-job cleanup.
    }
}
