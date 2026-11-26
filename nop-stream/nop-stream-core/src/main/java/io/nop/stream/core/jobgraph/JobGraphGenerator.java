/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.jobgraph;

import java.io.Serializable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.nop.api.core.annotations.core.Internal;
import io.nop.commons.partition.IPartitioner;

import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.execution.flow.EdgeConfig;
import io.nop.stream.core.execution.plan.DeploymentPlan;
import io.nop.stream.core.execution.task.StreamTaskInvokable;
import io.nop.stream.core.graph.ForwardPartitioner;
import io.nop.stream.core.graph.StreamEdge;
import io.nop.stream.core.graph.StreamGraph;
import io.nop.stream.core.graph.StreamNode;
import io.nop.stream.core.model.StreamModel;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.operators.AbstractUdfStreamOperator;
import io.nop.stream.core.operators.ChainingStrategy;
import io.nop.stream.core.operators.StreamOperator;
import io.nop.stream.core.operators.StreamOperatorFactory;
import io.nop.stream.core.operators.StreamSourceOperator;
import io.nop.stream.core.exceptions.StreamException;

import io.nop.stream.core.exceptions.NopStreamErrors;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;

/**
 * Generates an optimized JobGraph from a StreamGraph through operator chaining.
 *
 * <p>JobGraphGenerator is responsible for converting the logical streaming topology (StreamGraph)
 * into an optimized execution plan (JobGraph). The key optimization is operator chaining, where
 * multiple operators are fused together to run in a single thread, avoiding serialization and
 * network overhead.
 *
 * <p>The generation process involves three main steps:
 * <ol>
 *   <li><strong>Chain Identification</strong>: Identify groups of operators that can be chained together
 *       based on chaining criteria (same parallelism, forward partitioning, etc.)</li>
 *   <li><strong>Vertex Creation</strong>: Create JobVertex instances for each operator chain, where each
 *       vertex represents a schedulable task containing fused operators</li>
 *   <li><strong>Edge Creation</strong>: Create JobEdge instances to connect vertices, defining how
 *       intermediate results flow between tasks</li>
 * </ol>
 *
 * <p><strong>Chaining Criteria</strong>: Two operators can be chained if:
 * <ul>
 *   <li>They have the same parallelism</li>
 *   <li>The edge between them uses forward partitioning (null partitioner or ForwardPartitioner)</li>
 *   <li>There is a direct edge from the source to the target (no branching in between)</li>
 *   <li>The source node is not a sink and the target node is not a source</li>
 * </ul>
 *
 * <p><strong>ID Mapping</strong>: The generator maps StreamNode Integer IDs to JobVertex String IDs.
 * Each JobVertex ID is generated as "vertex-" + first StreamNode ID in the chain.
 *
 * <p>This class is stateless and can be reused to generate multiple JobGraphs from different StreamGraphs.
 *
 * @see StreamGraph
 * @see JobGraph
 * @see JobVertex
 * @see JobEdge
 * @see OperatorChain
 *
 * <p>Graph Path 编译管线第二阶段：StreamGraph → JobGraph（含算子链化优化）
 */
@Internal
public class JobGraphGenerator implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Fallback JobGraph name when the caller did not provide one. Only reachable on
     * internal rebuild paths whose JobGraph name is not used for storage identity
     * (the storage jobId comes from the PartitionedPlan in those paths).
     */
    static final String DEFAULT_JOB_NAME = "unnamed-stream-job";

    /**
     * Generates an optimized JobGraph from the given StreamGraph.
     *
     * <p>This method performs the complete conversion process:
     * <ol>
     *   <li>Identifies operator chains in the StreamGraph</li>
     *   <li>Creates JobVertex for each chain</li>
     *   <li>Creates JobEdge to connect vertices</li>
     * </ol>
     *
     * @param streamGraph the StreamGraph to convert (must not be null)
     * @return the optimized JobGraph ready for execution
     * @throws IllegalArgumentException if streamGraph is null
     */
    public JobGraph generate(StreamGraph streamGraph) {
        return generate(streamGraph, null, null);
    }

    public JobGraph generate(StreamGraph streamGraph, DeploymentPlan deploymentPlan) {
        return generate(streamGraph, null, deploymentPlan);
    }

    /**
     * Generates an optimized JobGraph from the given StreamGraph with an explicit job name
     * and an optional DeploymentPlan.
     *
     * <p>AR-1 (P0): the job name is the job's storage identity — it flows
     * JobGraph → PartitionedPlan jobId → checkpoint storage namespace. Callers that know
     * the user-facing job name ({@code env.execute(jobName)}) MUST pass it here so two
     * different jobs get two different storage namespaces; the previous constant name made
     * every job in the same base directory silently share one checkpoint namespace.
     *
     * @param streamGraph    the StreamGraph to convert (must not be null)
     * @param jobName        the user-facing job name (nullable; falls back to a fixed default)
     * @param deploymentPlan optional deployment plan containing edge configurations (nullable)
     * @return the optimized JobGraph ready for execution
     * @throws IllegalArgumentException if streamGraph is null
     */
    public JobGraph generate(StreamGraph streamGraph, String jobName, DeploymentPlan deploymentPlan) {
        if (streamGraph == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "streamGraph");
        }

        String effectiveJobName = (jobName != null && !jobName.isBlank()) ? jobName : DEFAULT_JOB_NAME;
        JobGraph jobGraph = new JobGraph(effectiveJobName);

        // Step 1: Identify chains of operators that can be fused
        List<List<StreamNode>> chains = identifyChains(streamGraph);

        // Build node-to-vertex map while chains are still in scope
        Map<Integer, String> nodeToVertexMap = new HashMap<>();

        // Step 2: Create JobVertex for each chain
        for (List<StreamNode> chain : chains) {
            if (hasNonVirtualOperator(chain)) {
                JobVertex vertex = createJobVertex(chain, streamGraph);
                jobGraph.addVertex(vertex);
                for (StreamNode node : chain) {
                    nodeToVertexMap.put(node.getId(), vertex.getId());
                }
            } else {
                for (StreamNode node : chain) {
                    String upstreamVertex = findUpstreamVertex(node.getId(), streamGraph, nodeToVertexMap);
                    if (upstreamVertex != null) {
                        nodeToVertexMap.put(node.getId(), upstreamVertex);
                    }
                }
            }
        }

        // Step 3: Create JobEdges to connect vertices
        createJobEdges(streamGraph, jobGraph, nodeToVertexMap, deploymentPlan);

        StreamModel streamModel = streamGraph.getStreamModel();
        if (streamModel != null) {
            jobGraph.setStreamModel(streamModel);
        }

        return jobGraph;
    }

    /**
     * Identifies groups of operators that can be chained together.
     *
     * <p>This method traverses the StreamGraph and groups operators into chains based on
     * the chaining criteria. Each chain represents a sequence of operators that can be
     * executed in a single thread without serialization overhead.
     *
     * <p><strong>Algorithm</strong>:
     * <ol>
     *   <li>Start from source nodes in the graph</li>
     *   <li>For each node, check if it can be chained with its downstream nodes</li>
     *   <li>If chainable, add to the current chain; otherwise, start a new chain</li>
     *   <li>Continue until all nodes are processed</li>
     * </ol>
     *
     * @param streamGraph the StreamGraph to analyze
     * @return list of operator chains, where each chain is a list of StreamNodes
     */
    private List<List<StreamNode>> identifyChains(StreamGraph streamGraph) {
        List<List<StreamNode>> chains = new ArrayList<>();
        Set<Integer> processedNodes = new HashSet<>();

        // Start from source nodes
        for (Integer sourceId : streamGraph.getSourceIDs()) {
            StreamNode sourceNode = streamGraph.getStreamNode(sourceId);
            if (sourceNode != null && !processedNodes.contains(sourceId)) {
                List<StreamNode> chain = new ArrayList<>();
                buildChain(sourceNode, chain, processedNodes, streamGraph);
                if (!chain.isEmpty()) {
                    chains.add(chain);
                }
            }
        }

        // Process any remaining nodes not reachable from sources. The iteration
        // must be in TOPOLOGICAL order: a virtual (partition) node must be seen
        // BEFORE its downstream operators so it becomes the head of its own chain
        // (chaining into the downstream real operators). With hash-map iteration
        // order the downstream operator could be chained first, leaving the
        // virtual node as a standalone all-virtual chain whose vertex resolution
        // then depends on whether its upstream real operator was already mapped —
        // an order-dependent chain-mapping gap (S-10 unmapped-edge failure), and
        // when it happened to resolve upstream the cross-vertex JobEdge silently
        // lost the partitioner carried by the edge INTO the virtual node.
        for (Integer nodeId : topologicalOrder(streamGraph)) {
            if (!streamGraph.getStreamNodes().containsKey(nodeId)) {
                continue;
            }
            if (!processedNodes.contains(nodeId)) {
                StreamNode node = streamGraph.getStreamNode(nodeId);
                List<StreamNode> chain = new ArrayList<>();
                buildChain(node, chain, processedNodes, streamGraph);
                if (!chain.isEmpty()) {
                    chains.add(chain);
                }
            }
        }

        return chains;
    }

    /**
     * Kahn topological order over the StreamGraph edges. Nodes without incoming
     * edges come first; ties break by node id so the order is deterministic.
     * Cycles (which the DSL builder already rejects upstream) fall back to the
     * remaining arbitrary order instead of failing here.
     */
    private List<Integer> topologicalOrder(StreamGraph streamGraph) {
        List<Integer> order = new ArrayList<>(streamGraph.getStreamNodes().keySet());
        Map<Integer, Integer> inDegree = new HashMap<>();
        for (Integer nodeId : order) {
            inDegree.put(nodeId, 0);
        }
        for (List<StreamEdge> edges : streamGraph.getAllStreamEdges().values()) {
            for (StreamEdge edge : edges) {
                inDegree.merge(edge.getTargetId(), 1, Integer::sum);
            }
        }
        Deque<Integer> ready = new ArrayDeque<>();
        for (Integer nodeId : order) {
            if (inDegree.get(nodeId) == 0) {
                ready.add(nodeId);
            }
        }
        List<Integer> sorted = new ArrayList<>(order.size());
        while (!ready.isEmpty()) {
            Integer nodeId = ready.poll();
            sorted.add(nodeId);
            for (StreamEdge edge : streamGraph.getStreamEdges(nodeId)) {
                Integer remaining = inDegree.merge(edge.getTargetId(), -1, Integer::sum);
                if (remaining == 0) {
                    ready.add(edge.getTargetId());
                }
            }
        }
        if (sorted.size() != order.size()) {
            // cyclic residue: append the unprocessed nodes (buildChain tolerates it)
            Set<Integer> processed = new HashSet<>(sorted);
            for (Integer nodeId : order) {
                if (!processed.contains(nodeId)) {
                    sorted.add(nodeId);
                }
            }
        }
        return sorted;
    }

    /**
     * Recursively builds a chain of operators starting from the given node.
     *
     * <p>This method performs depth-first traversal to build chains, following edges
     * and adding nodes to the chain as long as they meet the chaining criteria.
     *
     * @param currentNode the current node being processed
     * @param chain the chain being built
     * @param processedNodes set of already processed node IDs
     * @param streamGraph the StreamGraph being analyzed
     */
    private void buildChain(StreamNode currentNode, List<StreamNode> chain,
                           Set<Integer> processedNodes, StreamGraph streamGraph) {
        if (currentNode == null || processedNodes.contains(currentNode.getId())) {
            return;
        }

        // Add current node to chain and mark as processed
        chain.add(currentNode);
        processedNodes.add(currentNode.getId());

        // Get outgoing edges from this node
        List<StreamEdge> outgoingEdges = streamGraph.getStreamEdges(currentNode.getId());

        // Only continue chain if there's exactly one outgoing edge (no branching)
        if (outgoingEdges.size() == 1) {
            StreamEdge edge = outgoingEdges.get(0);
            StreamNode nextNode = streamGraph.getStreamNode(edge.getTargetId());

            // Check if the next node can be chained with the current node
            if (nextNode != null && !processedNodes.contains(nextNode.getId()) &&
                canChain(currentNode, nextNode, edge, streamGraph)) {
                buildChain(nextNode, chain, processedNodes, streamGraph);
            }
        }
    }

    /**
     * Determines if two stream nodes can be chained together.
     *
     * <p>Two nodes can be chained if they meet all the following criteria:
     * <ul>
     *   <li><strong>Same parallelism</strong>: Both nodes must have the same parallelism setting</li>
     *   <li><strong>Forward partitioning</strong>: The edge between them must use forward partitioning
     *       (null partitioner or ForwardPartitioner)</li>
     *   <li><strong>Not source/sink boundary</strong>: The source should not be a sink, and the target
     *       should not be a source (sources and sinks act as chain boundaries)</li>
     *   <li><strong>Single edge</strong>: The source node should have only one outgoing edge and the
     *       target node should have only one incoming edge (no branching)</li>
     * </ul>
     *
     * <p><strong>Note</strong>: This implementation uses null partitioner check for forward partitioning,
     * as that's the convention in the current implementation. A ForwardPartitioner class can be added
     * later if needed.
     *
     * @param node1 the source node (upstream)
     * @param node2 the target node (downstream)
     * @param edge the edge connecting node1 to node2
     * @param streamGraph the StreamGraph containing these nodes
     * @return true if the nodes can be chained, false otherwise
     */
    private boolean canChain(StreamNode node1, StreamNode node2, StreamEdge edge, StreamGraph streamGraph) {
        // 0. WI8 Phase 2 (plan 2332): a side-output tag edge is never chained — its
        // target consumes the tag channel through the cross-task side-output routing
        // (JobEdge outputTagId → registered side-output consumer), and chaining would
        // bypass that routing and double-deliver records into the target operator.
        if (edge.getOutputTag() != null) {
            return false;
        }

        // 1. Check parallelism - both nodes must have the same parallelism
        if (node1.getParallelism() != node2.getParallelism()) {
            return false;
        }

        // 2. Check partitioning strategy - must be forward partitioning
        // Forward partitioning means partitioner is null or ForwardPartitioner
        if (edge.getPartitioner() != null && !(edge.getPartitioner() instanceof ForwardPartitioner)) {
            // Non-forward partitioner means data is redistributed, cannot chain
            return false;
        }

        // 3. Check if node1 is a sink - sinks are chain boundaries
        if (streamGraph.getSinkIDs().contains(node1.getId())) {
            return false;
        }

        // 4. Check if node2 is a source - sources are chain boundaries
        if (streamGraph.getSourceIDs().contains(node2.getId())) {
            return false;
        }

        // 5. Check if node1 has multiple outgoing edges (branching)
        List<StreamEdge> node1Outgoing = streamGraph.getStreamEdges(node1.getId());
        if (node1Outgoing.size() > 1) {
            return false;
        }

        // 6. Check if node2 has multiple incoming edges (merging)
        int node2IncomingCount = countIncomingEdges(node2.getId(), streamGraph);
        if (node2IncomingCount > 1) {
            return false;
        }

        // 7. Check if node2's operator factory declares itself non-chainable
        StreamOperatorFactory<?> factory = node2.getOperatorFactory();
        if (factory != null && !factory.isChainable()) {
            return false;
        }

        // 8. Check ChainingStrategy: if node1 has NEVER, or node2 has NEVER/HEAD, can't chain
        ChainingStrategy strategy1 = node1.getChainingStrategy();
        ChainingStrategy strategy2 = node2.getChainingStrategy();
        if (strategy1 == ChainingStrategy.NEVER
                || strategy2 == ChainingStrategy.NEVER
                || strategy2 == ChainingStrategy.HEAD) {
            return false;
        }

        // All criteria met, can chain
        return true;
    }

    /**
     * Counts the number of incoming edges for a node.
     *
     * @param nodeId the ID of the node
     * @param streamGraph the StreamGraph to analyze
     * @return the number of incoming edges
     */
    private int countIncomingEdges(int nodeId, StreamGraph streamGraph) {
        int count = 0;
        for (List<StreamEdge> edges : streamGraph.getAllStreamEdges().values()) {
            for (StreamEdge edge : edges) {
                if (edge.getTargetId() == nodeId) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Creates a JobVertex from a chain of StreamNodes.
     *
     * <p>This method creates an optimized JobVertex that encapsulates the entire chain of operators.
     * The JobVertex contains:
     * <ul>
     *   <li>A unique String ID (based on the first node's ID in the chain)</li>
     *   <li>A descriptive name (concatenation of operator names)</li>
     *   <li>The parallelism from the nodes (all nodes in chain have same parallelism)</li>
     *   <li>An OperatorChain containing all operators to execute</li>
     *   <li>An Invokable for execution</li>
     * </ul>
     *
     * @param chain the list of StreamNodes to combine into a JobVertex
     * @param streamGraph the StreamGraph containing these nodes
     * @return a new JobVertex representing the chained operators
     * @throws IllegalArgumentException if chain is null or empty
     */
    private JobVertex createJobVertex(List<StreamNode> chain, StreamGraph streamGraph) {
        if (chain == null || chain.isEmpty()) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "chain");
        }

        StreamNode firstNode = chain.get(0);
        String vertexId = "vertex-" + firstNode.getId();

        StringBuilder nameBuilder = new StringBuilder();
        for (int i = 0; i < chain.size(); i++) {
            if (i > 0) {
                nameBuilder.append(" -> ");
            }
            nameBuilder.append(chain.get(i).getName());
        }
        String vertexName = nameBuilder.toString();

        int parallelism = firstNode.getParallelism();

        List<StreamOperator<?>> operators = new ArrayList<>();
        List<KeySelector<?, ?>> keySelectors = new ArrayList<>();
        for (StreamNode node : chain) {
            StreamOperator<?> operator = createOperatorFromFactory(node);
            if (operator != null) {
                operators.add(operator);
                keySelectors.add(node.getKeySelector());
            }
        }

        OperatorChain operatorChain = new OperatorChain(operators, keySelectors);
        List<OperatorChain> operatorChains = new ArrayList<>();
        operatorChains.add(operatorChain);

        Invokable<?> invokable = createInvokable(operatorChain);

        // Propagate the parallelism lock from the chain's StreamNodes (originating
        // from Transformation.lockParallelismToOne() via forceNonParallel()). Any
        // node in the chain carrying the lock forces the whole vertex to parallel-1.
        boolean parallelismLocked = false;
        for (StreamNode node : chain) {
            if (node.isParallelismLocked()) {
                parallelismLocked = true;
                break;
            }
        }

        JobVertex vertex = new JobVertex(vertexId, vertexName, parallelism, operatorChains,
                invokable, parallelismLocked);

        // WI5 (graph-ir design §3.5): the ParallelismCheckable deployment gate moves to
        // job-graph generation and its outcome is WRITTEN AS A DECLARATION
        // ({@code shardable}) on the vertex. The plan builders no longer probe operator
        // instances — they only validate the declaration. Probe semantics (the three
        // branches of the former plan-build gate, unchanged):
        //  (1) legacy SourceFunction source; (2) FLIP-27 split source; (3) UDF sink gate.
        // A ParallelismCheckable endpoint validates the effective parallelism here (typed
        // failure propagates at generation time instead of plan build) and the vertex is
        // declared shardable; UDFs without the interface carry no declaration (null).
        // Parity with the former plan-build gate: the probe (and its typed rejection)
        // runs only for effective parallelism > 1 — parallelism-1 vertices carry no
        // declaration and need none.
        vertex.setShardable(parallelism > 1 ? probeShardableDeclaration(operatorChain, parallelism) : null);
        return vertex;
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

    /**
     * Creates a StreamOperator from the node's factory.
     *
     * <p>This helper method handles the generic type wildcard capture issue when calling
     * createStreamOperator with wildcard types. The type safety is guaranteed by the fact that
     * the factory and output type both come from the same StreamNode.
     *
     * @param node the StreamNode containing the factory and output type
     * @return the created operator, or null if factory is null or creation fails
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private StreamOperator<?> createOperatorFromFactory(StreamNode node) {
        StreamOperatorFactory<?> factory = node.getOperatorFactory();
        if (factory == null) {
            return null;
        }

        if (factory instanceof io.nop.stream.core.operators.SimpleStreamOperatorFactory) {
            return ((io.nop.stream.core.operators.SimpleStreamOperatorFactory<?>) factory).getRawOperator();
        }

        return createOperatorTyped((StreamOperatorFactory) factory,
                (io.nop.stream.core.common.typeinfo.TypeInformation) node.getOutputType());
    }

    private <T> StreamOperator<T> createOperatorTyped(
            StreamOperatorFactory<T> factory,
            io.nop.stream.core.common.typeinfo.TypeInformation<T> outputType) {
        return factory.createStreamOperator(outputType);
    }

    /**
     * W-07 (CRA 8.42 R4-02, ruling C.2): the execution-context-local side-output
     * registry the owning env hands to this generator; injected into every vertex
     * invokable created here so the legacy vertex-invokable path stays in the same
     * execution scope as its pipeline. Null (unset generator) keeps the
     * remote/no-scope semantics (read misses answer the NO_CONSUMER fail-fast).
     */
    private io.nop.stream.core.datastream.SideOutputRegistry sideOutputRegistry;

    public void setSideOutputRegistry(io.nop.stream.core.datastream.SideOutputRegistry sideOutputRegistry) {
        this.sideOutputRegistry = sideOutputRegistry;
    }

    /**
     * Creates an Invokable for the given operator chain.
     *
     * <p>This is a placeholder implementation. The full implementation would create an invokable
     * that executes the operator chain with proper lifecycle management, checkpointing, etc.
     *
     * @param operatorChain the operator chain to execute
     * @return an Invokable instance
     */
    private Invokable<?> createInvokable(final OperatorChain operatorChain) {
        StreamTaskInvokable invokable = new StreamTaskInvokable(operatorChain);
        // W-07 (ruling C.2): the vertex invokable joins the owning env's execution
        // scope (set by StreamExecutionEnvironment at generator construction).
        invokable.setSideOutputRegistry(sideOutputRegistry);
        return invokable;
    }

    /**
     * Creates JobEdges to connect JobVertices in the JobGraph.
     *
     * <p>This method traverses the StreamGraph edges and creates corresponding JobEdges
     * in the JobGraph. For each StreamEdge that connects two nodes that are NOT in the
     * same chain, a JobEdge is created to connect their respective JobVertices.
     *
     * <p><strong>Edge Creation Logic</strong>:
     * <ol>
     *   <li>For each StreamEdge, find the JobVertex containing the source node</li>
     *   <li>Find the JobVertex containing the target node</li>
     *   <li>If they are different vertices (not in same chain), create a JobEdge</li>
     *   <li>Determine the partition type based on the edge's partitioner</li>
     * </ol>
     *
     * <p><strong>Partition Type Selection</strong>:
     * <ul>
     *   <li>Null partitioner (forward) -> PIPELINED</li>
     *   <li>Non-null partitioner -> PIPELINED_BOUNDED (for backpressure support)</li>
     * </ul>
     *
     * @param streamGraph the source StreamGraph
     * @param jobGraph the target JobGraph to add edges to
     * @param nodeToVertexMap pre-built mapping from StreamNode ID to JobVertex ID
     */
    private void createJobEdges(StreamGraph streamGraph, JobGraph jobGraph,
                                Map<Integer, String> nodeToVertexMap,
                                DeploymentPlan deploymentPlan) {

        // WI6: union targets keep one JobEdge per declared StreamEdge; every other
        // target dedupes per vertex pair (chain fan-in must not double-write).
        Set<String> createdEdges = new HashSet<>();
        // S-10 (2026-09-01 core audit): an edge endpoint that no chain mapped to a
        // vertex must never be dropped silently — that would be an invisible
        // topology change (missing dataflow edge). Collect and fail fast instead.
        List<String> unmappedEdges = new ArrayList<>();

        // Iterate through all StreamEdges
        for (Map.Entry<Integer, List<StreamEdge>> entry : streamGraph.getAllStreamEdges().entrySet()) {
            for (StreamEdge streamEdge : entry.getValue()) {
                int sourceNodeId = streamEdge.getSourceId();
                int targetNodeId = streamEdge.getTargetId();

                String sourceVertexId = nodeToVertexMap.get(sourceNodeId);
                String targetVertexId = nodeToVertexMap.get(targetNodeId);

                if (sourceVertexId == null || targetVertexId == null) {
                    unmappedEdges.add(sourceNodeId + "->" + targetNodeId);
                    continue;
                }

                // Only create edge if vertices are different (not in same chain)
                if (sourceVertexId != null && targetVertexId != null &&
                    !sourceVertexId.equals(targetVertexId)) {

                    String edgeKey = sourceVertexId + "->" + targetVertexId;
                    // WI6 constraint 2: a union vertex consumes one input channel per
                    // declared StreamEdge, so parallel edges into it (self-union: one
                    // upstream feeding the union twice) must each become a JobEdge —
                    // the historical per-vertex-pair dedup silently halved the merge.
                    // Non-union targets keep the dedup: duplicates there arise from
                    // chain fan-in (two chained upstream nodes feeding one target),
                    // where per-edge JobEdges would double-write every element.
                    boolean unionTarget = streamGraph.isUnionNode(targetNodeId);
                    if (unionTarget || createdEdges.add(edgeKey(streamEdge, edgeKey))) {
                        boolean tagEdge = streamEdge.getOutputTag() != null;
                        // WI8 Phase 2 (plan 2332): a tag edge follows the producer's
                        // partitioning — it never carries a custom partitioner and its
                        // partition type stays PIPELINED (forward).
                        ResultPartitionType partitionType = tagEdge
                                ? ResultPartitionType.PIPELINED
                                : determinePartitionType(streamEdge);
                        IPartitioner<?> partitioner = tagEdge
                                ? null
                                : resolveJobEdgePartitioner(streamEdge, streamGraph);

                        JobEdge jobEdge = new JobEdge(sourceVertexId, targetVertexId, partitionType, partitioner);
                        if (tagEdge) {
                            jobEdge.setOutputTagId(streamEdge.getOutputTag().getId());
                        }

                        // Set EdgeConfig from DeploymentPlan if available. The plan's
                        // edgeConfigs map is keyed by the vertex pair form; parallel edges
                        // into a union share that key and therefore the same declared config.
                        if (deploymentPlan != null) {
                            EdgeConfig config = deploymentPlan.getEdgeConfigs().get(edgeKey);
                            if (config != null) {
                                jobEdge.setEdgeConfig(config);
                            }
                        }

                        jobGraph.addEdge(jobEdge);
                    }
                }
            }
        }

        if (!unmappedEdges.isEmpty()) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL,
                    "JobGraph generation found stream edges whose endpoints were not mapped to any job vertex: "
                            + String.join(", ", unmappedEdges)
                            + ". This indicates a chain-mapping gap; silently dropping these edges would"
                            + " change the execution topology. All-virtual lineages must be rooted in a"
                            + " non-virtual operator chain.");
        }
    }

    /**
     * Checks whether the given operator chain contains at least one operator
     * that is actually backed by a non-virtual factory (i.e. a concrete
     * {@code StreamOperator} can be created from the node). Returns {@code false}
     * when every node in the chain resolves to {@code null} via
     * {@link #createOperatorFromFactory(StreamNode)}.
     *
     * @param chain the candidate operator chain to inspect
     * @return {@code true} if at least one node in the chain produces a
     *         non-virtual operator
     */
    private boolean hasNonVirtualOperator(List<StreamNode> chain) {
        for (StreamNode node : chain) {
            if (createOperatorFromFactory(node) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolves the partitioner for a cross-vertex JobEdge.
     *
     * <p>The stream edge's own partitioner is used when present. When the edge's
     * source node is a virtual partition node (a {@code keyBy}/partition
     * transformation mapped into the upstream vertex), the partitioner carried by
     * the edge INTO the virtual node must propagate to the vertex-boundary edge —
     * otherwise the key hash partitioning silently degrades to forward
     * (correct at parallelism 1, wrong at parallelism &gt; 1).
     */
    private IPartitioner<?> resolveJobEdgePartitioner(StreamEdge streamEdge, StreamGraph streamGraph) {
        IPartitioner<?> partitioner = streamEdge.getPartitioner();
        if (partitioner != null) {
            return partitioner;
        }
        StreamNode sourceNode = streamGraph.getStreamNode(streamEdge.getSourceId());
        if (sourceNode == null || createOperatorFromFactory(sourceNode) != null) {
            // not a virtual node: nothing to propagate
            return null;
        }
        for (List<StreamEdge> edges : streamGraph.getAllStreamEdges().values()) {
            for (StreamEdge incoming : edges) {
                if (incoming.getTargetId() == streamEdge.getSourceId()
                        && incoming.getPartitioner() != null) {
                    return incoming.getPartitioner();
                }
            }
        }
        return null;
    }

    private String findUpstreamVertex(int nodeId, StreamGraph streamGraph, Map<Integer, String> nodeToVertexMap) {
        return findUpstreamVertex(nodeId, streamGraph, nodeToVertexMap, new HashSet<>());
    }

    /**
     * Recursive variant: a virtual node's direct upstream may itself be an
     * unmapped virtual node (multi-level virtual lineage). Walks upstream until
     * a mapped node is found; the visited set guards against cycles.
     */
    private String findUpstreamVertex(int nodeId, StreamGraph streamGraph,
                                      Map<Integer, String> nodeToVertexMap, Set<Integer> visited) {
        if (!visited.add(nodeId)) {
            return null;
        }
        for (List<StreamEdge> edges : streamGraph.getAllStreamEdges().values()) {
            for (StreamEdge edge : edges) {
                if (edge.getTargetId() == nodeId) {
                    String vertex = nodeToVertexMap.get(edge.getSourceId());
                    if (vertex != null) {
                        return vertex;
                    }
                    String upstream = findUpstreamVertex(edge.getSourceId(), streamGraph,
                            nodeToVertexMap, visited);
                    if (upstream != null) {
                        return upstream;
                    }
                }
            }
        }
        return null;
    }

    /**
     * WI8 Phase 2 (plan 2332): dedup key for a cross-vertex JobEdge. A tag edge and a
     * main edge between the same vertex pair are distinct dataflows (the tag pair is a
     * different channel), so the tag id participates in the key — without it a main
     * edge would suppress the tag edge (or vice versa) in the per-pair dedup.
     */
    private static String edgeKey(StreamEdge streamEdge, String pairKey) {
        if (streamEdge.getOutputTag() == null) {
            return pairKey;
        }
        return pairKey + "|tag=" + streamEdge.getOutputTag().getId();
    }

    /**
     * Determines the ResultPartitionType based on the StreamEdge's partitioner.
     *
     * <p>The partition type affects how intermediate results are produced and consumed:
     * <ul>
     *   <li><strong>PIPELINED</strong>: For forward partitioning (null partitioner), enables
     *       streaming execution with low latency</li>
     *   <li><strong>PIPELINED_BOUNDED</strong>: For non-forward partitioning, enables
     *       pipelined execution with backpressure support</li>
     * </ul>
     *
     * @param streamEdge the StreamEdge to analyze
     * @return the appropriate ResultPartitionType
     */
    private ResultPartitionType determinePartitionType(StreamEdge streamEdge) {
        if (streamEdge.getPartitioner() == null) {
            // Forward partitioning - use PIPELINED for low latency
            return ResultPartitionType.PIPELINED;
        } else {
            // Non-forward partitioning - use PIPELINED_BOUNDED for backpressure
            return ResultPartitionType.PIPELINED_BOUNDED;
        }
    }
}
