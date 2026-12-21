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
import io.nop.stream.core.operators.SourceReaderOperator;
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
        return build(executionPlan, jobId, pipelineId, streamComponents, checkpointConfig, null);
    }

    /**
     * WI6: IR-driven overload — participant/state semantics derive from the source IR
     * declarations (null IR = legacy live-discovery behavior).
     */
    public static CheckpointPlan build(GraphExecutionPlan executionPlan, String jobId,
                                       String pipelineId,
                                       io.nop.stream.core.model.graph.GraphIR declaredIR) {
        return build(executionPlan, jobId, pipelineId, null, null, declaredIR);
    }

    /**
     * WI6: full-config build with the job's source {@link GraphIR} when the graph was
     * IR-compiled. When the IR is present it is the SEMANTIC source of truth: the
     * plan's participant ids derive from {@code sink.participant}/{@code node.participant}
     * declarations and durable {@code stateDecls} owners, and the live chain discovery
     * (2PC UDF scan / keyed-backend scan) is demoted to a bidirectional verification —
     * any declaration-vs-live divergence fails closed with a typed error listing both
     * sets. Vertices without {@code irNodeIds} (legacy JobGraphGenerator path) fall
     * back to live discovery only (declaration-matrix alignment is WI10).
     */
    public static CheckpointPlan build(GraphExecutionPlan executionPlan, String jobId, String pipelineId,
                                       StreamComponents streamComponents, CheckpointConfig checkpointConfig,
                                       io.nop.stream.core.model.graph.GraphIR declaredIR) {
        CheckpointPlan plan = buildInternal(executionPlan, jobId, pipelineId, streamComponents,
                checkpointConfig, declaredIR);
        if (declaredIR != null) {
            verifyDeclaredSemantics(executionPlan, declaredIR, plan);
        }
        return plan;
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

                // AR-7(i): SourceReaderOperator is also a source head.
                if (op instanceof StreamSourceOperator || op instanceof SourceReaderOperator) {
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
     * Live 2PC participant 扫描（WI6 校验面）：模板链顶点扫顶点链，provider-held
     * 顶点逐 subtask 扫 setup 后的 live 链——与 state mapping 的采集同一可见面，
     * 确保 live 校验集合不会因 provider-held 顶点的空模板链而漏报。
     */
    private static List<String> liveParticipantScan(GraphExecutionPlan executionPlan) {
        List<String> participantIds = new ArrayList<>();
        for (String vertexId : executionPlan.getSortedVertexIds()) {
            JobVertex vertex = executionPlan.getExecutionVertices().get(vertexId);
            if (vertex == null)
                continue;
            List<Subtask> subtasks = executionPlan.getSubtasks(vertexId);
            boolean found2PC = false;
            List<OperatorChain> chains = vertex.getOperatorChains();
            if (chains != null && !chains.isEmpty()) {
                found2PC = chainsDeclare2PC(chains);
            } else if (subtasks != null) {
                for (Subtask subtask : subtasks) {
                    if (chainsDeclare2PC(chainsFrom(subtask))) {
                        found2PC = true;
                        break;
                    }
                }
            }
            if (found2PC) {
                if (subtasks != null && !subtasks.isEmpty()) {
                    for (Subtask subtask : subtasks) {
                        participantIds.add(vertexId + "-" + subtask.getTaskIndex());
                    }
                } else {
                    participantIds.add(vertexId + "-0");
                }
            }
        }
        return participantIds;
    }

    private static boolean chainsDeclare2PC(List<OperatorChain> chains) {
        if (chains == null)
            return false;
        for (OperatorChain chain : chains) {
            for (StreamOperator<?> op : chain.getOperators()) {
                if (op instanceof AbstractUdfStreamOperator) {
                    Object udf = ((AbstractUdfStreamOperator<?, ?>) op).getUserFunction();
                    if (udf instanceof TwoPhaseCommitSinkFunction) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static CheckpointPlan buildInternal(GraphExecutionPlan executionPlan, String jobId,
                                                String pipelineId, StreamComponents streamComponents,
                                                CheckpointConfig checkpointConfig,
                                                io.nop.stream.core.model.graph.GraphIR declaredIR) {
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

        // WI6: participant ids derive from the IR declarations when the source IR is
        // available (semantic source of truth); the live discovery list is used as the
        // verification set in verifyDeclaredSemantics. Vertices without irNodeIds are
        // invisible to the declaration face — they keep pure live discovery.
        List<String> participantIds;
        if (declaredIR != null) {
            participantIds = declaredParticipantIds(executionPlan, declaredIR);
            if (participantIds.isEmpty()) {
                participantIds = collectParticipantIds(executionPlan, streamComponents);
            }
        } else {
            participantIds = collectParticipantIds(executionPlan, streamComponents);
        }

        ProcessingGuarantee guarantee = (checkpointConfig != null && checkpointConfig.getProcessingGuarantee() != null)
                ? checkpointConfig.getProcessingGuarantee()
                : ProcessingGuarantee.STRICT_EXACTLY_ONCE;

        return new CheckpointPlan(2, jobId, pipelineId, allTasks, sourceTasks, stateMappings,
                participantIds, guarantee);
    }

    /**
     * WI6: participant ids derived from IR declarations — every sink/node flagged
     * {@code participant} contributes "{vertexId}-{taskIndex}" for each subtask of the
     * vertex carrying it. Sink specs are their own vertices (sinks are always chain
     * heads); operator nodes resolve through the vertex's {@code irNodeIds}.
     */
    private static List<String> declaredParticipantIds(GraphExecutionPlan executionPlan,
                                                       io.nop.stream.core.model.graph.GraphIR ir) {
        java.util.Set<String> participantVertexIds = new java.util.TreeSet<>();
        if (ir.getSinks() != null) {
            for (io.nop.stream.core.model.graph.GraphSinkSpec s : ir.getSinks()) {
                if (s.isParticipant())
                    participantVertexIds.add(s.getId());
            }
        }
        // operator-level participants resolve via irNodeIds → vertex
        Map<String, List<String>> nodeToVertex = nodeToVertex(executionPlan);
        for (io.nop.stream.core.model.graph.GraphNode n : ir.getOperators()) {
            if (n.isParticipant()) {
                List<String> holders = nodeToVertex.get(n.getId());
                String vertexId = holders == null || holders.isEmpty() ? null : holders.get(0);
                if (vertexId == null) {
                    // 声明面不可见顶点（legacy 路径）——交由 live 发现覆盖
                    continue;
                }
                participantVertexIds.add(vertexId);
            }
        }
        List<String> ids = new ArrayList<>();
        for (String vertexId : participantVertexIds) {
            List<Subtask> subtasks = executionPlan.getSubtasks(vertexId);
            if (subtasks != null && !subtasks.isEmpty()) {
                for (Subtask subtask : subtasks) {
                    ids.add(vertexId + "-" + subtask.getTaskIndex());
                }
            } else {
                ids.add(vertexId + "-0");
            }
        }
        return ids;
    }

    /** node id → 携带它的顶点 id（经各顶点的 irNodeIds；legacy 顶点不可见）。 */
    private static Map<String, List<String>> nodeToVertex(GraphExecutionPlan executionPlan) {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (String vertexId : executionPlan.getSortedVertexIds()) {
            JobVertex vertex = executionPlan.getExecutionVertices().get(vertexId);
            if (vertex == null || vertex.getIrNodeIds() == null)
                continue;
            for (String nodeId : vertex.getIrNodeIds()) {
                map.computeIfAbsent(nodeId, k -> new ArrayList<>()).add(vertexId);
            }
        }
        return map;
    }

    /**
     * WI6 双向 fail-closed 校验：IR 声明（participant / KEYED state owner）与 live
     * 发现（2PC UDF 扫描 / keyed backend 扫描）必须一致——
     * <ul>
     *   <li>participant：声明集合（已写入 plan）与 live 2PC 发现集合逐元素相等；</li>
     *   <li>keyed state：每个 KEYED scope 的 durable state owner 所在顶点在 owner
     *       的链位上必须存在 live keyed 映射；每个 live keyed 链位必须对应一个
     *       KEYED owner（声明缺 = 静默状态漂移，拒绝）。</li>
     * </ul>
     * irNodeIds 不可见的顶点（legacy 路径）不参与校验。
     */
    private static void verifyDeclaredSemantics(GraphExecutionPlan executionPlan,
                                                io.nop.stream.core.model.graph.GraphIR ir,
                                                CheckpointPlan plan) {
        // ---- participant 双向校验（仅覆盖声明可见顶点）
        java.util.Set<String> declared = new java.util.TreeSet<>(plan.getCheckpointParticipants());
        java.util.Set<String> liveAll = new java.util.TreeSet<>(liveParticipantScan(executionPlan));
        Map<String, List<String>> nodeToVertex = nodeToVertex(executionPlan);
        // live 集合里只保留声明可见顶点（legacy 顶点不参与）
        java.util.Set<String> visible = new java.util.TreeSet<>();
        for (String vertexId : executionPlan.getSortedVertexIds()) {
            JobVertex v = executionPlan.getExecutionVertices().get(vertexId);
            if (v != null && v.getIrNodeIds() != null) {
                visible.add(vertexId);
            }
        }
        java.util.Set<String> liveVisible = new java.util.TreeSet<>();
        for (String p : liveAll) {
            int cut = p.lastIndexOf('-');
            String vertexId = cut > 0 ? p.substring(0, cut) : p;
            if (visible.contains(vertexId)) {
                liveVisible.add(p);
            }
        }
        // declared 中来自不可见顶点的条目无法被 live 覆盖——剔除后比较
        java.util.Set<String> declaredVisible = new java.util.TreeSet<>();
        for (String p : declared) {
            int cut = p.lastIndexOf('-');
            String vertexId = cut > 0 ? p.substring(0, cut) : p;
            if (visible.contains(vertexId)) {
                declaredVisible.add(p);
            }
        }
        if (!declaredVisible.equals(liveVisible)) {
            java.util.Set<String> onlyDeclared = new java.util.TreeSet<>(declaredVisible);
            onlyDeclared.removeAll(liveVisible);
            java.util.Set<String> onlyLive = new java.util.TreeSet<>(liveVisible);
            onlyLive.removeAll(declaredVisible);
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "IR checkpoint declaration vs live discovery mismatch (fail-closed): "
                            + "declared-only=" + onlyDeclared + ", live-only=" + onlyLive
                            + " — the IR participant/state declarations are the semantic "
                            + "source of truth; align the DSL declarations with the "
                            + "assembled operators (2PC/keyed markers)");
        }

        // ---- keyed state 双向校验（KEYED owner ↔ live keyed 链位）
        java.util.Set<String> keyedOwners = new java.util.TreeSet<>();
        if (ir.getStates() != null) {
            for (io.nop.stream.core.model.graph.GraphStateDecl s : ir.getStates()) {
                if ("KEYED".equalsIgnoreCase(s.getScope()) && s.getOwner() != null) {
                    keyedOwners.add(s.getOwner());
                }
            }
        }
        // live keyed 链位：vertexId + "#" + opIndex → node id
        java.util.Set<String> liveKeyedNodes = new java.util.TreeSet<>();
        for (Map.Entry<TaskLocation, List<OperatorStateMapping>> e : plan.getStateMappings().entrySet()) {
            JobVertex v = executionPlan.getExecutionVertices().get(e.getKey().getVertexId());
            if (v == null || v.getIrNodeIds() == null)
                continue;
            List<String> nodeIds = v.getIrNodeIds();
            for (OperatorStateMapping m : e.getValue()) {
                if (m.hasKeyedState() && m.getOperatorIndex() < nodeIds.size()) {
                    liveKeyedNodes.add(nodeIds.get(m.getOperatorIndex()));
                }
            }
        }
        java.util.Set<String> declaredKeyedOwnerVertices = new java.util.TreeSet<>();
        for (String owner : keyedOwners) {
            String vertexId = nodeToVertex.get(owner) != null && !nodeToVertex.get(owner).isEmpty()
                    ? nodeToVertex.get(owner).get(0) : null;
            if (vertexId != null && visible.contains(vertexId)) {
                declaredKeyedOwnerVertices.add(owner);
            }
        }
        if (!declaredKeyedOwnerVertices.equals(liveKeyedNodes)) {
            java.util.Set<String> onlyDeclared = new java.util.TreeSet<>(declaredKeyedOwnerVertices);
            onlyDeclared.removeAll(liveKeyedNodes);
            java.util.Set<String> onlyLive = new java.util.TreeSet<>(liveKeyedNodes);
            onlyLive.removeAll(declaredKeyedOwnerVertices);
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "IR keyed-state declaration vs live keyed-backend mismatch (fail-closed): "
                            + "declared-without-live-keyed=" + onlyDeclared
                            + ", live-keyed-without-declaration=" + onlyLive
                            + " — durable keyed state must be declared in the IR and "
                            + "assembled symmetrically");
        }

        // ---- 结构 scope 校验（E3 WI6 durable-state 门）：owner 的装配形态必须
        // 与 scope 语义一致——ENUMERATOR/READER owner 必须是 source 节点，
        // PARTICIPANT owner 必须是声明了 participant 的 sink。
        java.util.Set<String> sourceIds = new java.util.TreeSet<>();
        if (ir.getSources() != null) {
            for (io.nop.stream.core.model.graph.GraphSourceSpec src : ir.getSources()) {
                sourceIds.add(src.getId());
            }
        }
        // commit 语义面：owner 须是声明了非 none commitProtocol 的 sink（2PC participant
        // 标志只是子集——derive 对任何非 none commit sink 都产出 commit-state）
        java.util.Set<String> commitSinkIds = new java.util.TreeSet<>();
        if (ir.getSinks() != null) {
            for (io.nop.stream.core.model.graph.GraphSinkSpec sink : ir.getSinks()) {
                String protocol = sink.getCommitProtocol();
                if (sink.isParticipant()
                        || (protocol != null && !"none".equalsIgnoreCase(protocol)))
                    commitSinkIds.add(sink.getId());
            }
        }
        // F-nop-stream-runtime-10: same null guard as the keyed segment above —
        // GraphIR.getStates() defaults to an empty list but the setter accepts
        // null, and this fail-closed gate must surface a typed verification
        // failure, never a bare NPE.
        if (ir.getStates() != null) {
            for (io.nop.stream.core.model.graph.GraphStateDecl st : ir.getStates()) {
                String scope = st.getScope() == null ? "" : st.getScope().toUpperCase(java.util.Locale.ROOT);
                String owner = st.getOwner();
                if ("ENUMERATOR".equals(scope) || "READER".equals(scope)) {
                    if (!sourceIds.contains(owner)) {
                        throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                                "IR durable state '" + st.getName() + "' declares scope " + scope
                                        + " with owner '" + owner + "' which is not a declared "
                                        + "source — enumerator/reader state belongs to sources");
                    }
                } else if ("PARTICIPANT".equals(scope)) {
                    if (!commitSinkIds.contains(owner)) {
                        throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                                "IR durable state '" + st.getName() + "' declares scope PARTICIPANT "
                                        + "with owner '" + owner + "' which is not a sink with a "
                                        + "commit protocol — commit state belongs to commit-semantics sinks");
                    }
                }
            }
        }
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
