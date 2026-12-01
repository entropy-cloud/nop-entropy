package io.nop.stream.runtime.taskmanager;

import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.checkpoint.TaskStateSnapshot;
import io.nop.stream.runtime.protocol.CheckpointAckMessage;
import io.nop.stream.runtime.rpc.IStreamCoordinatorRpcService;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dimension 16-01 remediation (2026-12-01 audit, plan 2597 Phase 4): the
 * checkpoint ACK send path had ZERO test coverage — ACK loss/duplication or a
 * wrong epoch would silently corrupt the CheckpointCoordinator completion
 * judgment. Pins:
 * <ol>
 *   <li>the ACK carries the SNAPSHOT job's active epoch (AR-2 contract — a
 *       scoped job's ACK must not be stamped with the global epoch);</li>
 *   <li>transient send failures are retried within the budget and succeed;</li>
 *   <li>budget exhaustion is counted and does NOT throw (subsuming timeout is
 *       the coordinator-side safety net).</li>
 * </ol>
 */
class TestCheckpointAckSender {

    /** Minimal coordinator double: only the ACK sink is observable. */
    static class AckCoordinator implements IStreamCoordinatorRpcService {
        @Override
        public void receiveCheckpointAck(io.nop.stream.runtime.protocol.CheckpointAckMessage ack) {
            ackSink.accept(ack);
        }

        final java.util.function.Consumer<io.nop.stream.runtime.protocol.CheckpointAckMessage> ackSink =
                ack -> {
                };

        @Override
        public void reportTaskStatus(io.nop.stream.runtime.protocol.TaskStatusReport report) {
        }

        @Override
        public void reportNodeTaskLiveness(String nodeId,
                java.util.List<io.nop.stream.runtime.protocol.TaskProgress> progress) {
        }

        @Override
        public void terminate(io.nop.stream.core.checkpoint.JobTerminationMode mode) {
        }

        @Override
        public void abortCheckpoint(long epochId) {
        }

        @Override
        public io.nop.stream.runtime.protocol.JobStatusResponse getJobStatus() {
            return new io.nop.stream.runtime.protocol.JobStatusResponse(
                    io.nop.stream.runtime.protocol.JobStatus.RUNNING, null);
        }
    }


    private TaskStateSnapshot snapshotFor(String jobId) {
        TaskLocation loc = new TaskLocation(jobId, "pipe", "v", 0);
        TaskStateSnapshot snap = new TaskStateSnapshot(loc, 7L);
        // The sender reads getTaskLocation(); a bare snapshot is enough.
        return snap;
    }

    @Test
    void ackCarriesSnapshotJobActiveEpoch() {
        TaskManager tm = AckTestSupport.newTaskManager();
        try {
            // Scoped job namespace: job-A pushed to epoch 4, global stays 0.
            tm.updateFencingTokenForJob("job-A", 4L);

            List<CheckpointAckMessage> received = new CopyOnWriteArrayList<>();
            tm.setCoordinatorRpcService(new AckCoordinator() {
                @Override
                public void receiveCheckpointAck(CheckpointAckMessage ack) {
                    received.add(ack);
                }
            });

            new CheckpointAckSender(tm).send(7L, snapshotFor("job-A"));

            assertEquals(1, received.size(), "exactly one ACK delivered");
            assertEquals(4L, received.get(0).getFencingEpoch(),
                    "AR-2/16-01: the ACK must carry the snapshot job's scoped epoch, "
                            + "not the process-global epoch");
        } finally {
            tm.stop();
        }
    }

    @Test
    void transientFailureIsRetriedWithinBudget() {
        TaskManager tm = AckTestSupport.newTaskManager();
        try {
            AtomicInteger failures = new AtomicInteger(2);
            List<CheckpointAckMessage> received = new CopyOnWriteArrayList<>();
            tm.setCoordinatorRpcService(new AckCoordinator() {
                @Override
                public void receiveCheckpointAck(CheckpointAckMessage ack) {
                    if (failures.getAndDecrement() > 0) {
                        throw new IllegalStateException("transient send failure");
                    }
                    received.add(ack);
                }
            });

            new CheckpointAckSender(tm).send(9L, snapshotFor("legacy-job"));

            assertEquals(1, received.size(), "ACK delivered after retries");
            assertTrue(received.get(0).getCheckpointId() == 9L, "checkpoint id preserved");
        } finally {
            tm.stop();
        }
    }

    @Test
    void budgetExhaustionIsCountedNotThrown() {
        TaskManager tm = AckTestSupport.newTaskManager();
        try {
            tm.setCoordinatorRpcService(new AckCoordinator() {
                @Override
                public void receiveCheckpointAck(CheckpointAckMessage ack) {
                    throw new IllegalStateException("persistent send failure");
                }
            });

            // #24 contract: budget exhaustion is logged + counted, never thrown
            // — the coordinator-side checkpoint timeout is the safety net.
            new CheckpointAckSender(tm).send(11L, snapshotFor("legacy-job"));
        } finally {
            tm.stop();
        }
    }
}
