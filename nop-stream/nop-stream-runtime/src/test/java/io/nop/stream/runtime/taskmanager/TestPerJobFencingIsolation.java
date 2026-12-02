package io.nop.stream.runtime.taskmanager;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.CheckpointIDCounter;
import io.nop.stream.core.checkpoint.JobTerminationMode;
import io.nop.stream.core.execution.plan.DeploymentPlan;
import io.nop.stream.core.execution.plan.PartitionPolicy;
import io.nop.stream.core.execution.plan.PartitionedPlan;
import io.nop.stream.core.execution.task.StreamTaskInvokable;
import io.nop.stream.runtime.checkpoint.CheckpointCoordinator;
import io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage;
import io.nop.stream.runtime.cluster.ClusterRegistry;
import io.nop.stream.runtime.cluster.TaskAssignment;
import io.nop.stream.runtime.coordinator.JobCoordinator;
import io.nop.stream.runtime.protocol.CheckpointAckMessage;
import io.nop.stream.runtime.protocol.JobStatusResponse;
import io.nop.stream.runtime.protocol.TaskProgress;
import io.nop.stream.runtime.protocol.TaskStatusReport;
import io.nop.stream.runtime.rpc.IStreamCoordinatorRpcService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-2 regression pins (2026-12-01 audit, plan 2597 Phase 2).
 *
 * <p>The adjudicated P0: TaskManager kept ONE process-global
 * {@code currentFencingEpoch} and the control-plane RPCs were job-agnostic, so
 * on the shared-TM multi-job topology (OpsJobManager's production default)
 * job A's epoch rotation cancelled job B's healthy tasks and job A's
 * checkpoint-completion fan-out fired job B's 2PC sinks when the epochs
 * coincided. These pins verify the per-job epoch namespace:
 * <ol>
 *   <li>scoped rotation is per-job — job B may hold a lower epoch than job A;</li>
 *   <li>a scoped rotation cancels only that job's stale tasks;</li>
 *   <li>a legacy (unscoped) rotation leaves scoped-job tasks untouched;</li>
 *   <li>concurrent scoped rotations cannot regress an epoch (CAS monotonic).</li>
 * </ol>
 * Mutation note: reverting {@code updateFencingToken(String, long)} to the
 * global-epoch implementation (or the task filter to epoch-only) turns these red.
 */
class TestPerJobFencingIsolation {

    private static final String NODE_ID = "per-job-fencing-node";
    private static final String ENDPOINT = "localhost:9391";

    private TaskManager taskManager;

    @BeforeEach
    void setUp() {
        taskManager = new TaskManager(NODE_ID, ENDPOINT, 4,
                new RecordingMessageService(), new RecordingClusterRegistry(), "control-topic");
        taskManager.start();
    }

    @AfterEach
    void tearDown() {
        taskManager.stop();
    }

    private void install(String jobId, String vertexId, long epoch) {
        // The slot is created by receiveAssignment (fenced, scoped); the
        // invokable is then attached to the created slot.
        taskManager.receiveAssignment(new TaskAssignment(
                jobId, vertexId, 0, NODE_ID, "attempt-" + jobId + "-" + vertexId, epoch,
                System.currentTimeMillis(), 1));
        CountDownLatch park = new CountDownLatch(1);
        StreamTaskInvokable inv = new TestStreamRuntimeGroupBW12StopWindow.ParkedInvokable(
                new TestStreamRuntimeGroupBW12StopWindow.RecordingParticipant(), park);
        taskManager.installInvokable(jobId, vertexId, 0, inv, epoch);
    }

    /**
     * REG-4 pin (plan 2026-12-02 Phase 4): a null jobId is the legacy
     * single-job path and must fall back to the global-epoch rotation —
     * symmetric with triggerCheckpointForJob / notifyCheckpointCompleteForJob.
     * Pre-fix the {@code computeIfAbsent(null, ...)} inside
     * {@code jobFencingEpochs} NPE'd. Mutation note: removing the null guard
     * turns this red (NullPointerException).
     */
    @Test
    void nullJobIdFallsBackToLegacyRotationInsteadOfNpe() {
        taskManager.updateFencingTokenForJob(null, 7L);
        assertEquals(7L, taskManager.epochScopeForTest(null).get(),
                "REG-4: null jobId must rotate the legacy global epoch, not NPE");
    }

    @Test
    void scopedEpochsArePerJobAndLowerEpochJobCoexists() {
        taskManager.updateFencingTokenForJob("job-A", 5L);
        // Pre-fix this threw ERR_STREAM_FENCING_TOKEN_MISMATCH (single global epoch).
        taskManager.updateFencingTokenForJob("job-B", 2L);
        assertEquals(2L, taskManager.epochScopeForTest("job-B").get(),
                "job B keeps its own (lower) epoch namespace");
        assertEquals(5L, taskManager.epochScopeForTest("job-A").get(),
                "job A's epoch is unaffected by job B's lower push");
    }

    @Test
    void scopedRotationCancelsOnlyThatJobsStaleTasks() throws Exception {
        taskManager.updateFencingTokenForJob("job-A", 3L);
        taskManager.updateFencingTokenForJob("job-B", 3L);
        install("job-A", "v-a", 3L);
        install("job-B", "v-b", 3L);
        assertEquals(2, taskManager.getRunningTaskCount(), "precondition: both jobs run one task");

        // Job A rotates: only job A's task is cancelled.
        taskManager.updateFencingTokenForJob("job-A", 4L);

        assertNull(taskManager.runningTasks.get("job-A/v-a/0"),
                "job A's stale task must be cancelled by job A's rotation");
        assertNotNull(taskManager.runningTasks.get("job-B/v-b/0"),
                "AR-2: job B's healthy task must SURVIVE job A's epoch rotation");
        assertEquals(1, taskManager.getRunningTaskCount());
    }

    @Test
    void legacyRotationLeavesScopedJobTasksUntouched() throws Exception {
        taskManager.updateFencingTokenForJob("job-A", 3L);
        install("job-A", "v-a", 3L);
        assertEquals(1, taskManager.getRunningTaskCount(), "precondition");

        // A legacy single-job caller (TaskManagerMain path) pushes its own
        // global epoch; scoped-job tasks must not be collateral damage.
        taskManager.updateFencingToken(9L);

        assertNotNull(taskManager.runningTasks.get("job-A/v-a/0"),
                "AR-2: legacy global rotation must not cancel a scoped job's tasks");
    }

    @Test
    void concurrentScopedRotationsCannotRegressEpoch() throws Exception {
        taskManager.updateFencingTokenForJob("job-A", 1L);
        Thread t1 = new Thread(() -> taskManager.updateFencingTokenForJob("job-A", 10L));
        Thread t2 = new Thread(() -> taskManager.updateFencingTokenForJob("job-A", 20L));
        t1.start();
        t2.start();
        t1.join(5000);
        t2.join(5000);
        assertEquals(20L, taskManager.epochScopeForTest("job-A").get(),
                "CAS-monotonic rotation: the final epoch must be the highest pushed");
    }

    @Test
    void scopedStaleEpochStillRejectedFailFast() {
        taskManager.updateFencingTokenForJob("job-A", 5L);
        assertThrows(io.nop.stream.core.exceptions.StreamException.class,
                () -> taskManager.updateFencingTokenForJob("job-A", 3L),
                "a stale scoped push must keep the typed mismatch rejection");
    }

    /**
     * AR-8 pin: per-job fencing namespace is reclaimed on job completion/stop,
     * while stale-epoch releases are ignored and other jobs stay isolated.
     */
    @Test
    void releaseJobFencingScopeReclaimsEntryAndIgnoresStaleEpoch() {
        taskManager.updateFencingTokenForJob("job-A", 5L);
        taskManager.updateFencingTokenForJob("job-B", 2L);
        assertTrue(taskManager.jobFencingEpochs.containsKey("job-A"));
        assertTrue(taskManager.jobFencingEpochs.containsKey("job-B"));

        // Stale epoch must not evict active namespace.
        taskManager.releaseJobFencingScope("job-A", 4L);
        assertTrue(taskManager.jobFencingEpochs.containsKey("job-A"),
                "AR-8: stale release must not evict a newer generation's namespace");

        // Matching epoch reclaims only job-A.
        taskManager.releaseJobFencingScope("job-A", 5L);
        assertFalse(taskManager.jobFencingEpochs.containsKey("job-A"),
                "AR-8: matching-epoch release must remove job-A namespace");
        assertTrue(taskManager.jobFencingEpochs.containsKey("job-B"),
                "AR-8: other job's namespace must remain untouched");
    }

    /**
     * AR-8 end-to-end pin: JobCoordinator terminal paths (stop / failJob)
     * reclaim the job's namespace on the shared TaskManager.
     */
    @Test
    void jobCoordinatorStopAndFailJobReclaimTaskManagerFencingScope(@TempDir Path tempDir) {
        String jobStop = "job-ar8-stop";
        String jobFail = "job-ar8-fail";
        JobCoordinator stopCoord = newCoordinator(jobStop, tempDir.resolve("stop"));
        JobCoordinator failCoord = newCoordinator(jobFail, tempDir.resolve("fail"));

        stopCoord.start();
        failCoord.start();
        assertTrue(taskManager.jobFencingEpochs.containsKey(jobStop),
                "precondition: start() seeds jobStop namespace on TM");
        assertTrue(taskManager.jobFencingEpochs.containsKey(jobFail),
                "precondition: start() seeds jobFail namespace on TM");

        stopCoord.stop();
        assertFalse(taskManager.jobFencingEpochs.containsKey(jobStop),
                "AR-8: JobCoordinator.stop() must reclaim jobStop namespace");
        assertTrue(taskManager.jobFencingEpochs.containsKey(jobFail),
                "AR-8: stopping jobStop must not reclaim jobFail namespace");

        failCoord.failJob(new IllegalStateException("boom"));
        assertFalse(taskManager.jobFencingEpochs.containsKey(jobFail),
                "AR-8: JobCoordinator.failJob() must reclaim jobFail namespace via stop()");
    }

    /**
     * REG-7 pin: when TaskManager is not running, receiveAssignment must report
     * the assignment's job-scoped epoch (falling back to global when unscoped).
     */
    @Test
    void notRunningReceiveAssignmentReportsScopedEpochAndFallsBackToGlobal() {
        TaskManager stoppedTm = new TaskManager("stopped-tm", "localhost:9392", 4,
                new RecordingMessageService(), new RecordingClusterRegistry(), "control-topic");
        List<TaskStatusReport> reports = new CopyOnWriteArrayList<>();
        stoppedTm.setCoordinatorRpcService(new IStreamCoordinatorRpcService() {
            @Override public void receiveCheckpointAck(CheckpointAckMessage ack) {
            }

            @Override public void reportTaskStatus(TaskStatusReport report) {
                reports.add(report);
            }

            @Override public void reportNodeTaskLiveness(String nodeId, List<TaskProgress> progress) {
            }

            @Override public void terminate(JobTerminationMode mode) {
            }

            @Override public void abortCheckpoint(long epochId) {
            }

            @Override public JobStatusResponse getJobStatus() {
                return null;
            }
        });
        stoppedTm.updateFencingToken(1L);
        stoppedTm.updateFencingTokenForJob("job-scoped", 9L);

        // Scoped job receives scoped epoch (9L), not global (1L).
        stoppedTm.receiveAssignment(new TaskAssignment(
                "job-scoped", "v1", 0, "stopped-tm", "att-1", 9L, System.currentTimeMillis(), 1));
        // Unscoped job falls back to global epoch (1L).
        stoppedTm.receiveAssignment(new TaskAssignment(
                "job-unscoped", "v1", 0, "stopped-tm", "att-2", 1L, System.currentTimeMillis(), 1));

        assertEquals(2, reports.size());
        assertEquals("job-scoped", reports.get(0).getJobId());
        assertEquals(9L, reports.get(0).getFencingEpoch(),
                "REG-7: not-running branch must report job-scoped epoch");
        assertEquals("job-unscoped", reports.get(1).getJobId());
        assertEquals(1L, reports.get(1).getFencingEpoch(),
                "REG-7: unscoped job must fall back to global epoch");
    }

    private JobCoordinator newCoordinator(String jobId, Path storageDir) {
        LocalFileCheckpointStorage storage = new LocalFileCheckpointStorage(storageDir.toString());
        CheckpointConfig config = CheckpointConfig.builder()
                .checkpointEnabled(true)
                .checkpointInterval(60_000L)
                .checkpointTimeout(10_000L)
                .build();
        CheckpointCoordinator cc = new CheckpointCoordinator(
                jobId, "pipeline-0", new CheckpointIDCounter(), storage, config);
        Map<String, PartitionedPlan.VertexPlan> vertices = new LinkedHashMap<>();
        vertices.put("source", new PartitionedPlan.VertexPlan("source", 1, null));
        PartitionedPlan plan = new PartitionedPlan(jobId, "pipeline-0", vertices,
                Collections.emptyList(), null, null);
        DeploymentPlan deploymentPlan = new DeploymentPlan(
                jobId, "pipeline-0", plan, "local", "memory", "local", null, null);
        return new JobCoordinator(
                jobId, "coord-" + jobId, deploymentPlan,
                new RecordingClusterRegistry(), cc,
                Map.of(NODE_ID, (io.nop.stream.runtime.rpc.IStreamTaskRpcService) taskManager));
    }

    private static final class RecordingClusterRegistry implements ClusterRegistry {
        final Map<String, Object> registeredNodes = new ConcurrentHashMap<>();

        @Override public void registerCoordinator(String jobId, String coordinatorId, long fencingEpoch) {
        }

        @Override public io.nop.stream.runtime.cluster.CoordinatorInfo getActiveCoordinator(String jobId) {
            return null;
        }

        @Override public void registerNode(String nodeId, String endpoint, int capacity) {
            registeredNodes.put(nodeId, new Object());
        }

        @Override public boolean renewLease(String nodeId, long leaseTimeoutMs) {
            return true;
        }

        @Override public io.nop.stream.runtime.cluster.LeaseInfo getNodeLease(String nodeId) {
            return null;
        }

        @Override public List<io.nop.stream.runtime.cluster.NodeInfo> getActiveNodes() {
            return List.of(new io.nop.stream.runtime.cluster.NodeInfo(
                    NODE_ID, ENDPOINT, 4, System.currentTimeMillis(), System.currentTimeMillis()));
        }

        @Override public void assignTask(String jobId, String vertexId, int subtaskIndex,
                                         String nodeId, String attemptId, long fencingEpoch,
                                         int attemptNumber) {
        }

        @Override public TaskAssignment getTaskAssignment(String jobId, String vertexId, int subtaskIndex) {
            return null;
        }

        @Override public List<TaskAssignment> getAttemptHistory(String jobId, String vertexId, int subtaskIndex) {
            return Collections.emptyList();
        }

        @Override public void removeTaskAssignment(String jobId, String vertexId, int subtaskIndex) {
        }
    }

    private static final class RecordingMessageService implements io.nop.api.core.message.IMessageService {
        final List<Object> sent = new CopyOnWriteArrayList<>();

        @Override public io.nop.api.core.message.IMessageSubscription subscribe(String topic,
                                                                               io.nop.api.core.message.IMessageConsumer consumer,
                                                                               io.nop.api.core.message.MessageSubscribeOptions options) {
            return new io.nop.api.core.message.IMessageSubscription() {
                @Override public void cancel() {
                }

                @Override public boolean isSuspended() {
                    return false;
                }

                @Override public boolean isCancelled() {
                    return false;
                }

                @Override public void suspend() {
                }

                @Override public void resume() {
                }
            };
        }

        @Override public java.util.concurrent.CompletionStage<Void> sendAsync(String topic, Object message,
                                                                              io.nop.api.core.message.MessageSendOptions options) {
            sent.add(message);
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
    }
}
