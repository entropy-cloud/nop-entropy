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
import java.util.List;
import io.nop.stream.core.exceptions.StreamException;

import io.nop.stream.core.exceptions.NopStreamErrors;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NULL_ARG;

/**
 * Represents a vertex (node) in the streaming job execution graph.
 *
 * <p>A JobVertex encapsulates a unit of execution in the optimized job graph.
 * It represents a set of parallel task instances that execute the same operation.
 * Unlike StreamNode which represents individual operators, JobVertex represents
 * a fused chain of operators that are executed together for efficiency.
 *
 * <p>Each JobVertex contains:
 * <ul>
 *   <li>Unique ID: String identifier within the JobGraph</li>
 *   <li>Name: Human-readable name for the vertex</li>
 *   <li>Parallelism: Number of parallel task instances</li>
 *   <li>Operator chains: The chain of operators to execute</li>
 *   <li>Invokable: The executable task that runs the operator logic</li>
 * </ul>
 *
 * <p>JobVertex is the result of graph optimization where multiple operators
 * are chained together to reduce serialization and network overhead.
 * All fields are final as the vertex structure is immutable after construction.
 *
 * <p>Key differences from StreamNode:
 * <ul>
 *   <li>Uses String IDs instead of Integer IDs</li>
 *   <li>Represents optimized execution units, not individual operators</li>
 *   <li>Contains operator chains rather than single operator factories</li>
 *   <li>Has Invokable for actual execution rather than operator factory</li>
 * </ul>
 *
 * @see JobGraph
 * @see JobEdge
 * @see OperatorChain
 * @see Invokable
 */
public class JobVertex implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Unique identifier for this vertex within the job graph.
     */
    private final String id;

    /**
     * Human-readable name for this vertex (e.g., "Source: Kafka", "Map -> Filter").
     */
    private final String name;

    /**
     * The parallelism (number of parallel task instances) for this vertex.
     * Must be greater than 0.
     */
    private final int parallelism;

    /**
     * Lock flag propagated from StreamNode.parallelismLocked (originating from
     * {@code Transformation.lockParallelismToOne()} via {@code forceNonParallel()}).
     * When true, GraphExecutionPlan.build() forces the vertex parallelism to 1
     * and rejects any DeploymentPlan override that would raise it.
     */
    private final boolean parallelismLocked;

    /**
     * The list of operator chains that will be executed by this vertex.
     * Each chain represents a fused sequence of operators.
     */
    private final List<OperatorChain> operatorChains;

    /**
     * Provider-held chain spec (graph-ir WI6, IR-driven compile path): when non-null,
     * the vertex carries NO template operator instances — per-subtask chains are
     * instantiated by {@code GraphExecutionPlan} via
     * {@code chainProvider.setup(SubtaskCtx)}. {@code operatorChains} is then empty.
     */
    private final transient io.nop.stream.core.assembly.OperatorChainProvider chainProvider;

    /**
     * The invokable task that will execute the operator logic for this vertex.
     * This is the actual executable unit deployed to task managers.
     *
     * <p><strong>Transient (cross-JVM deployment)</strong>: a wired invokable holds
     * non-serializable runtime state (mailbox executor, barrier tracker, input/output
     * wiring, progress markers). For cross-JVM deployment via {@code deployTask} RPC the
     * TaskManager does NOT reuse this invokable — {@code RemoteGraphExecutionPlanBuilder}
     * rebuilds a fresh, locally-wired invokable from {@link #getOperatorChains()} (which
     * carry only serializable user-function/config state). Marking the field transient
     * drops the wired-invokable subgraph from the serialized {@link TaskDeploymentDescriptor}
     * while preserving it for in-process execution (where the JobVertex is used directly,
     * never serialized).
     */
    private final transient Invokable<?> invokable;

    /**
     * Declarative shardability (graph-ir design §3.5, WI5): the plan-build parallelism
     * gate reads this declaration instead of probing operator instances.
     * {@code TRUE} = at least one endpoint of the chain declares per-subtask
     * sharding semantics ({@code ParallelismCheckable} passed its deployment
     * validation — vertex-level declaration, per-endpoint validation still runs at
     * the effective parallelism); {@code FALSE} = the endpoint is declared
     * single-writer and must run at parallelism 1 (DSL/spec explicit declaration —
     * IR→JobVertex propagation of explicit FALSE lands with the IR-driven
     * execution path, graph-ir roadmap WI6; today FALSE is set programmatically);
     * {@code null} = no declaration (shared-function UDFs — no gate; plan builders
     * re-probe the chain at the effective parallelism).
     */
    private Boolean shardable;

    /**
     * WI6：本顶点链内各算子的 IR 节点 id（链序 = [链头, 成员...]，与
     * OperatorChainProvider 的 providers 顺序一一对应）。由 {@code IrJobGraphCompiler}
     * 在顶点发射时写入；legacy JobGraphGenerator 路径为 {@code null}（该路径的
     * checkpoint 语义校验回退 live 发现，声明矩阵对齐归 WI10）。checkpoint 面
     * （CheckpointPlanBuilder）据此把 live 算子位映射回 IR 节点，执行
     * participant/state 声明与 live 发现的双向 fail-closed 校验。
     */
    private java.util.List<String> irNodeIds;

    public java.util.List<String> getIrNodeIds() {
        return irNodeIds;
    }

    public void setIrNodeIds(java.util.List<String> irNodeIds) {
        this.irNodeIds = irNodeIds;
    }

    /**
     * Constructs a new JobVertex with all required parameters.
     *
     * <p>All parameters are validated to ensure they are not null (or invalid for primitives).
     * The operatorChains list must contain at least one chain.
     *
     * @param id Unique identifier for this vertex (must not be null)
     * @param name Human-readable name for this vertex (must not be null)
     * @param parallelism Number of parallel task instances (must be > 0)
     * @param operatorChains List of operator chains (must not be null or empty)
     * @param invokable Executable task for this vertex (must not be null)
     * @throws IllegalArgumentException if any parameter is null or invalid
     */
    public JobVertex(String id, String name, int parallelism,
                      List<OperatorChain> operatorChains, Invokable<?> invokable) {
        this(id, name, parallelism, operatorChains, invokable, false);
    }

    /**
     * Constructs a new JobVertex with parallelism-lock awareness.
     *
     * @param id Unique identifier for this vertex (must not be null)
     * @param name Human-readable name for this vertex (must not be null)
     * @param parallelism Number of parallel task instances (must be > 0)
     * @param operatorChains List of operator chains (must not be null or empty)
     * @param invokable Executable task for this vertex (must not be null)
     * @param parallelismLocked if true, GraphExecutionPlan forces parallelism=1
     *        and rejects any DeploymentPlan override
     */
    /**
     * Provider-held vertex (graph-ir WI6): the vertex carries a chain provider instead
     * of template operator instances; per-subtask chains are instantiated by the
     * execution plan. The declarative shardability flows in from the assembly
     * ({@code StreamJobBuilder} node declarations).
     */
    public static JobVertex fromProvider(String id, String name, int parallelism,
                                         io.nop.stream.core.assembly.OperatorChainProvider chainProvider,
                                         Boolean shardable, boolean parallelismLocked) {
        if (chainProvider == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "chainProvider");
        }
        return new JobVertex(id, name, parallelism, java.util.Collections.emptyList(), null,
                parallelismLocked, chainProvider, shardable);
    }

    public JobVertex(String id, String name, int parallelism,
                      List<OperatorChain> operatorChains, Invokable<?> invokable,
                      boolean parallelismLocked) {
        this(id, name, parallelism, operatorChains, invokable, parallelismLocked, null, null);
    }


    /**
     * WI6 S-E2: full-state ctor exposed for faces that re-wrap a provider-held
     * vertex with a task-specific invokable (remote deployment subtask assembly) —
     * preserves the provider-held state and the declarative shardability.
     */
    public JobVertex(String id, String name, int parallelism,
                      List<OperatorChain> operatorChains, Invokable<?> invokable,
                      boolean parallelismLocked,
                      io.nop.stream.core.assembly.OperatorChainProvider chainProvider,
                      Boolean shardable) {
        if (id == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "id");
        }
        if (name == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "name");
        }
        if (parallelism <= 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_ARG_NAME, "parallelism").param(ARG_DETAIL, "must be greater than 0, got: " + parallelism);
        }
        boolean providerHeld = chainProvider != null;
        if (!providerHeld && (operatorChains == null || operatorChains.isEmpty())) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "operatorChains");
        }
        if (!providerHeld && invokable == null) {
            throw new StreamException(ERR_STREAM_NULL_ARG).param(ARG_ARG_NAME, "invokable");
        }

        this.id = id;
        this.name = name;
        this.parallelism = parallelism;
        this.operatorChains = operatorChains != null ? new ArrayList<>(operatorChains) : new ArrayList<>();
        this.invokable = invokable;
        this.parallelismLocked = parallelismLocked;
        this.chainProvider = chainProvider;
        this.shardable = shardable;
    }

    /**
     * Returns the unique identifier for this job vertex.
     *
     * @return The vertex ID
     */
    public String getId() {
        return id;
    }

    /**
     * Returns the human-readable name of this job vertex.
     *
     * @return The vertex name
     */
    public String getName() {
        return name;
    }

    /**
     * Returns the parallelism (number of parallel task instances) for this vertex.
     *
     * @return The parallelism value
     */
    public int getParallelism() {
        return parallelism;
    }

    /**
     * Returns whether this vertex has been locked to parallelism = 1.
     *
     * <p>When true, GraphExecutionPlan forces this vertex's parallelism to 1
     * regardless of any DeploymentPlan/PartitionedPlan override.
     *
     * @return true if this vertex is locked to parallel-1
     */
    public boolean isParallelismLocked() {
        return parallelismLocked;
    }

    /**
     * Returns the list of operator chains for this vertex.
     *
     * <p>The returned list is an unmodifiable view to prevent external modification.
     *
     * @return Unmodifiable list of operator chains
     */
    /** The declarative shardability of this vertex (null = no declaration). */
    public Boolean getShardable() {
        return shardable;
    }

    /** Writes the declarative shardability (set once at job-graph generation / assembly). */
    public void setShardable(Boolean shardable) {
        this.shardable = shardable;
    }

    /** True when this vertex is provider-held (no template operator instances). */
    public boolean hasChainProvider() {
        return chainProvider != null;
    }

    /** The provider-held chain spec (null on legacy template vertices). */
    public io.nop.stream.core.assembly.OperatorChainProvider getChainProvider() {
        return chainProvider;
    }

    public List<OperatorChain> getOperatorChains() {
        return Collections.unmodifiableList(operatorChains);
    }

    /**
     * Returns the invokable task for this vertex.
     *
     * @return The invokable that executes this vertex's logic
     */
    public Invokable<?> getInvokable() {
        return invokable;
    }
}
