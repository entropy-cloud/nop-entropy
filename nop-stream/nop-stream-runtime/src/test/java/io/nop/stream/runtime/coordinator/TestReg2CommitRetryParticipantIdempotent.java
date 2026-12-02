/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.coordinator;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.CheckpointIDCounter;
import io.nop.stream.core.checkpoint.participant.CheckpointParticipant;
import io.nop.stream.core.execution.plan.DeploymentPlan;
import io.nop.stream.core.execution.plan.PartitionedPlan;
import io.nop.stream.runtime.checkpoint.CheckpointCoordinator;
import io.nop.stream.runtime.checkpoint.storage.LocalFileCheckpointStorage;
import io.nop.stream.runtime.cluster.TaskAssignment;
import io.nop.stream.runtime.rpc.IStreamTaskRpcService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * REG-2 regression pin (plan 2026-12-02 Phase 1): repeated
 * {@code reportCommitFailure} calls must register the synthetic commit-retry
 * participant exactly ONCE per job.
 *
 * <p>Pre-fix every report added a fresh anonymous participant to the
 * {@link CheckpointCoordinator}; participants are only cleared on shutdown, so
 * N failure reports meant every subsequent commit round fanned out
 * {@code notifyCheckpointCompleteForJob} N+1 times to the whole job (linear
 * fan-out amplification + participant leak).
 *
 * <p>Also pins 2597-AR-10(b): the synthetic participant's
 * {@code finishCommit(epoch, true)} re-delivers the completion to every
 * assigned node exactly once per round (the TM→Coordinator commit-failure
 * back-report path).
 */
class TestReg2CommitRetryParticipantIdempotent {

    private static final String JOB_ID = "reg2-commit-retry";
    private static final String COORDINATOR_ID = "coordinator-reg2";

    @TempDir
    Path tempDir;

    private TestJobCoordinatorAuditFixes.OrderedMockClusterRegistry clusterRegistry;
    private CheckpointCoordinator checkpointCoordinator;
    private Map<String, IStreamTaskRpcService> taskRpcServices;
    private CountingTaskRpcService rpcA;
    private CountingTaskRpcService rpcB;
    private CountingTaskRpcService rpcC;
    private DeploymentPlan deploymentPlan;
    private final List<JobCoordinator> coordinators = new ArrayList<>();

    @BeforeEach
    void setUp() {
        clusterRegistry = new TestJobCoordinatorAuditFixes.OrderedMockClusterRegistry();

        LocalFileCheckpointStorage storage = new LocalFileCheckpointStorage(tempDir.toString());
        CheckpointIDCounter idCounter = new CheckpointIDCounter();
        CheckpointConfig config = CheckpointConfig.builder()
                .checkpointEnabled(true)
                .checkpointInterval(1000L)
                .checkpointTimeout(10000L)
                .maxConcurrentCheckpoints(1)
                .build();
        checkpointCoordinator = new CheckpointCoordinator(JOB_ID, "pipeline-0", idCounter, storage, config);

        rpcA = new CountingTaskRpcService();
        rpcB = new CountingTaskRpcService();
        rpcC = new CountingTaskRpcService();
        taskRpcServices = new LinkedHashMap<>();
        taskRpcServices.put("node-1", rpcA);
        taskRpcServices.put("node-2", rpcB);
        taskRpcServices.put("node-3", rpcC);

        clusterRegistry.registerNode("node-1", "localhost:8081", 4);
        clusterRegistry.registerNode("node-2", "localhost:8082", 4);
        clusterRegistry.registerNode("node-3", "localhost:8083", 4);

        Map<String, PartitionedPlan.VertexPlan> vertexPlans = new LinkedHashMap<>();
        vertexPlans.put("source", new PartitionedPlan.VertexPlan("source", 1, null));
        vertexPlans.put("mid", new PartitionedPlan.VertexPlan("mid", 1, null));
        vertexPlans.put("sink", new PartitionedPlan.VertexPlan("sink", 1, null));
        List<PartitionedPlan.EdgePlan> edgePlans = new ArrayList<>();
        edgePlans.add(new PartitionedPlan.EdgePlan("source", "mid",
                io.nop.stream.core.execution.plan.PartitionPolicy.FORWARD));
        edgePlans.add(new PartitionedPlan.EdgePlan("mid", "sink",
                io.nop.stream.core.execution.plan.PartitionPolicy.FORWARD));
        PartitionedPlan partitionedPlan = new PartitionedPlan(
                JOB_ID, "pipeline-0", vertexPlans, edgePlans, null, null);
        deploymentPlan = new DeploymentPlan(
                JOB_ID, "pipeline-0", partitionedPlan,
                "local", "memory", "local", null, null);
    }

    @AfterEach
    void tearDown() {
        for (JobCoordinator c : coordinators) {
            try {
                c.stop();
            } catch (Exception ignored) {
                // best-effort cleanup
            }
        }
        try {
            checkpointCoordinator.shutdown();
        } catch (Exception ignored) {
            // best-effort cleanup
        }
    }

    private JobCoordinator newCoordinator() {
        JobCoordinator c = new JobCoordinator(
                JOB_ID, COORDINATOR_ID, deploymentPlan,
                clusterRegistry, checkpointCoordinator, taskRpcServices);
        coordinators.add(c);
        return c;
    }

    @Test
    void repeatedCommitFailureReportsRegisterExactlyOneParticipant() throws Exception {
        JobCoordinator coordinator = newCoordinator();
        coordinator.start();
        coordinator.assignTasks();

        assertEquals(0, checkpointCoordinator.getParticipants().size(),
                "no synthetic participant before any failure report");

        // two independent TM-side commit failures for the same job
        coordinator.reportCommitFailure(101, JOB_ID, "sink", 0, "SimulatedCommitFailure: e1");
        coordinator.reportCommitFailure(102, JOB_ID, "sink", 0, "SimulatedCommitFailure: e2");

        assertEquals(1, checkpointCoordinator.getParticipants().size(),
                "REG-2: repeated failure reports must be idempotent — exactly one "
                        + "synthetic participant (pre-fix: one per report, linear fan-out growth)");

        // 2597-AR-10(b): the synthetic participant re-fans-out the completion to
        // every assigned node exactly once per round.
        CheckpointParticipant participant = checkpointCoordinator.getParticipants().get(0);
        assertEquals("remote-commit-retry",
                participant.saveState(1).getTaskLocation().getVertexId(),
                "the synthetic participant must be the recognizable remote-commit-retry one");
        participant.finishCommit(201, true);
        assertEquals(1, rpcA.notifyCount.get(), "node-1 notified exactly once per round");
        assertEquals(1, rpcB.notifyCount.get(), "node-2 notified exactly once per round");
        assertEquals(1, rpcC.notifyCount.get(), "node-3 notified exactly once per round");
        participant.finishCommit(202, true);
        assertEquals(6, rpcA.notifyCount.get() + rpcB.notifyCount.get() + rpcC.notifyCount.get(),
                "each round fans out exactly once per node (2 rounds x 3 nodes) — "
                        + "no accumulated duplicates");
    }

    @Test
    void foreignJobReportDoesNotRegisterParticipant() {
        JobCoordinator coordinator = newCoordinator();
        coordinator.reportCommitFailure(1, "some-other-job", "sink", 0, "foreign");
        assertEquals(0, checkpointCoordinator.getParticipants().size(),
                "a foreign job's report must not register anything on this coordinator");
    }

    /** Recording service that also counts the commit-completion re-fan-out. */
    static class CountingTaskRpcService extends CoordinatorTestSupport.RecordingTaskRpcService {
        final AtomicLong notifyCount = new AtomicLong();

        @Override
        public void notifyCheckpointCompleteForJob(String jobId, long checkpointId, long fencingEpoch) {
            notifyCount.incrementAndGet();
        }
    }
}
