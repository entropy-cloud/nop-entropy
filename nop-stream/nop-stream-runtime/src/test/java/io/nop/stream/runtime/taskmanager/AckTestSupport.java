package io.nop.stream.runtime.taskmanager;

import io.nop.api.core.message.IMessageConsumer;
import io.nop.api.core.message.IMessageService;
import io.nop.api.core.message.IMessageSubscription;
import io.nop.api.core.message.MessageSendOptions;
import io.nop.api.core.message.MessageSubscribeOptions;
import io.nop.stream.runtime.cluster.ClusterRegistry;
import io.nop.stream.runtime.cluster.CoordinatorInfo;
import io.nop.stream.runtime.cluster.LeaseInfo;
import io.nop.stream.runtime.cluster.NodeInfo;
import io.nop.stream.runtime.cluster.TaskAssignment;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Minimal doubles for the {@link CheckpointAckSender} unit pins. */
final class AckTestSupport {

    private AckTestSupport() {
    }

    static TaskManager newTaskManager() {
        return new TaskManager("ack-node", "localhost:9491", 4,
                new NoopMessageService(), new NoopClusterRegistry(), "control-topic");
    }

    static final class NoopMessageService implements IMessageService {
        @Override
        public IMessageSubscription subscribe(String topic, IMessageConsumer consumer,
                                              MessageSubscribeOptions options) {
            return new IMessageSubscription() {
                @Override public void cancel() { }
                @Override public boolean isSuspended() { return false; }
                @Override public boolean isCancelled() { return false; }
                @Override public void suspend() { }
                @Override public void resume() { }
            };
        }

        @Override
        public CompletionStage<Void> sendAsync(String topic, Object message,
                                               MessageSendOptions options) {
            return CompletableFuture.completedFuture(null);
        }
    }

    static final class NoopClusterRegistry implements ClusterRegistry {
        final Map<String, Object> registeredNodes = new ConcurrentHashMap<>();

        @Override public void registerCoordinator(String jobId, String coordinatorId, long fencingEpoch) { }
        @Override public CoordinatorInfo getActiveCoordinator(String jobId) { return null; }
        @Override public void registerNode(String nodeId, String endpoint, int capacity) {
            registeredNodes.put(nodeId, new Object());
        }
        @Override public boolean renewLease(String nodeId, long leaseTimeoutMs) { return true; }
        @Override public LeaseInfo getNodeLease(String nodeId) { return null; }
        @Override public List<NodeInfo> getActiveNodes() {
            return List.of(new NodeInfo("ack-node", "localhost:9491", 4,
                    System.currentTimeMillis(), System.currentTimeMillis()));
        }
        @Override public void assignTask(String jobId, String vertexId, int subtaskIndex,
                                         String nodeId, String attemptId, long fencingEpoch,
                                         int attemptNumber) { }
        @Override public TaskAssignment getTaskAssignment(String jobId, String vertexId, int subtaskIndex) {
            return null;
        }
        @Override public List<TaskAssignment> getAttemptHistory(String jobId, String vertexId, int subtaskIndex) {
            return Collections.emptyList();
        }
        @Override public void removeTaskAssignment(String jobId, String vertexId, int subtaskIndex) { }
    }
}
