/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.nop.api.core.annotations.core.Internal;

import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.execution.buffer.BufferPool;
import io.nop.stream.core.execution.buffer.IBufferPool;
import io.nop.stream.core.execution.flow.EdgeConfig;
import io.nop.stream.core.execution.materialization.InMemoryMaterializationPoint;
import io.nop.stream.core.execution.plan.DeploymentPlan;
import io.nop.stream.core.execution.plan.PartitionedPlan;
import io.nop.stream.core.execution.plan.PartitionPolicy;
import io.nop.stream.core.execution.plan.PartitionPolicyAware;
import io.nop.stream.core.execution.task.StreamTaskInvokable;
import io.nop.stream.core.execution.task.Subtask;
import io.nop.stream.core.jobgraph.JobEdge;
import io.nop.stream.core.jobgraph.JobGraph;
import io.nop.stream.core.jobgraph.JobVertex;
import io.nop.stream.core.jobgraph.OperatorChain;
import io.nop.stream.core.jobgraph.region.RegionDecomposition;
import io.nop.stream.core.jobgraph.region.RegionId;
import io.nop.stream.core.operators.AbstractUdfStreamOperator;
import io.nop.stream.core.operators.StreamOperator;
import io.nop.stream.core.operators.StreamSourceOperator;

import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_CYCLIC_JOB_GRAPH;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;

/**
 * Builds an execution plan from a JobGraph, creating data exchange channels
 * (ResultPartition, InputChannel) for inter-task communication.
 *
 * <p>For each vertex with parallelism N, N {@link Subtask} instances are created.
 * For each JobEdge, a matrix of ResultPartitions is created:
 * sourceParallelism × targetParallelition partitions. Each source subtask's
 * RecordWriter holds the targetParallelism partitions for that edge. Each target
 * subtask's InputGate receives from all sourceParallelism partitions.
 *
 * <p>Partition routing is determined by the edge's {@link PartitionPolicy}:
 * <ul>
 *   <li>FORWARD: 1:1 mapping, source subtask i → target subtask i (modulo target parallelism)</li>
 *   <li>HASH: key-based routing via {@link io.nop.stream.core.common.state.shard.StateShard#stableHash}</li>
 *   <li>REBALANCE: round-robin across all target subtasks</li>
 * </ul>
 *
 * <p>Vertices are sorted in topological order (sources first, sinks last)
 * so that tasks can be submitted in dependency order.
 *
 * <p>This class is used by both the non-checkpoint execution path
 * ({@code StreamExecutionEnvironment}) and the checkpoint execution path
 * ({@code GraphModelCheckpointExecutor}).
 */
@Internal
public class GraphExecutionPlan {

    private static final Logger LOG = LoggerFactory.getLogger(GraphExecutionPlan.class);

    /**
     * Default global (cross-partition aggregate) element capacity used when a caller
     * invokes a {@code build(...)} overload that does not pass an explicit pool.
     *
     * <p>This is intentionally generous so that existing tests and small jobs are
     * unaffected by the global bound; production deployments should pass an explicit
     * {@link IBufferPool} sized to the real memory budget. The constant exists so the
     * global bound is observable (and testable) rather than unbounded.
     */
    public static final int DEFAULT_GLOBAL_BUFFER_CAPACITY = 65536;

    private final List<String> sortedVertexIds;
    private final Map<String, JobVertex> executionVertices;
    private final Map<String, StreamTaskInvokable> invokables;

    /**
     * Subtasks indexed by vertexId then taskIndex.
     * When parallelism=1 (legacy mode), each vertex has exactly one subtask at index 0.
     */
    private final Map<String, List<Subtask>> subtasks;

    /**
     * The per-job buffer pool shared by all local {@code ResultPartition} instances in
     * this plan. May be {@code null} for plans built via {@link #create(...)} (runtime
     * builders that supply their own, possibly remote, partitions).
     */
    private final IBufferPool bufferPool;

    /**
     * The region decomposition of the source {@link JobGraph} (Stage 44
     * successor plan 2). Populated by {@link #build}; {@code null} for plans
     * built via {@link #create} (runtime builders that do not have a JobGraph
     * to decompose).
     */
    private final RegionDecomposition regionDecomposition;

    private GraphExecutionPlan(List<String> sortedVertexIds,
                                Map<String, JobVertex> executionVertices,
                                Map<String, StreamTaskInvokable> invokables,
                                Map<String, List<Subtask>> subtasks,
                                IBufferPool bufferPool) {
        this(sortedVertexIds, executionVertices, invokables, subtasks, bufferPool, null);
    }

    private GraphExecutionPlan(List<String> sortedVertexIds,
                                Map<String, JobVertex> executionVertices,
                                Map<String, StreamTaskInvokable> invokables,
                                Map<String, List<Subtask>> subtasks,
                                IBufferPool bufferPool,
                                RegionDecomposition regionDecomposition) {
        this.sortedVertexIds = sortedVertexIds;
        this.executionVertices = executionVertices;
        this.invokables = invokables;
        this.subtasks = subtasks;
        this.bufferPool = bufferPool;
        this.regionDecomposition = regionDecomposition;
    }

    /**
     * Creates a GraphExecutionPlan from pre-built components.
     * Used by runtime-level builders that create custom partition types.
     *
     * @param sortedVertexIds  topologically sorted vertex IDs
     * @param executionVertices map of vertexId to JobVertex
     * @param invokables       map of vertexId to StreamTaskInvokable
     * @param subtasks         map of vertexId to list of subtasks
     * @return a new GraphExecutionPlan
     */
    public static GraphExecutionPlan create(List<String> sortedVertexIds,
                                            Map<String, JobVertex> executionVertices,
                                            Map<String, StreamTaskInvokable> invokables,
                                            Map<String, List<Subtask>> subtasks) {
        // create() is used by runtime-level builders that supply their own partitions
        // (e.g. RemoteResultPartition). Such partitions intentionally bypass the pool,
        // so no pool is attached to a create()-built plan.
        return new GraphExecutionPlan(sortedVertexIds, executionVertices, invokables, subtasks, null);
    }

    /**
     * Builds an execution plan from the given JobGraph.
     *
     * <p>For each edge, ResultPartitions are created and wired into the
     * upstream RecordWriter and downstream InputGate. Vertices with no
     * edges use SELF_CONTAINED mode (identical to single-chain behavior).
     * Uses default barrier alignment (true = STRICT_EXACTLY_ONCE).
     *
     * @param jobGraph the job graph to plan execution for
     * @return the execution plan
     */
    public static GraphExecutionPlan build(JobGraph jobGraph) {
        return build(jobGraph, null, true);
    }

    /**
     * Builds an execution plan from the given JobGraph with an optional DeploymentPlan.
     *
     * <p>When a DeploymentPlan is provided, its edge configuration and memory budget
     * can influence the execution plan construction. When null, default behavior applies.
     * Uses default barrier alignment (true = STRICT_EXACTLY_ONCE).
     *
     * @param jobGraph       the job graph to plan execution for
     * @param deploymentPlan optional deployment plan (null uses default behavior)
     * @return the execution plan
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan) {
        return build(jobGraph, deploymentPlan, true);
    }

    /**
     * Builds an execution plan from the given JobGraph with full configuration.
     *
     * <p>Supports parallelism > 1: for each vertex with parallelism N, N subtasks are created.
     * For each edge, a matrix of sourceParallelism × targetParallelism ResultPartitions
     * is allocated. The partition routing strategy is determined by the edge's
     * {@link PartitionPolicy} (resolved from the DeploymentPlan or defaulting to FORWARD).
     *
     * @param jobGraph         the job graph to plan execution for
     * @param deploymentPlan   optional deployment plan (null uses default behavior)
     * @param barrierAlignment if true, InputGates use barrier alignment (STRICT_EXACTLY_ONCE);
     *                         if false, they allow records to flow through during barriers (AT_LEAST_ONCE)
     * @return the execution plan
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment) {
        return build(jobGraph, deploymentPlan, barrierAlignment, InputGate.DEFAULT_ALIGNMENT_TIMEOUT_MS);
    }

    /**
     * W-07 (CRA 8.42 R4-02, ruling C.2): LOCAL-execution build entry — carries the
     * executing env's execution-context-local {@link io.nop.stream.core.datastream.SideOutputRegistry}
     * into every invokable this plan creates, so the runtime read points consult
     * the SAME registry the assembly-time {@code getSideOutput(tag).sink(...)}
     * registrations landed in (one execution context = one side-output scope).
     * The remote build path (RemoteGraphExecutionPlanBuilder) deliberately does
     * NOT carry one — read misses answer the existing NO_CONSUMER fail-fast
     * (split-process semantics, explicitly tightened for the embedded same-JVM
     * remote form).
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment,
                                           io.nop.stream.core.datastream.SideOutputRegistry sideOutputRegistry) {
        return build(jobGraph, deploymentPlan, barrierAlignment, InputGate.DEFAULT_ALIGNMENT_TIMEOUT_MS,
                new BufferPool(DEFAULT_GLOBAL_BUFFER_CAPACITY), false,
                InputGate.DEFAULT_ALIGNMENT_TIMEOUT_MS, sideOutputRegistry);
    }

    /**
     * Builds an execution plan from the given JobGraph with full configuration including
     * barrier alignment timeout.
     *
     * <p>A per-job {@link IBufferPool} with {@link #DEFAULT_GLOBAL_BUFFER_CAPACITY} is
     * created internally (one pool shared by all partitions in the returned plan). Use
     * {@link #build(JobGraph, DeploymentPlan, boolean, long, IBufferPool)} to pass an
     * explicit pool (e.g. sized to a real memory budget).
     *
     * @param jobGraph                the job graph to plan execution for
     * @param deploymentPlan          optional deployment plan (null uses default behavior)
     * @param barrierAlignment        if true, InputGates use barrier alignment
     * @param barrierAlignmentTimeout maximum time in ms for barrier alignment before timeout
     * @return the execution plan
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment, long barrierAlignmentTimeout) {
        return build(jobGraph, deploymentPlan, barrierAlignment, barrierAlignmentTimeout,
                false, InputGate.DEFAULT_ALIGNMENT_TIMEOUT_MS);
    }

    /**
     * Stage 43 (unaligned checkpoint): builds an execution plan with full
     * barrier-alignment AND aligned→unaligned fallback configuration. The
     * unaligned flags are threaded into every multi-input {@link InputGate} so
     * that, under sustained backpressure, a checkpoint switches to unaligned mode
     * after {@code unalignedThreshold} ms instead of waiting until
     * {@code barrierAlignmentTimeout} and failing the task.
     *
     * <p>Callers MUST have validated (e.g. via
     * {@code CheckpointConfig.validateUnalignedConfig()}) that when
     * {@code unalignedCheckpointEnabled=true},
     * {@code unalignedThreshold < barrierAlignmentTimeout}.
     *
     * @param jobGraph                 the job graph to plan execution for
     * @param deploymentPlan           optional deployment plan (null uses default behavior)
     * @param barrierAlignment         if true, InputGates use barrier alignment
     * @param barrierAlignmentTimeout  maximum ms for barrier alignment before timeout
     * @param unalignedCheckpointEnabled whether aligned→unaligned fallback is enabled
     * @param unalignedThreshold       aligned→unaligned mode-switch threshold in ms
     * @return the execution plan
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment, long barrierAlignmentTimeout,
                                           boolean unalignedCheckpointEnabled, long unalignedThreshold) {
        return build(jobGraph, deploymentPlan, barrierAlignment, barrierAlignmentTimeout,
                new BufferPool(DEFAULT_GLOBAL_BUFFER_CAPACITY),
                unalignedCheckpointEnabled, unalignedThreshold);
    }

    /**
     * Builds an execution plan from the given JobGraph with an explicit per-job
     * {@link IBufferPool}.
     *
     * <p>The supplied pool is shared by all local {@code ResultPartition} instances in
     * the returned plan, giving a single observable cross-partition global aggregate
     * bound for one execution. Each partition's per-partition capacity is resolved from
     * {@link EdgeConfig#getQueueCapacity()} (falling back to
     * {@link ResultPartition#DEFAULT_CAPACITY} when no {@code EdgeConfig} is available).
     *
     * <p>Pool ownership: the returned plan holds the pool reference via
     * {@link #getBufferPool()}; callers should {@link IBufferPool#close()} it (directly
     * or via {@link #closeBufferPool()}) when execution ends or the plan is abandoned on
     * recovery, so any producer blocked on global exhaustion is woken.
     *
     * @param jobGraph                the job graph to plan execution for
     * @param deploymentPlan          optional deployment plan (null uses default behavior)
     * @param barrierAlignment        if true, InputGates use barrier alignment
     * @param barrierAlignmentTimeout maximum time in ms for barrier alignment before timeout
     * @param bufferPool              the per-job buffer pool (must not be null)
     * @return the execution plan
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment, long barrierAlignmentTimeout,
                                           IBufferPool bufferPool) {
        return build(jobGraph, deploymentPlan, barrierAlignment, barrierAlignmentTimeout, bufferPool,
                false, InputGate.DEFAULT_ALIGNMENT_TIMEOUT_MS);
    }

    /**
     * Stage 43: full build with explicit per-job {@link IBufferPool} AND aligned→
     * unaligned fallback configuration. This is the production entry point threaded
     * from {@code GraphModelCheckpointExecutor} via {@code CheckpointConfig}.
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment, long barrierAlignmentTimeout,
                                           IBufferPool bufferPool,
                                           boolean unalignedCheckpointEnabled, long unalignedThreshold) {
        return build(jobGraph, deploymentPlan, barrierAlignment, barrierAlignmentTimeout, bufferPool,
                unalignedCheckpointEnabled, unalignedThreshold, null);
    }

    /**
     * W-07 (ruling C.2): full form with the execution-context-local side-output
     * registry. {@code null} keeps the remote/checkpoint-only semantics (no
     * side-output fallback scope). The registry is threaded into every created
     * {@code StreamTaskInvokable} — one execution context = one scope.
     */
    public static GraphExecutionPlan build(JobGraph jobGraph, DeploymentPlan deploymentPlan,
                                           boolean barrierAlignment, long barrierAlignmentTimeout,
                                           IBufferPool bufferPool,
                                           boolean unalignedCheckpointEnabled, long unalignedThreshold,
                                           io.nop.stream.core.datastream.SideOutputRegistry sideOutputRegistry) {
        if (bufferPool == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "bufferPool");
        }

        // --- 0. Decompose the JobGraph into regions (Stage 44 successor 2) ---
        RegionDecomposition regionDecomposition = decomposeRegions(jobGraph);

        // --- 1. Build adjacency maps ---
        Map<String, List<JobEdge>> outgoingEdges = new HashMap<>();
        Map<String, List<JobEdge>> incomingEdges = new HashMap<>();
        buildAdjacencyMaps(jobGraph, outgoingEdges, incomingEdges);

        // --- 2. Resolve parallelism for each vertex ---
        Map<String, Integer> parallelismMap = resolveParallelism(jobGraph, deploymentPlan);

        // --- 3. Allocate partition matrix per edge ---
        Map<JobEdge, ResultPartition[][]> edgePartitionMatrix =
                buildPartitionMatrix(jobGraph, parallelismMap, deploymentPlan, bufferPool);

        // --- 4. Legacy single-task structures (for backward compat) ---
        Map<String, JobVertex> executionVertices = new LinkedHashMap<>();
        Map<String, StreamTaskInvokable> invokables = new LinkedHashMap<>();

        // --- 5. New subtask structures ---
        Map<String, List<Subtask>> subtasksMap = new LinkedHashMap<>();

        // --- 6. Build subtasks for each vertex ---
        createSubtasks(jobGraph, parallelismMap, outgoingEdges, incomingEdges,
                edgePartitionMatrix, deploymentPlan, barrierAlignment, barrierAlignmentTimeout,
                unalignedCheckpointEnabled, unalignedThreshold, regionDecomposition,
                executionVertices, invokables, subtasksMap, sideOutputRegistry);

        List<String> sorted = topologicalSort(jobGraph);

        return new GraphExecutionPlan(sorted, executionVertices, invokables, subtasksMap,
                bufferPool, regionDecomposition);
    }

    /**
     * Decomposes the JobGraph into regions (Stage 44 successor 2). Materialization-
     * enabled edges are region cut points; non-materialization edges connect vertices
     * inside the same region. The resulting vertex→regionId map is propagated into
     * every Subtask so the supervision loop can query a failing task's region. A
     * graph with no materialization markers decomposes into a single region (zero
     * regression). An empty graph (zero vertices, a valid edge case for
     * {@code GraphExecutionPlan.build}) produces a {@code null} decomposition —
     * there is nothing to assign regions to.
     */
    private static RegionDecomposition decomposeRegions(JobGraph jobGraph) {
        return jobGraph.getNumberOfVertices() > 0 ? jobGraph.decomposeRegions() : null;
    }

    /**
     * Indexes the job graph's edges by source vertex (outgoing) and target vertex
     * (incoming). Single pass so both maps observe the edge list in one iteration.
     */
    private static void buildAdjacencyMaps(JobGraph jobGraph,
                                           Map<String, List<JobEdge>> outgoingEdges,
                                           Map<String, List<JobEdge>> incomingEdges) {
        for (JobEdge edge : jobGraph.getEdges()) {
            outgoingEdges.computeIfAbsent(edge.getSourceVertex(), k -> new ArrayList<>()).add(edge);
            incomingEdges.computeIfAbsent(edge.getTargetVertex(), k -> new ArrayList<>()).add(edge);
        }
    }

    /**
     * Allocates the {@link ResultPartition} matrix per edge.
     * Key: edge -> [sourceSubtaskIndex][targetSubtaskIndex] = ResultPartition.
     * Each partition is bound to the per-job pool so the cross-partition global
     * aggregate in-flight element count is bounded. Per-partition capacity comes
     * from EdgeConfig.queueCapacity (wired here), defaulting to DEFAULT_CAPACITY.
     *
     * <p>Stage 44 successor 1 (materialization point mechanism, option B): when an
     * edge is explicitly marked materializationEnabled, an independently
     * addressable IMaterializationPoint is attached to every ResultPartition in
     * the matrix so the producer dual-writes (main queue + bypass store) and the
     * consumer can replay. Default-off → zero regression for existing jobs.
     */
    private static Map<JobEdge, ResultPartition[][]> buildPartitionMatrix(
            JobGraph jobGraph, Map<String, Integer> parallelismMap,
            DeploymentPlan deploymentPlan, IBufferPool bufferPool) {
        // WI6 constraint 2: parallel edges into a union vertex are equals()-equal
        // (JobEdge equality is vertex-pair + partition type) but must keep separate
        // matrices — identity keying preserves one matrix per JobEdge instance.
        Map<JobEdge, ResultPartition[][]> edgePartitionMatrix = new java.util.IdentityHashMap<>();
        for (JobEdge edge : jobGraph.getEdges()) {
            int srcP = parallelismMap.getOrDefault(edge.getSourceVertex(), 1);
            int tgtP = parallelismMap.getOrDefault(edge.getTargetVertex(), 1);
            EdgeConfig edgeConfig = EdgeAssembly.resolveEdgeConfig(edge, deploymentPlan);
            int partitionCapacity = resolvePartitionCapacity(edgeConfig);
            boolean materialize = edge.isMaterializationEnabled();
            ResultPartition[][] matrix = new ResultPartition[srcP][tgtP];
            for (int s = 0; s < srcP; s++) {
                for (int t = 0; t < tgtP; t++) {
                    ResultPartition partition = new ResultPartition(partitionCapacity, bufferPool);
                    if (materialize) {
                        String pointId = edge.getSourceVertex() + "->" + edge.getTargetVertex()
                                + "[s=" + s + "][t=" + t + "]";
                        partition.setMaterializationPoint(
                                new InMemoryMaterializationPoint(pointId));
                    }
                    matrix[s][t] = partition;
                }
            }
            edgePartitionMatrix.put(edge, matrix);
        }
        return edgePartitionMatrix;
    }

    /**
     * Builds the subtasks for every vertex of the job graph. Populates
     * {@code subtasksMap} (all subtasks per vertex) and, for backward compat, the
     * legacy single-task structures {@code invokables} / {@code executionVertices}
     * with the first subtask of each vertex.
     */
    private static void createSubtasks(JobGraph jobGraph,
                                       Map<String, Integer> parallelismMap,
                                       Map<String, List<JobEdge>> outgoingEdges,
                                       Map<String, List<JobEdge>> incomingEdges,
                                       Map<JobEdge, ResultPartition[][]> edgePartitionMatrix,
                                       DeploymentPlan deploymentPlan,
                                       boolean barrierAlignment,
                                       long barrierAlignmentTimeout,
                                       boolean unalignedCheckpointEnabled,
                                       long unalignedThreshold,
                                       RegionDecomposition regionDecomposition,
                                       Map<String, JobVertex> executionVertices,
                                       Map<String, StreamTaskInvokable> invokables,
                                       Map<String, List<Subtask>> subtasksMap,
                                       io.nop.stream.core.datastream.SideOutputRegistry sideOutputRegistry) {
        for (Map.Entry<String, JobVertex> entry : jobGraph.getVertices().entrySet()) {
            String vertexId = entry.getKey();
            JobVertex original = entry.getValue();
            int parallelism = parallelismMap.getOrDefault(vertexId, 1);

            // R5-CON-05 deployment gate: a source function that cannot honor
            // parallelism > 1 (no per-subtask sharding) fails fast at plan build
            // instead of duplicating its full dataset once per subtask copy.
            validateDeclaredShardability(original, parallelism, vertexId);

            List<JobEdge> outEdges = outgoingEdges.getOrDefault(vertexId, Collections.emptyList());
            List<JobEdge> inEdges = incomingEdges.getOrDefault(vertexId, Collections.emptyList());

            List<Subtask> vertexSubtasks = new ArrayList<>(parallelism);

            for (int taskIndex = 0; taskIndex < parallelism; taskIndex++) {
                boolean needsCopy = parallelism > 1 || !outEdges.isEmpty() || !inEdges.isEmpty();
                // Task-identity pipeline (plan 368 Phase 4, R5-CON-01): the deployment
                // location flows into per-subtask user functions (2PC sink ledger
                // namespace) and stays stable across region restarts.
                TaskLocation taskLocation = new TaskLocation(
                        jobGraph.getJobName(), "pipeline-0", vertexId, taskIndex);
                OperatorChain chain;
                if (original.hasChainProvider()) {
                    // WI6 IR-driven vertex: the plan holds the Provider — per-subtask
                    // instantiation always goes through setup(SubtaskCtx).
                    chain = original.getChainProvider()
                            .setup(new io.nop.stream.core.assembly.SubtaskCtx(taskLocation));
                } else {
                    chain = needsCopy
                            ? original.getOperatorChains().get(0).toProvider()
                                    .setup(new io.nop.stream.core.assembly.SubtaskCtx(taskLocation))
                            : original.getOperatorChains().get(0);
                }

                RecordWriter<Object> recordWriter = null;
                List<RecordWriter<Object>> fanOutWriters = null;
                // WI8 Phase 2 (plan 2332): per-edge side-output tag ids, index-aligned
                // with the writer lists below (null entries = main edges). Non-null
                // anywhere switches the invokable to tag-aware routing.
                String singleWriterTagId = null;
                List<String> fanOutWriterTagIds = null;

                // Build RecordWriter: for each outgoing edge, collect the partitions
                // that this source subtask writes to (one per target subtask per edge)
                if (!outEdges.isEmpty()) {
                    if (outEdges.size() == 1) {
                        JobEdge edge = outEdges.get(0);
                        recordWriter = EdgeAssembly.createWriterForEdge(edge,
                                edgePartitionMatrix.get(edge), taskIndex, deploymentPlan,
                                GraphExecutionPlan::resolvePartitionPolicy);
                        singleWriterTagId = edge.getOutputTagId();
                    } else {
                        fanOutWriters = new ArrayList<>();
                        fanOutWriterTagIds = new ArrayList<>();
                        for (JobEdge edge : outEdges) {
                            RecordWriter<Object> writer = EdgeAssembly.createWriterForEdge(edge,
                                    edgePartitionMatrix.get(edge), taskIndex, deploymentPlan,
                                    GraphExecutionPlan::resolvePartitionPolicy);
                            if (writer != null) {
                                fanOutWriters.add(writer);
                                fanOutWriterTagIds.add(edge.getOutputTagId());
                            }
                        }
                    }
                }

                // Build InputGate: for each incoming edge, collect the partitions
                // from all source subtasks that feed into this target subtask
                InputGate inputGate = buildInputGate(inEdges, edgePartitionMatrix, taskIndex,
                        deploymentPlan, barrierAlignment, barrierAlignmentTimeout,
                        unalignedCheckpointEnabled, unalignedThreshold);

                StreamTaskInvokable invokable =
                        createInvokable(chain, recordWriter, singleWriterTagId,
                                fanOutWriters, fanOutWriterTagIds, inputGate);
                // W-07 (CRA 8.42 R4-02, ruling C.2): every invokable this LOCAL plan
                // builds carries the executing env's side-output registry (single
                // injection point for all createInvokable construction branches —
                // the setter propagates into the invokable's wired ChainingOutputs).
                invokable.setSideOutputRegistry(sideOutputRegistry);

                // WI8 Phase 2 (plan 2332): a vertex fed from a side-output tag edge
                // registers the tag consumer that feeds its operator chain input —
                // records arriving over the tag channel route through it.
                for (JobEdge edge : inEdges) {
                    if (edge.getOutputTagId() != null) {
                        invokable.registerTagEdgeConsumer(edge.getOutputTagId());
                    }
                }

                // Stage 44 successor 2: propagate the vertex's region ID into the
                // subtask so the full chain JobGraph → GraphExecutionPlan → Subtask
                // → SubtaskTask is observable end-to-end.
                RegionId regionId = regionDecomposition.getRegionId(vertexId);
                Subtask subtask = new Subtask(vertexId, taskIndex, taskLocation, invokable, regionId);
                vertexSubtasks.add(subtask);

                // For backward compat: store the first subtask's invokable in the legacy map
                if (taskIndex == 0) {
                    invokables.put(vertexId, invokable);

                    JobVertex execVertex = original.hasChainProvider()
                            ? JobVertex.fromProvider(original.getId(), original.getName(),
                                    original.getParallelism(), original.getChainProvider(),
                                    original.getShardable(), original.isParallelismLocked())
                            : new JobVertex(
                                    original.getId(), original.getName(), original.getParallelism(),
                                    original.getOperatorChains(), invokable);
                    executionVertices.put(vertexId, execVertex);
                }
            }

            subtasksMap.put(vertexId, vertexSubtasks);
        }
    }

    /**
     * WI5 declarative parallelism gate (graph-ir design §3.5): the ParallelismCheckable
     * probe moved to job-graph generation, which writes the outcome as a shardability
     * DECLARATION on the vertex. This gate reads only the declaration: a vertex declared
     * {@code shardable=false} must run at parallelism 1. {@code null} (no declaration)
     * and {@code TRUE} pass.
     */
    private static void validateDeclaredShardability(JobVertex vertex, int parallelism, String vertexId) {
        if (parallelism <= 1) {
            return;
        }
        if (Boolean.FALSE.equals(vertex.getShardable())) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_DETAIL, "vertex '" + vertexId
                            + "' is declared shardable=false (single-writer endpoint) and cannot run at parallelism "
                            + parallelism + ". Set parallelism=1 or use an endpoint that declares "
                            + "per-subtask sharding (ParallelismCheckable).");
        }
        // E3 R1 Blocker-2 + R2 Fresh-1: the generation-time probe only saw the
        // GENERATION parallelism; the effective parallelism can be raised afterwards
        // (DeploymentPlan/PartitionedPlan override or a rescale). EVERY vertex with a
        // chain is re-probed HERE with the effective parallelism — the
        // ParallelismCheckable contract is consulted exactly where it was under the
        // pre-WI5 gate, regardless of the declaration (a probe-derived TRUE validated
        // at the generation parallelism is NOT authoritative for a raised one;
        // implementations record the LATEST validated parallelism, which the
        // per-subtask instantiation then routes by). Probes are idempotent.
        // Provider-held vertices (WI6): the shardable declaration comes from the
        // assembly (StreamJobBuilder node declarations) — no template instances to probe.
        if (!vertex.hasChainProvider() && vertex.getOperatorChains() != null
                && !vertex.getOperatorChains().isEmpty()) {
            Boolean probed = GraphExecutionPlan
                    .probeShardableDeclaration(vertex.getOperatorChains().get(0), parallelism);
            // E3 R2 Fresh-4: record the probe outcome so the declaration reflects the
            // capability observed at the effective parallelism.
            if (Boolean.TRUE.equals(probed) && vertex.getShardable() == null) {
                vertex.setShardable(Boolean.TRUE);
            }
        }
    }

    /**
     * Builds the InputGate for one target subtask: for each incoming edge, collects
     * the partitions from all source subtasks that feed into this target subtask.
     * Returns {@code null} when the vertex has no incoming edges or no channels —
     * the subtask then runs without a gate.
     *
     * <p>Stage 43: threads aligned→unaligned fallback config into every multi-input
     * InputGate so backpressure triggers unaligned mode.
     */
    private static InputGate buildInputGate(List<JobEdge> inEdges,
                                            Map<JobEdge, ResultPartition[][]> edgePartitionMatrix,
                                            int taskIndex,
                                            DeploymentPlan deploymentPlan,
                                            boolean barrierAlignment,
                                            long barrierAlignmentTimeout,
                                            boolean unalignedCheckpointEnabled,
                                            long unalignedThreshold) {
        if (inEdges.isEmpty()) {
            return null;
        }
        List<InputChannel> channels = new ArrayList<>();
        for (JobEdge edge : inEdges) {
            ResultPartition[][] matrix = edgePartitionMatrix.get(edge);
            if (matrix != null) {
                for (int s = 0; s < matrix.length; s++) {
                    channels.add(new InputChannel(matrix[s][taskIndex]));
                }
            }
        }

        if (channels.isEmpty()) {
            return null;
        }
        // WI6 constraint 1: a multi-input vertex must not silently inherit the first
        // edge's flow-control config. EdgeConfig has no equals, so compare by value
        // (all four fields). Semantics: null means "no config declared" — an
        // undeclared edge defers to a declared one (documented inheritance), but two
        // edges that both DECLARE configs must agree on every field or the plan build
        // fails fast. The common all-default case stays untouched.
        EdgeConfig gateConfig = EdgeAssembly.resolveEdgeConfig(inEdges.get(0), deploymentPlan);
        List<String> mismatches = null;
        for (int i = 1; i < inEdges.size(); i++) {
            EdgeConfig other = EdgeAssembly.resolveEdgeConfig(inEdges.get(i), deploymentPlan);
            if (!sameGateConfig(gateConfig, other)) {
                if (mismatches == null) {
                    mismatches = new ArrayList<>();
                }
                mismatches.add(edgeConfigSummary(inEdges.get(i), other));
            } else if (gateConfig == null && other != null) {
                gateConfig = other;
            }
        }
        if (mismatches != null) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "multi-input vertex has incoming edges with conflicting flow-control configs: ["
                            + edgeConfigSummary(inEdges.get(0), gateConfig) + ", " + String.join(", ", mismatches)
                            + "]. The input gate applies one config to all channels; align the "
                            + "DeploymentPlan edgeConfigs for these edges.");
        }
        return new InputGate(channels, gateConfig, InputGate.alignmentModeFor(barrierAlignment),
                barrierAlignmentTimeout, unalignedCheckpointEnabled, unalignedThreshold);
    }

    /**
     * WI6 constraint 1: value consistency for EdgeConfig (which has no equals).
     * Null means "no config declared" — an undeclared side defers to a declared one;
     * two declared configs must agree on all four fields.
     */
    private static boolean sameGateConfig(EdgeConfig a, EdgeConfig b) {
        if (a == null || b == null) {
            return true;
        }
        return a.getFlowControlPolicy() == b.getFlowControlPolicy()
                && a.getQueueCapacity() == b.getQueueCapacity()
                && a.getReceiveWindow() == b.getReceiveWindow()
                && a.getPacketSize() == b.getPacketSize();
    }

    private static String edgeConfigSummary(JobEdge edge, EdgeConfig config) {
        if (config == null) {
            return edge.getSourceVertex() + "->" + edge.getTargetVertex() + "[config=none]";
        }
        return edge.getSourceVertex() + "->" + edge.getTargetVertex()
                + "[policy=" + config.getFlowControlPolicy()
                + ", queueCapacity=" + config.getQueueCapacity()
                + ", receiveWindow=" + config.getReceiveWindow()
                + ", packetSize=" + config.getPacketSize() + "]";
    }

    /**
     * Selects the StreamTaskInvokable constructor matching the subtask's wiring:
     * fan-out writers take precedence (with or without a gate), then the single
     * writer/gate pair, then the bare chain (self-contained source/sink).
     *
     * <p>WI8 Phase 2 (plan 2332): when any outgoing edge carries a side-output tag id
     * ({@code singleWriterTagId != null} or a non-null entry in
     * {@code fanOutWriterTagIds}), the tag-aware constructor routes tagged emissions to
     * their tag edge and keeps main records off tag edges. Vertices without tag edges
     * keep the legacy constructors (zero regression on the historical HG-01 broadcast
     * semantics).
     */
    private static StreamTaskInvokable createInvokable(OperatorChain chain,
                                                       RecordWriter<Object> recordWriter,
                                                       String singleWriterTagId,
                                                       List<RecordWriter<Object>> fanOutWriters,
                                                       List<String> fanOutWriterTagIds,
                                                       InputGate inputGate) {
        boolean fanOutHasTagEdge = fanOutWriterTagIds != null
                && fanOutWriterTagIds.stream().anyMatch(java.util.Objects::nonNull);
        if (fanOutWriters != null && !fanOutWriters.isEmpty()) {
            if (fanOutHasTagEdge) {
                return new StreamTaskInvokable(chain, fanOutWriters, fanOutWriterTagIds, inputGate);
            }
            if (inputGate != null) {
                return new StreamTaskInvokable(chain, fanOutWriters, inputGate);
            }
            return new StreamTaskInvokable(chain, fanOutWriters);
        }
        if (singleWriterTagId != null && recordWriter != null) {
            return new StreamTaskInvokable(chain, recordWriter, singleWriterTagId, inputGate);
        }
        if (recordWriter != null || inputGate != null) {
            return new StreamTaskInvokable(chain, recordWriter, inputGate);
        }
        return new StreamTaskInvokable(chain);
    }

    /**
     * Resolves parallelism for each vertex. Checks the DeploymentPlan's PartitionedPlan first,
     * then falls back to the JobVertex's parallelism.
     *
     * <p>DELIBERATE DIVERGENCE from the remote builder (RemoteGraphExecutionPlanBuilder,
     * nop-stream-runtime): this local path additionally honors {@code isParallelismLocked()}
     * (forced back to 1), while the remote path ignores the lock. Unifying the two is a
     * behavior change on the remote plan-assembly semantics and is adjudicated separately
     * (plan 2278 Deferred: "GraphExecutionPlan/RemoteBuilder 语义分歧统一") — do NOT
     * "fix" this asymmetry as drive-by cleanup.
     */
    private static Map<String, Integer> resolveParallelism(JobGraph jobGraph,
                                                            DeploymentPlan deploymentPlan) {
        Map<String, Integer> result = new LinkedHashMap<>();
        Map<String, Integer> planParallelism = null;

        if (deploymentPlan != null && deploymentPlan.getPartitionedPlan() != null) {
            planParallelism = new HashMap<>();
            for (Map.Entry<String, PartitionedPlan.VertexPlan> entry :
                    deploymentPlan.getPartitionedPlan().getVertexPlans().entrySet()) {
                planParallelism.put(entry.getKey(), entry.getValue().getParallelism());
            }
        }

        for (Map.Entry<String, JobVertex> entry : jobGraph.getVertices().entrySet()) {
            String vertexId = entry.getKey();
            JobVertex vertex = entry.getValue();
            int parallelism = vertex.getParallelism();
            if (planParallelism != null && planParallelism.containsKey(vertexId)) {
                parallelism = planParallelism.get(vertexId);
            }
            // Honor the parallelism lock: a vertex marked parallelismLocked by
            // forceNonParallel() (e.g. CEP non-keyed entry) is forced to 1 regardless
            // of any DeploymentPlan/PartitionedPlan override.
            if (vertex.isParallelismLocked()) {
                parallelism = 1;
            }
            result.put(vertexId, Math.max(1, parallelism));
        }
        return result;
    }

    /**
     * Resolves the PartitionPolicy for a given JobEdge.
     *
     * <p>Checks the DeploymentPlan's PartitionedPlan edge plans first, then
     * resolves from the edge's partitioner via {@link PartitionPolicyAware}.
     * Falls back to FORWARD only when the partitioner is null. A non-null
     * partitioner that does not implement {@link PartitionPolicyAware} fails
     * fast — class-name substring matching was removed (silent mis-routing
     * bug AR-3).
     *
     * <p>DELIBERATE DIVERGENCE from the remote builder (RemoteGraphExecutionPlanBuilder,
     * nop-stream-runtime): the remote path falls back to HASH for ANY non-null
     * partitioner and never fails fast. Unifying the two is a behavior change on the
     * remote plan-assembly semantics and is adjudicated separately (plan 2278
     * Deferred: "GraphExecutionPlan/RemoteBuilder 语义分歧统一") — do NOT "fix"
     * this asymmetry as drive-by cleanup.
     */
    private static PartitionPolicy resolvePartitionPolicy(JobEdge edge, DeploymentPlan deploymentPlan) {
        if (deploymentPlan != null && deploymentPlan.getPartitionedPlan() != null) {
            for (PartitionedPlan.EdgePlan edgePlan :
                    deploymentPlan.getPartitionedPlan().getEdgePlans()) {
                if (edgePlan.getSourceVertexId().equals(edge.getSourceVertex())
                        && edgePlan.getTargetVertexId().equals(edge.getTargetVertex())) {
                    return edgePlan.getPartitionPolicy();
                }
            }
        }
        if (edge.getPartitioner() == null) {
            return PartitionPolicy.FORWARD;
        }
        if (edge.getPartitioner() instanceof PartitionPolicyAware) {
            return ((PartitionPolicyAware) edge.getPartitioner()).getPartitionPolicy();
        }
        // Fail-fast: do not silently classify by class-name substring matching
        // (removed: silent mis-routing bug AR-3). Partitioner must implement
        // PartitionPolicyAware to declare its policy.
        throw new StreamException(ERR_STREAM_INVALID_STATE)
                .param(ARG_DETAIL,
                        "Partitioner on edge " + edge.getSourceVertex() + "->"
                                + edge.getTargetVertex()
                                + " does not implement PartitionPolicyAware. "
                                + "Partition policy cannot be inferred by class-name matching "
                                + "(removed: silent mis-routing bug AR-3). Have the partitioner "
                                + "implement PartitionPolicyAware#getPartitionPolicy() to declare "
                                + "its policy.");
    }

    /**
     * Resolves the per-partition queue capacity (in element count) from the
     * {@link EdgeConfig}. Falls back to {@link ResultPartition#DEFAULT_CAPACITY} when
     * no {@code EdgeConfig} is available or {@code queueCapacity} is not positive.
     *
     * <p>This is the wiring point for the previously-unconnected
     * {@code EdgeConfig.queueCapacity} declaration.
     */
    private static int resolvePartitionCapacity(EdgeConfig edgeConfig) {
        if (edgeConfig != null && edgeConfig.getQueueCapacity() > 0) {
            return edgeConfig.getQueueCapacity();
        }
        return ResultPartition.DEFAULT_CAPACITY;
    }

    /**
     * Topological sort using Kahn's algorithm. Sources (no incoming edges)
     * come first, sinks (no outgoing edges) come last.
     *
     * <p>DELIBERATE DIVERGENCE from the remote builder (RemoteGraphExecutionPlanBuilder,
     * nop-stream-runtime): this local path fails fast on a cyclic graph
     * (ERR_STREAM_CYCLIC_JOB_GRAPH), while the remote path silently returns a
     * partial ordering for the same input. Unifying the two is a behavior change
     * on the remote plan-assembly semantics and is adjudicated separately
     * (plan 2278 Deferred: "GraphExecutionPlan/RemoteBuilder 语义分歧统一") —
     * do NOT "fix" this asymmetry as drive-by cleanup.
     */
    private static List<String> topologicalSort(JobGraph jobGraph) {
        Map<String, List<String>> adjacency = new HashMap<>();
        Map<String, Integer> inDegree = new HashMap<>();

        for (String vertexId : jobGraph.getVertices().keySet()) {
            adjacency.put(vertexId, new ArrayList<>());
            inDegree.put(vertexId, 0);
        }

        for (JobEdge edge : jobGraph.getEdges()) {
            adjacency.get(edge.getSourceVertex()).add(edge.getTargetVertex());
            inDegree.merge(edge.getTargetVertex(), 1, Integer::sum);
        }

        Queue<String> queue = new LinkedList<>();
        for (Map.Entry<String, Integer> entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.add(entry.getKey());
            }
        }

        List<String> sorted = new ArrayList<>();
        while (!queue.isEmpty()) {
            String vertexId = queue.poll();
            sorted.add(vertexId);
            for (String neighbor : adjacency.get(vertexId)) {
                int newDegree = inDegree.get(neighbor) - 1;
                inDegree.put(neighbor, newDegree);
                if (newDegree == 0) {
                    queue.add(neighbor);
                }
            }
        }

        if (sorted.size() != jobGraph.getVertices().size()) {
            Set<String> allVertexIds = jobGraph.getVertices().keySet();
            Set<String> sortedSet = new HashSet<>(sorted);
            Set<String> missing = new HashSet<>(allVertexIds);
            missing.removeAll(sortedSet);
            throw new StreamException(ERR_STREAM_CYCLIC_JOB_GRAPH)
                    .param(ARG_DETAIL, "Cycle detected involving: " + missing);
        }

        return sorted;
    }

    public List<String> getSortedVertexIds() {
        return sortedVertexIds;
    }

    public Map<String, JobVertex> getExecutionVertices() {
        return executionVertices;
    }

    public Map<String, StreamTaskInvokable> getInvokables() {
        return invokables;
    }

    /**
     * Returns all subtasks indexed by vertexId.
     * Each vertex maps to a list of Subtask instances, one per parallelism unit.
     *
     * @return unmodifiable map of vertexId to list of subtasks
     */
    public Map<String, List<Subtask>> getSubtasks() {
        return Collections.unmodifiableMap(subtasks);
    }

    /**
     * Returns the subtasks for a specific vertex.
     *
     * @param vertexId the vertex ID
     * @return list of subtasks for the vertex, or empty list if vertex not found
     */
    public List<Subtask> getSubtasks(String vertexId) {
        return subtasks.getOrDefault(vertexId, Collections.emptyList());
    }

    /**
     * Returns the per-job buffer pool shared by all local {@code ResultPartition}
     * instances in this plan, or {@code null} for plans built via {@link #create(...)}
     * that intentionally do not use a pool (e.g. distributed runtime with remote
     * partitions).
     *
     * @return the per-job pool, or {@code null}
     */
    public IBufferPool getBufferPool() {
        return bufferPool;
    }

    /**
     * Closes the per-job buffer pool, waking any producer blocked on global exhaustion.
     * Safe to call when the pool is {@code null} (no-op) or already closed (idempotent).
     *
     * <p>Should be invoked when execution ends (normal or exceptional) or when the plan
     * is abandoned on checkpoint recovery so that blocked producers are released and a
     * fresh pool is created for the recovery attempt.
     */
    public void closeBufferPool() {
        if (bufferPool != null) {
            bufferPool.close();
        }
    }

    /**
     * Returns the region decomposition of the source {@link JobGraph} (Stage 44
     * successor plan 2: region identification).
     *
     * <p>For plans built via {@link #build}, this is the full decomposition
     * (every vertex is mapped to a region; materialization-enabled edges are
     * region cut points). For plans built via {@link #create} (runtime builders
     * without a JobGraph), this returns {@code null}.
     *
     * @return the region decomposition, or {@code null} if the plan was not
     *         built from a JobGraph
     * @see io.nop.stream.core.jobgraph.region.RegionDecomposition
     */
    public RegionDecomposition getRegionDecomposition() {
        return regionDecomposition;
    }

    /**
     * Returns the region ID of the specified vertex (Stage 44 successor plan 2).
     *
     * <p>This is a convenience accessor equivalent to
     * {@code getRegionDecomposition().getRegionId(vertexId)} when the
     * decomposition is non-null.
     *
     * @param vertexId the vertex ID to look up
     * @return the region ID, or {@code null} if the plan has no decomposition
     *         or the vertex is unknown
     */
    public RegionId getRegionId(String vertexId) {
        return regionDecomposition != null ? regionDecomposition.getRegionId(vertexId) : null;
    }

    /**
     * Probes the chain's operators for {@code ParallelismCheckable} endpoints (source
     * functions, FLIP-27 split sources, UDF sink functions), runs their deployment
     * validation against the effective parallelism, and returns the resulting
     * shardability declaration: {@code TRUE} when a declared shardable endpoint passed
     * validation, {@code null} when no endpoint declares the contract.
     */
    public static Boolean probeShardableDeclaration(OperatorChain chain, int parallelism) {
        boolean declaredShardable = false;
        for (StreamOperator<?> op : chain.getOperators()) {
            if (op instanceof StreamSourceOperator) {
                SourceFunction<?> sourceFunction = ((StreamSourceOperator<?>) op).getSourceFunction();
                if (sourceFunction instanceof io.nop.stream.core.common.functions.source.ParallelismCheckable) {
                    ((io.nop.stream.core.common.functions.source.ParallelismCheckable) sourceFunction)
                            .validateParallelism(parallelism);
                    declaredShardable = true;
                }
            } else if (op instanceof io.nop.stream.core.operators.SourceReaderOperator) {
                io.nop.stream.core.source.Source<?, ? extends io.nop.stream.core.source.SourceSplit, ?> splitSource =
                        ((io.nop.stream.core.operators.SourceReaderOperator<?>) op).getSource();
                if (splitSource instanceof io.nop.stream.core.common.functions.source.ParallelismCheckable) {
                    ((io.nop.stream.core.common.functions.source.ParallelismCheckable) splitSource)
                            .validateParallelism(parallelism);
                    declaredShardable = true;
                }
            } else if (op instanceof AbstractUdfStreamOperator) {
                // R6 CON-03 (plan 2326): sink-side gate — a sink function that cannot
                // run multi-subtask (e.g. the batch-consumer shared in-memory buffer)
                // rejects PARALLEL deployment here instead of corrupting data at runtime.
                Object udf = ((AbstractUdfStreamOperator<?, ?>) op).getUserFunction();
                if (udf instanceof io.nop.stream.core.common.functions.source.ParallelismCheckable) {
                    ((io.nop.stream.core.common.functions.source.ParallelismCheckable) udf)
                            .validateParallelism(parallelism);
                    declaredShardable = true;
                }
            }
        }
        return declaredShardable ? Boolean.TRUE : null;
    }
}
