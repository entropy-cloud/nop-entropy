/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.checkpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.checkpoint.CheckpointPlan;
import io.nop.stream.core.checkpoint.OperatorStateMapping;
import io.nop.stream.core.checkpoint.ProcessingGuarantee;
import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.common.functions.sink.TwoPhaseCommitSinkFunction;
import io.nop.stream.core.execution.GraphExecutionPlan;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.model.StreamComponents;
import io.nop.stream.core.operators.AbstractStreamOperator;
import io.nop.stream.core.operators.AbstractUdfStreamOperator;
import io.nop.stream.core.operators.StreamOperator;
import io.nop.stream.core.operators.StreamSourceOperator;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;

public class CheckpointPlanBuilder {

    /**
     * Build a CheckpointPlan from the execution plan without StreamComponents.
     * Participants list will be auto-detected from TwoPhaseCommitSinkFunction operators.
     * Uses STRICT_EXACTLY_ONCE as default processing guarantee.
     */
    public static CheckpointPlan build(GraphExecutionPlan executionPlan, String jobId, String pipelineId) {
        return build(executionPlan, jobId, pipelineId, null, null);
    }

    /**
     * Build a CheckpointPlan from the execution plan, extracting checkpoint participants
     * from StreamComponents if provided.
     */
    public static CheckpointPlan build(GraphExecutionPlan executionPlan, String jobId, String pipelineId,
                                       StreamComponents streamComponents) {
        return build(executionPlan, jobId, pipelineId, streamComponents, null);
    }

    /**
     * Build a CheckpointPlan from the execution plan with full configuration.
     *
     * <p>Supports parallelism > 1: generates a {@link TaskLocation} for each subtask
     * of each vertex. Source tasks are identified by checking if the head operator
     * in the chain is a {@link StreamSourceOperator}.
     *
     * @param executionPlan    the execution plan
     * @param jobId            job identifier
     * @param pipelineId       pipeline identifier
     * @param streamComponents optional stream components for participant detection
     * @param checkpointConfig optional checkpoint config providing processing guarantee
     */
    public static CheckpointPlan build(GraphExecutionPlan executionPlan, String jobId, String pipelineId,
                                       StreamComponents streamComponents, CheckpointConfig checkpointConfig) {
        if (executionPlan == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "executionPlan");
        }
        if (jobId == null || jobId.isEmpty()) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "jobId");
        }
        if (pipelineId == null || pipelineId.isEmpty()) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "pipelineId");
        }

        List<TaskLocation> allTasks = new ArrayList<>();
        List<TaskLocation> sourceTasks = new ArrayList<>();
        Map<TaskLocation, List<OperatorStateMapping>> stateMappings = new LinkedHashMap<>();

        for (String vertexId : executionPlan.getSortedVertexIds()) {
            JobVertex vertex = executionPlan.getExecutionVertices().get(vertexId);
            if (vertex == null) {
                throw new StreamException(ERR_STREAM_INVALID_STATE)
                        .param(ARG_DETAIL, "Vertex not found in execution plan: " + vertexId);
            }

            List<Subtask> subtaskList = executionPlan.getSubtasks(vertexId);
            if (subtaskList.isEmpty()) {
                // Fallback: legacy single-task mode (parallelism=1)
                subtaskList = null;
            }

            List<OperatorChain> chains = vertex.getOperatorChains();
            boolean providerHeld = chains == null || chains.isEmpty();
            if (providerHeld && (subtaskList == null || subtaskList.isEmpty())) {
                throw new StreamException(ERR_STREAM_INVALID_STATE)
                        .param(ARG_DETAIL, "Vertex has no operator chains: " + vertexId);
            }

            if (subtaskList != null) {
                // Multi-subtask mode: iterate over all subtasks
                for (Subtask subtask : subtaskList) {
                    // WI6 provider-held vertices: the plan instantiated the per-subtask
                    // chain at setup — introspect the live chain from the invokable
                    // (operator-level source/2PC/keyed markers live there).
                    List<OperatorChain> subtaskChains = providerHeld
                            ? chainsFrom(subtask)
                            : chains;
                    collectSubtaskStates(jobId, pipelineId, vertexId, subtask.getTaskIndex(),
                            subtaskChains, allTasks, sourceTasks, stateMappings);
                }
            } else {
                // Legacy single-task mode (parallelism=1, taskIndex 0)
                collectSubtaskStates(jobId, pipelineId, vertexId, 0,
                        chains, allTasks, sourceTasks, stateMappings);
            }
        }

        // Collect checkpoint participant IDs from StreamComponents or auto-detect
        List<String> participantIds = collectParticipantIds(executionPlan, streamComponents);

        ProcessingGuarantee guarantee = (checkpointConfig != null && checkpointConfig.getProcessingGuarantee() != null)
                ? checkpointConfig.getProcessingGuarantee()
                : ProcessingGuarantee.STRICT_EXACTLY_ONCE;

        return new CheckpointPlan(2, jobId, pipelineId, allTasks, sourceTasks, stateMappings,
                participantIds, guarantee);
    }

    /**
     * Collects one subtask's {@link TaskLocation} and per-operator {@link OperatorStateMapping}s
     * into the aggregate plan collections. Shared by the multi-subtask mode (one call per
     * subtask, {@code taskIndex} from {@link Subtask#getTaskIndex()}) and the legacy
     * single-task mode (one call with {@code taskIndex = 0}) — the collection logic is
     * identical.
     *
     * <p>Per-operator mapping rules: state key is {@code "operator-{globalIndex}"} (global
     * index within the subtask's chains); a non-null keyed state backend adds a
     * {@code "operator-{globalIndex}-keyed"} keyed key; a {@link TwoPhaseCommitSinkFunction}
     * UDF marks the operator as 2PC; a {@link StreamSourceOperator} anywhere in the chains
     * marks the subtask as a source task.
     */
    /** The live per-subtask chain of a provider-held vertex (null-safe). */
    private static List<OperatorChain> chainsFrom(Subtask subtask) {
        if (subtask.getInvokable() instanceof io.nop.stream.core.execution.task.StreamTaskInvokable) {
            OperatorChain chain = ((io.nop.stream.core.execution.task.StreamTaskInvokable)
                    subtask.getInvokable()).getOperatorChain();
            if (chain != null) {
                return java.util.List.of(chain);
            }
        }
        return java.util.List.of();
    }

    private static void collectSubtaskStates(String jobId, String pipelineId, String vertexId, int taskIndex,
                                             List<OperatorChain> chains, List<TaskLocation> allTasks,
                                             List<TaskLocation> sourceTasks,
                                             Map<TaskLocation, List<OperatorStateMapping>> stateMappings) {
        TaskLocation taskLocation = new TaskLocation(jobId, pipelineId, vertexId, taskIndex);
        allTasks.add(taskLocation);

        boolean isSource = false;
        List<OperatorStateMapping> mappings = new ArrayList<>();
        int operatorGlobalIndex = 0;

        for (OperatorChain chain : chains) {
            List<StreamOperator<?>> operators = chain.getOperators();
            for (int i = 0; i < operators.size(); i++) {
                StreamOperator<?> op = operators.get(i);
                int opIndex = operatorGlobalIndex++;

                String opStateKey = "operator-" + opIndex;
                String keyedKey = null;
                boolean is2PC = false;

                if (op instanceof AbstractStreamOperator) {
                    AbstractStreamOperator<?> abstractOp = (AbstractStreamOperator<?>) op;
                    if (abstractOp.getKeyedStateBackend() != null) {
                        keyedKey = "operator-" + opIndex + "-keyed";
                    }
                }

                if (op instanceof AbstractUdfStreamOperator) {
                    Object udf = ((AbstractUdfStreamOperator<?, ?>) op).getUserFunction();
                    if (udf instanceof TwoPhaseCommitSinkFunction) {
                        is2PC = true;
                    }
                }

                if (op instanceof StreamSourceOperator) {
                    isSource = true;
                }

                mappings.add(new OperatorStateMapping(opIndex, opStateKey, keyedKey, is2PC));
            }
        }

        if (isSource) {
            sourceTasks.add(taskLocation);
        }

        stateMappings.put(taskLocation, mappings);
    }

    /**
     * Collects checkpoint participant IDs from {@code streamComponents} when it declares
     * them; otherwise auto-detects vertices whose operator chain contains a
     * {@link TwoPhaseCommitSinkFunction} and emits one participant id per subtask
     * ({@code "{vertexId}-{taskIndex}"}; legacy single-task mode emits
     * {@code "{vertexId}-0"}).
     */
    private static List<String> collectParticipantIds(GraphExecutionPlan executionPlan,
                                                      StreamComponents streamComponents) {
        List<String> participantIds = new ArrayList<>();
        if (streamComponents != null && !streamComponents.getCheckpointParticipants().isEmpty()) {
            participantIds.addAll(streamComponents.getCheckpointParticipants());
        } else {
            // Auto-detect: find operators that contain TwoPhaseCommitSinkFunction
            for (String vertexId : executionPlan.getSortedVertexIds()) {
                JobVertex vertex = executionPlan.getExecutionVertices().get(vertexId);
                List<Subtask> subtaskList2 = executionPlan.getSubtasks(vertexId);
                boolean found2PC = false;
                outerChain:
                for (OperatorChain chain : vertex.getOperatorChains()) {
                    for (StreamOperator<?> op : chain.getOperators()) {
                        if (op instanceof AbstractUdfStreamOperator) {
                            Object udf = ((AbstractUdfStreamOperator<?, ?>) op).getUserFunction();
                            if (udf instanceof TwoPhaseCommitSinkFunction) {
                                found2PC = true;
                                break outerChain;
                            }
                        }
                    }
                }
                if (found2PC) {
                    if (subtaskList2 != null && !subtaskList2.isEmpty()) {
                        for (Subtask subtask : subtaskList2) {
                            participantIds.add(vertexId + "-" + subtask.getTaskIndex());
                        }
                    } else {
                        participantIds.add(vertexId + "-0");
                    }
                }
            }
        }
        return participantIds;
    }
}
