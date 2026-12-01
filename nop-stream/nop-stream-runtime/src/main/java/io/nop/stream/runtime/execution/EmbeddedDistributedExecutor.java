/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.execution;

import io.nop.api.core.time.CoreMetrics;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.message.IMessageService;
import io.nop.cluster.naming.INamingService;
import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.CheckpointIDCounter;
import io.nop.stream.core.environment.StreamExecutionResult;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_TASK_FAILED;
import io.nop.stream.core.execution.DeploymentMode;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.IStreamExecutionDispatcher;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.execution.plan.DeploymentPlan;
import io.nop.stream.core.execution.plan.PartitionedPlan;
import io.nop.stream.core.execution.transport.TypeRegistry;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.runtime.checkpoint.CheckpointCoordinator;
import io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage;
import io.nop.stream.runtime.cluster.ClusterRegistry;
import io.nop.stream.runtime.cluster.InMemoryClusterRegistry;
import io.nop.stream.runtime.cluster.NodeDiscoveryConsistencyChecker;
import io.nop.stream.runtime.cluster.StreamNodeAutoRegistration;
import io.nop.stream.runtime.cluster.TaskAssignment;
import io.nop.stream.runtime.coordinator.JobCoordinator;
import io.nop.stream.runtime.rpc.IStreamTaskRpcService;
import io.nop.stream.runtime.taskmanager.TaskManager;
import io.nop.stream.runtime.taskmanager.TaskResult;
import io.nop.stream.runtime.transport.DataPlaneMessageServiceAdapter;
import io.nop.stream.runtime.transport.IDataPlaneWireCodec;
import io.nop.stream.runtime.transport.IdentityWireCodec;
import io.nop.stream.runtime.transport.RemoteGraphExecutionPlanBuilder;

public class EmbeddedDistributedExecutor implements IStreamExecutionDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddedDistributedExecutor.class);

    private final IMessageService messageService;
    private final int defaultNodeCount;
    private final long completionTimeoutSeconds;
    // Test observation hook (package-private; same-package tests only).
    List<TaskManager> lastCreatedTaskManagers;
    private final INamingService namingService;

    /**
     * Stage 40: wire-format codec applied to the data-plane view of {@link #messageService}.
     * Default identity (in-process {@code LocalMessageService}); deployments injecting a
     * cross-JVM backend (DB / Pulsar) set the matching codec so envelopes traverse the real
     * backend rather than being lost to its serialization contract.
     */
    private IDataPlaneWireCodec dataPlaneWireCodec = IdentityWireCodec.INSTANCE;

    public EmbeddedDistributedExecutor(IMessageService messageService) {
        this(messageService, 2);
    }

    public EmbeddedDistributedExecutor(IMessageService messageService, int defaultNodeCount) {
        this(messageService, defaultNodeCount, 60);
    }

    public EmbeddedDistributedExecutor(IMessageService messageService, int defaultNodeCount,
                                       long completionTimeoutSeconds) {
        this(messageService, defaultNodeCount, completionTimeoutSeconds, null);
    }

    /**
     * @param namingService optional platform naming service for node discovery registration (G51).
     *                      When non-null, each embedded node is registered with platform discovery
     *                      alongside its ClusterRegistry registration. When null, discovery
     *                      registration is skipped (backward compatible).
     */
    public EmbeddedDistributedExecutor(IMessageService messageService, int defaultNodeCount,
                                       long completionTimeoutSeconds, INamingService namingService) {
        this.messageService = messageService;
        this.defaultNodeCount = defaultNodeCount;
        this.completionTimeoutSeconds = completionTimeoutSeconds;
        this.namingService = namingService;
    }

    /**
     * Stage 40: selects the wire-format codec for the data-plane backend. Use
     * {@code SysDaoWireCodec.INSTANCE} for the DB backend, {@code PulsarStringWireCodec.INSTANCE}
     * for Pulsar; the default {@code IdentityWireCodec} suits {@code LocalMessageService}.
     */
    public void setDataPlaneWireCodec(IDataPlaneWireCodec dataPlaneWireCodec) {
        this.dataPlaneWireCodec = dataPlaneWireCodec == null
                ? IdentityWireCodec.INSTANCE : dataPlaneWireCodec;
    }

    @Override
    public boolean supportsDeploymentMode(DeploymentMode mode) {
        return mode == DeploymentMode.DISTRIBUTED;
    }

    @Override
    public List<String> getExpectedNodeIds(PartitionedPlan partitionedPlan) {
        int nodeCount = determineNodeCount(partitionedPlan);
        List<String> nodeIds = new ArrayList<>(nodeCount);
        for (int i = 0; i < nodeCount; i++) {
            nodeIds.add("node-" + i);
        }
        return nodeIds;
    }

    @Override
    public StreamExecutionResult execute(JobGraph jobGraph, PartitionedPlan partitionedPlan,
                                         DeploymentPlan deploymentPlan) throws Exception {
        long startTime = CoreMetrics.currentTimeMillis();
        String jobId = partitionedPlan.getJobId();
        // Stage 39: non-HA embedded execution uses a monotonic long fencing epoch
        // (leaderEpoch component 0, recoveryGen seeded to 1) — consistent with the
        // JobCoordinator non-HA start path. The legacy random-UUID String is gone.
        long fencingEpoch = JobCoordinator.deriveHaFencingEpoch(0L, 1L);

        LOG.info("Starting embedded distributed execution for job {} with fencing epoch {}", jobId, fencingEpoch);

        int nodeCount = determineNodeCount(partitionedPlan);

        ClusterRegistry clusterRegistry = new InMemoryClusterRegistry();

        Map<String, IStreamTaskRpcService> taskRpcServices = new LinkedHashMap<>();
        List<TaskManager> taskManagers = createTaskManagers(jobId, fencingEpoch, nodeCount,
                clusterRegistry, taskRpcServices);
        // Test observation hook (package-private): lets tests in
        // this package assert that a startup failure tears down started nodes.
        this.lastCreatedTaskManagers = taskManagers;
        List<StreamNodeAutoRegistration> discoveryRegistrations = new ArrayList<>(nodeCount);

        // Startup (TM start / discovery registration / coordinator assembly) lives
        // INSIDE the try so a failure there is covered by the finally teardown —
        // matching the try/finally discipline of RpcDistributedExecutor: without
        // this, a failed assembly leaks every already-started TaskManager's
        // heartbeat and task-executor threads.
        JobCoordinator coordinator = null;

        try {
            for (TaskManager tm : taskManagers) {
                tm.start();
            }

            // Register each node with platform discovery (G51) when a naming service is available.
            registerNodesWithDiscovery(clusterRegistry, taskManagers, discoveryRegistrations);

            coordinator = assembleCoordinator(deploymentPlan, jobId, fencingEpoch,
                    clusterRegistry, taskRpcServices, taskManagers);

            GraphExecutionPlan plan = buildDataPlanePlan(jobGraph, deploymentPlan, fencingEpoch);

            // Start coordinator before assigning tasks
            coordinator.start();

            // Consume the materialized DeploymentPlan assignment (G50) instead of ad-hoc
            // direct assignment. The DeploymentPlan now carries the subtask→node mapping
            // generated by the distributed IDeploymentPlanProvider.
            coordinator.assignTasks();

            // Install invokables on the target nodes based on the coordinator's assignments.
            // assignTasks() has already sent receiveAssignment() to each TaskManager, so the
            // RunningTask slots exist; we now populate them with the invokable logic.
            installInvokables(jobId, plan, coordinator, taskManagers);

            waitForCompletion(taskManagers, completionTimeoutSeconds);

            long executionTime = CoreMetrics.currentTimeMillis() - startTime;
            LOG.info("Embedded distributed execution completed for job {} in {}ms", jobId, executionTime);

            return new StreamExecutionResult(jobId, executionTime);

        } catch (Exception e) {
            LOG.error("Embedded distributed execution failed for job {}", jobId, e);
            throw e;
        } finally {
            teardown(jobId, coordinator, discoveryRegistrations, taskManagers);
        }
    }

    /**
     * Creates one embedded {@link TaskManager} per node ({@code node-0..node-N}) and fills
     * the {@code taskRpcServices} map with their in-process RPC service faces. The
     * TaskManagers are returned NOT yet started (the caller starts them together).
     */
    private List<TaskManager> createTaskManagers(String jobId, long fencingEpoch, int nodeCount,
                                                 ClusterRegistry clusterRegistry,
                                                 Map<String, IStreamTaskRpcService> taskRpcServices) {
        List<TaskManager> taskManagers = new ArrayList<>(nodeCount);
        for (int i = 0; i < nodeCount; i++) {
            String nodeId = "node-" + i;
            String endpoint = "embedded:" + nodeId;
            String controlTopic = "nop-stream.control." + jobId;
            TaskManager tm = new TaskManager(nodeId, endpoint, 16,
                    messageService, clusterRegistry, controlTopic);
            tm.updateFencingTokenForJob(jobId, fencingEpoch);
            taskManagers.add(tm);
            taskRpcServices.put(nodeId, tm);
        }
        return taskManagers;
    }

    /**
     * Registers each embedded node with platform discovery (G51) when a naming service is
     * available. This coexists with ClusterRegistry lease registration — discovery provides
     * cross-system discoverability (write direction), ClusterRegistry remains the runtime
     * source of truth (D7 Option B, confirmed). The read direction is consumed by the
     * post-registration consistency check below (proving the write propagated; fail-loud
     * on drift). No-op when no naming service is configured (backward compatible).
     */
    private void registerNodesWithDiscovery(ClusterRegistry clusterRegistry, List<TaskManager> taskManagers,
                                            List<StreamNodeAutoRegistration> discoveryRegistrations) {
        if (namingService != null) {
            for (TaskManager tm : taskManagers) {
                StreamNodeAutoRegistration reg = new StreamNodeAutoRegistration(
                        namingService, tm.getNodeId(), "embedded:" + tm.getNodeId(), 16);
                reg.start();
                discoveryRegistrations.add(reg);
            }

            // D7 Option B: consume the discovery READ direction to verify the write propagated.
            // This is the genuine runtime consumer of IDiscoveryClient.getInstances — without it
            // the read surface would be a dead contract. Fail-loud on drift (guide #24): a
            // node we just registered must be discoverable, otherwise downstream consumers
            // relying on discovery would silently miss it.
            new NodeDiscoveryConsistencyChecker(namingService, clusterRegistry).assertConsistent();
        }
    }

    /**
     * Assembles the {@link JobCoordinator} (checkpoint coordinator + registry wiring) and
     * wires it into every TaskManager as the in-process coordinator RPC service.
     */
    private JobCoordinator assembleCoordinator(DeploymentPlan deploymentPlan, String jobId, long fencingEpoch,
                                               ClusterRegistry clusterRegistry,
                                               Map<String, IStreamTaskRpcService> taskRpcServices,
                                               List<TaskManager> taskManagers) {
        CheckpointIDCounter idCounter = new CheckpointIDCounter();
        CheckpointConfig checkpointConfig = new CheckpointConfig();
        // C4 (plan 369): fill the transport persistence declaration from the
        // actual transport this topology was built on (see RpcDistributedExecutor
        // and TransportDurability).
        checkpointConfig.setTransportPersistence(TransportDurability.resolve(messageService));
        LocalFileCheckpointStorage checkpointStorage = io.nop.stream.runtime.checkpoint.storage.CheckpointStorages.local(
                GraphModelCheckpointExecutor.defaultStorageBaseDir() + "/" + jobId);
        CheckpointCoordinator checkpointCoordinator = new CheckpointCoordinator(
                jobId, "pipeline-0", idCounter, checkpointStorage, checkpointConfig);

        JobCoordinator coordinator = new JobCoordinator(
                jobId, "coordinator-" + jobId, deploymentPlan,
                clusterRegistry, checkpointCoordinator,
                taskRpcServices);

        coordinator.setFencingEpoch(fencingEpoch);
        // G52: embedded path uses synchronous failure propagation via
        // checkTaskResults; auto-recovery on FAILED would reassign tasks without
        // reinstalling invokables (which the embedded loop does only once),
        // causing the executor to deadlock. Disable it for embedded execution.
        coordinator.setAutoRecoverOnFailedReport(false);

        for (TaskManager tm : taskManagers) {
            tm.setCoordinatorRpcService(coordinator);
        }
        return coordinator;
    }

    /**
     * Builds the (in-JVM) data-plane plan keyed on the fencing epoch. Stage 40: the
     * data-plane builder gets the backend-adapted view of the shared transport (envelopes
     * are converted to the backend's wire format). TaskManager / control topics keep the
     * raw service — only the data plane is adapted, so the two planes never mangle each
     * other.
     *
     * <p>OA-6 dual-path contract: this in-process path uses the 3-arg
     * {@code buildRemoteOnly} (subscription scope deferred to {@code null} = ALL
     * subtasks subscribe) because every subtask runs in this JVM and consumes the
     * matrix. The RPC path ({@code RpcDistributedExecutor.buildDataPlanePlan})
     * uses the 4-arg form with an explicit scope — in remoteDeployMode the
     * coordinator runs zero subtasks, so a full-subscription plan would leave
     * every channel subscribed with nobody consuming it. The two forms are NOT
     * interchangeable: switching this path to the explicit-scope form silently
     * unsubscribes every local consumer and stalls the topology.
     */
    private GraphExecutionPlan buildDataPlanePlan(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                                  long fencingEpoch) {
        RemoteGraphExecutionPlanBuilder planBuilder = new RemoteGraphExecutionPlanBuilder(
                new DataPlaneMessageServiceAdapter(messageService, dataPlaneWireCodec),
                new TypeRegistry(), fencingEpoch);
        return planBuilder.buildRemoteOnly(jobGraph, deploymentPlan, true);
    }

    /**
     * Installs invokables on the target nodes based on the coordinator's assignments.
     * assignTasks() has already sent receiveAssignment() to each TaskManager, so the
     * RunningTask slots exist; this populates them with the invokable logic.
     */
    private void installInvokables(String jobId, GraphExecutionPlan plan, JobCoordinator coordinator,
                                   List<TaskManager> taskManagers) {
        Map<String, List<TaskAssignment>> assignments = coordinator.getTaskAssignments();
        for (String vertexId : plan.getSortedVertexIds()) {
            List<Subtask> subtasks = plan.getSubtasks(vertexId);
            List<TaskAssignment> vertexAssignments = assignments.get(vertexId);

            for (Subtask subtask : subtasks) {
                TaskAssignment ta = findAssignment(vertexAssignments, subtask.getTaskIndex());
                if (ta == null) {
                    throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                            "No assignment found for vertex=" + vertexId
                                    + " subtaskIndex=" + subtask.getTaskIndex()
                                    + " after coordinator.assignTasks()");
                }

                TaskManager targetTm = findTaskManager(taskManagers, ta.getNodeId());
                if (targetTm == null) {
                    throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                            "No TaskManager for nodeId=" + ta.getNodeId()
                                    + " (vertex=" + vertexId + " subtaskIndex=" + subtask.getTaskIndex() + ")");
                }

                targetTm.installInvokable(jobId, vertexId, subtask.getTaskIndex(), subtask.getInvokable(), ta.getFencingEpoch());

                LOG.info("Installed subtask {}/{} on node {}", vertexId, subtask.getTaskIndex(), targetTm.getNodeId());
            }
        }
    }

    /**
     * Tears the embedded topology down in the finally path: coordinator stop, discovery
     * unregistration, then TaskManager stops. Every stop is individually contained so one
     * failing stop cannot skip the rest.
     */
    private static void teardown(String jobId, JobCoordinator coordinator,
                                 List<StreamNodeAutoRegistration> discoveryRegistrations,
                                 List<TaskManager> taskManagers) {
        // Coordinator may be null when startup failed before assembly — the
        // remaining teardown (discovery unregistration, TaskManager stops) must
        // still run so already-started nodes are never leaked.
        if (coordinator != null) {
            try {
                coordinator.stop();
            } catch (Exception e) {
                LOG.error("Failed to stop coordinator for job {}", jobId, e);
            }
        }
        for (StreamNodeAutoRegistration reg : discoveryRegistrations) {
            try {
                reg.stop();
            } catch (Exception e) {
                LOG.error("Failed to unregister node from discovery", e);
            }
        }
        for (TaskManager tm : taskManagers) {
            try {
                tm.stop();
            } catch (Exception e) {
                LOG.error("Failed to stop task manager {}", tm.getNodeId(), e);
            }
        }
    }

    private TaskAssignment findAssignment(List<TaskAssignment> assignments, int subtaskIndex) {
        if (assignments == null) {
            return null;
        }
        for (TaskAssignment ta : assignments) {
            if (ta.getSubtaskIndex() == subtaskIndex) {
                return ta;
            }
        }
        return null;
    }

    private TaskManager findTaskManager(List<TaskManager> taskManagers, String nodeId) {
        for (TaskManager tm : taskManagers) {
            if (tm.getNodeId().equals(nodeId)) {
                return tm;
            }
        }
        return null;
    }

    private int determineNodeCount(PartitionedPlan partitionedPlan) {
        int maxParallelism = 1;
        for (PartitionedPlan.VertexPlan vp : partitionedPlan.getVertexPlans().values()) {
            maxParallelism = Math.max(maxParallelism, vp.getParallelism());
        }
        return Math.max(1, Math.min(defaultNodeCount, maxParallelism));
    }

    private void waitForCompletion(List<TaskManager> taskManagers, long timeoutSeconds) throws InterruptedException {
        long deadline = CoreMetrics.currentTimeMillis() + timeoutSeconds * 1000;
        while (CoreMetrics.currentTimeMillis() < deadline) {
            int totalRunning = 0;
            for (TaskManager tm : taskManagers) {
                totalRunning += tm.getRunningTaskCount();
            }
            if (totalRunning == 0) {
                checkTaskResults(taskManagers);
                return;
            }
            Thread.sleep(100);
        }
        throw new StreamException(ERR_STREAM_INVALID_STATE)
                .param(ARG_DETAIL, "Timed out waiting for tasks to complete. Still running: "
                        + taskManagers.stream().mapToInt(TaskManager::getRunningTaskCount).sum());
    }

    private void checkTaskResults(List<TaskManager> taskManagers) {
        List<Throwable> failures = new ArrayList<>();
        for (TaskManager tm : taskManagers) {
            for (TaskResult result : tm.getCompletedTaskResults().values()) {
                if (!result.isSuccess() && !result.isCanceled() && result.getError() != null) {
                    failures.add(result.getError());
                }
            }
        }
        if (!failures.isEmpty()) {
            StreamException ex = new StreamException(ERR_STREAM_TASK_FAILED);
            ex.param(ARG_DETAIL, failures.size() + " task(s) failed during distributed execution");
            for (Throwable t : failures) {
                ex.addSuppressed(t);
            }
            throw ex;
        }
    }
}
