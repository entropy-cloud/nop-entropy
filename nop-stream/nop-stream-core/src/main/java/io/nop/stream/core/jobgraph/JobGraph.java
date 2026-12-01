/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.jobgraph;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.jobgraph.region.RegionDecomposition;
import io.nop.stream.core.jobgraph.region.RegionDecomposer;
import io.nop.stream.core.model.StreamModel;

import io.nop.stream.core.exceptions.NopStreamErrors;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;

/**
 * Represents the execution plan as a Directed Acyclic Graph (DAG).
 * This is the core data structure that captures the execution topology of a
 * streaming job, optimized from StreamGraph for actual execution.
 *
 * <p>The JobGraph maintains two main collections:
 * <ul>
 *   <li>Job vertices: Represent executable tasks (operators, sources, sinks)</li>
 *   <li>Job edges: Represent data exchange between tasks</li>
 * </ul>
 *
 * <p>JobGraph is the final representation before job execution. It is created
 * by optimizing and translating a StreamGraph into an executable form. Each
 * JobVertex represents a task that can be scheduled and executed, while
 * JobEdge represents the data flow and partitioning strategy between tasks.
 *
 * <p>This class is inspired by Apache Flink's JobGraph design but simplified
 * for nop-stream's requirements. It serves as the bridge between the logical
 * execution plan (StreamGraph) and the physical execution layer.
 *
 * <p>Key differences from StreamGraph:
 * <ul>
 *   <li>Vertices are identified by String IDs instead of Integer IDs</li>
 *   <li>Represents optimized execution plan, not logical topology</li>
 *   <li>Each vertex corresponds to a schedulable task</li>
 *   <li>Edges contain execution-time partitioning and deployment info</li>
 * </ul>
 *
 * @see JobVertex
 * @see JobEdge
 */
public class JobGraph implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * The name of this streaming job.
     */
    private final String jobName;

    /**
     * Map of all job vertices in the graph, keyed by vertex ID.
     * Each vertex represents an executable task in the job.
     */
    private final Map<String, JobVertex> vertices;

    /**
     * List of all job edges in the graph.
     * Each edge represents data flow between two vertices.
     */
    private final List<JobEdge> edges;

    private StreamModel streamModel;

    /**
     * Creates a new empty JobGraph with the specified name.
     *
     * @param jobName the name of the streaming job
     * @throws IllegalArgumentException if jobName is null
     */
    /**
     * IR 指纹（graph-ir WI6）：IR 编译路径产出的 JobGraph 携带其源 IR 的指纹，
     * checkpoint 路径据此注入 {@code CheckpointCoordinator.setGraphIRFingerprint}；
     * legacy 路径为 null（RestoreGates 双读兼容：manifest 无 IR 指纹则 IR 门跳过）。
     */
    private transient io.nop.stream.core.model.graph.GraphIRFingerprint graphIRFingerprint;

    /**
     * WI6 S-E2: whether the compiled graph declares a TwoPhaseCommitSinkFunction
     * sink (IR-face knowledge — provider-held vertices have no template chains for
     * the runtime scan). Set by IrJobGraphCompiler.
     */
    private boolean twoPhaseSink;

    public boolean isTwoPhaseSink() {
        return twoPhaseSink;
    }

    public void setTwoPhaseSink(boolean twoPhaseSink) {
        this.twoPhaseSink = twoPhaseSink;
    }

    public io.nop.stream.core.model.graph.GraphIRFingerprint getGraphIRFingerprint() {
        return graphIRFingerprint;
    }

    public void setGraphIRFingerprint(io.nop.stream.core.model.graph.GraphIRFingerprint fingerprint) {
        this.graphIRFingerprint = fingerprint;
    }

    /**
     * 源 GraphIR（graph-ir WI6）：IR 编译路径产出的 JobGraph 携带其源 IR，
     * checkpoint 面（CheckpointPlanBuilder）据此消费 participant/commit/state
     * 声明语义并与 live 发现做双向 fail-closed 校验——声明是唯一语义真相，
     * live 发现仅作校验。legacy 路径为 null（回退 live 发现）。transient：
     * IR 为纯声明面，跨 JVM 部署按 JobVertex/边声明重建即可。
     */
    private transient io.nop.stream.core.model.graph.GraphIR graphIR;

    public io.nop.stream.core.model.graph.GraphIR getGraphIR() {
        return graphIR;
    }

    public void setGraphIR(io.nop.stream.core.model.graph.GraphIR graphIR) {
        this.graphIR = graphIR;
    }

    public JobGraph(String jobName) {
        if (jobName == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "jobName");
        }
        this.jobName = jobName;
        this.vertices = new HashMap<>();
        this.edges = new ArrayList<>();
    }

    /**
     * Gets the name of this streaming job.
     *
     * @return the job name
     */
    public String getJobName() {
        return jobName;
    }

    /**
     * Adds a job vertex to the graph.
     *
     * @param vertex the job vertex to add
     * @throws IllegalArgumentException if vertex is null or a vertex with the same ID already exists
     */
    public void addVertex(JobVertex vertex) {
        if (vertex == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "vertex");
        }

        String vertexId = vertex.getId();
        if (vertices.containsKey(vertexId)) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "JobVertex with ID " + vertexId + " already exists in the graph");
        }

        vertices.put(vertexId, vertex);
    }

    /**
     * Adds a job edge to the graph.
     * The edge represents data flow from source to target vertex.
     *
     * @param edge the job edge to add
     * @throws IllegalArgumentException if edge is null, or references non-existent vertices
     */
    public void addEdge(JobEdge edge) {
        if (edge == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "edge");
        }

        String sourceId = edge.getSourceVertex();
        String targetId = edge.getTargetVertex();

        if (!vertices.containsKey(sourceId)) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "Source vertex with ID " + sourceId + " does not exist in the graph");
        }

        if (!vertices.containsKey(targetId)) {
            throw new StreamException(ERR_STREAM_INVALID_STATE).param(ARG_DETAIL, "Target vertex with ID " + targetId + " does not exist in the graph");
        }

        edges.add(edge);
    }

    /**
     * Gets a job vertex by its ID.
     *
     * @param vertexId the ID of the vertex to retrieve
     * @return the job vertex, or null if not found
     */
    public JobVertex getVertex(String vertexId) {
        return vertices.get(vertexId);
    }

    /**
     * Gets all job vertices in the graph.
     * Returns an unmodifiable view of the vertices map.
     *
     * @return unmodifiable map of vertex ID to vertex
     */
    public Map<String, JobVertex> getVertices() {
        return Collections.unmodifiableMap(vertices);
    }

    /**
     * Gets all job edges in the graph.
     * Returns an unmodifiable view of the edges list.
     *
     * @return unmodifiable list of all edges
     */
    public List<JobEdge> getEdges() {
        return Collections.unmodifiableList(edges);
    }

    /**
     * Gets the number of vertices in the graph.
     *
     * @return the number of vertices
     */
    public int getNumberOfVertices() {
        return vertices.size();
    }

    /**
     * Gets the number of edges in the graph.
     *
     * @return the number of edges
     */
    public int getNumberOfEdges() {
        return edges.size();
    }

    /**
     * Checks if the graph contains a vertex with the specified ID.
     *
     * @param vertexId the ID to check
     * @return true if the vertex exists, false otherwise
     */
    public boolean containsVertex(String vertexId) {
        return vertices.containsKey(vertexId);
    }

    /**
     * Clears all vertices and edges from the graph.
     */
    public void clear() {
        vertices.clear();
        edges.clear();
    }

    public StreamModel getStreamModel() {
        return streamModel;
    }

    public void setStreamModel(StreamModel streamModel) {
        this.streamModel = streamModel;
    }

    /**
     * Decomposes this job graph into pipelined regions (Stage 44 successor
     * plan 2).
     *
     * <p>This is a convenience method that delegates to
     * {@link RegionDecomposer#decompose(JobGraph)}. Materialization-enabled
     * edges (set via
     * {@link JobEdge#setMaterializationEnabled(boolean)}) are region cut
     * points; all other edges connect vertices within the same region.
     *
     * <p>A graph with no materialization-enabled edges decomposes into exactly
     * one region containing every vertex (zero regression for existing jobs).
     *
     * @return the region decomposition (never null)
     * @see RegionDecomposer
     * @see io.nop.stream.core.jobgraph.region.RegionDecomposition
     */
    public RegionDecomposition decomposeRegions() {
        return RegionDecomposer.decompose(this);
    }

    @Override
    public String toString() {
        return "JobGraph{" +
            "jobName='" + jobName + '\'' +
            ", vertices=" + vertices.size() +
            ", edges=" + edges.size() +
            '}';
    }
}
