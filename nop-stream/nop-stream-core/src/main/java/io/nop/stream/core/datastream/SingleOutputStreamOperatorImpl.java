/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.datastream;

import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.streamrecord.StreamRecord;
import io.nop.stream.core.transformation.Transformation;
import io.nop.stream.core.util.OutputTag;

/**
 * Implementation of {@link SingleOutputStreamOperator} which represents a user defined
 * transformation applied on a {@link DataStream} with one predefined output type.
 * 
 * <p>This class extends {@link DataStreamImpl} and adds the ability to force non-parallel
 * execution, which is useful for operations that require global ordering or single-threaded
 * execution.
 * 
 * @param <T> The type of the elements in this stream
 */
public class SingleOutputStreamOperatorImpl<T> extends DataStreamImpl<T> implements SingleOutputStreamOperator<T> {
    
    private static final long serialVersionUID = 1L;
    
    /**
     * Creates a new SingleOutputStreamOperatorImpl with the specified environment and transformation.
     * 
     * @param environment the execution environment
     * @param transformation the transformation that produces this stream
     */
    public SingleOutputStreamOperatorImpl(StreamExecutionEnvironment environment, Transformation<T> transformation) {
        super(environment, transformation);
    }

    /** WI6 S-E2: ctor carrying the emitted IR node identity. */
    public SingleOutputStreamOperatorImpl(StreamExecutionEnvironment environment,
                                          Transformation<T> transformation,
                                          String irNodeId, String irUpstreamNodeId,
                                          io.nop.stream.core.model.graph.EdgePartitioning irPartitioning) {
        super(environment, transformation, irNodeId, irUpstreamNodeId, irPartitioning);
    }

    public SingleOutputStreamOperatorImpl(StreamExecutionEnvironment environment,
                                          Transformation<T> transformation,
                                          String irNodeId, String irUpstreamNodeId,
                                          io.nop.stream.core.model.graph.EdgePartitioning irPartitioning,
                                          java.util.concurrent.atomic.AtomicInteger irDeclaredParallelism) {
        super(environment, transformation, irNodeId, irUpstreamNodeId, irPartitioning,
                irDeclaredParallelism);
    }
    
    /**
     * Item 29: per-operator parallelism entry (covariant override — chaining a
     * {@code setParallelism} call keeps the {@code SingleOutputStreamOperator}
     * static type).
     */
    @Override
    public SingleOutputStreamOperator<T> setParallelism(int parallelism) {
        super.setParallelism(parallelism);
        return this;
    }

    /**
     * Sets the parallelism and maximum parallelism of this operator to one. And marks this
     * operator as non-parallelizable.
     * 
     * <p>This is useful for operations that require global ordering or single-threaded execution,
     * such as global aggregation or output to a single external system, and for CEP's non-keyed
     * entry point which requires a single global NFA.
     *
     * <p>Implementation: sets {@link Transformation#lockParallelismToOne()} so the lock flag
     * propagates through {@code Transformation → StreamNode → JobVertex → GraphExecutionPlan}.
     * Each downstream consumer forces the vertex to parallelism = 1 and rejects any override
     * (PartitionedPlan, DeploymentPlan, or runtime).
     * 
     * @return The operator with only one parallelism
     */
    /**
     * G-2+09e① (plan 369 Phase 2): Flink-shaped side-output retrieval. Returns a live
     * {@link SideOutputDataStream} view for the given tag; consumption goes through
     * {@code sink(...)} / {@code print()} / {@code collect(...)}, which register the
     * consumer in the {@link SideOutputRegistry}.
     */
    @Override
    public <X> DataStream<X> getSideOutput(OutputTag<X> outputTag) {
        return new SideOutputDataStream<>(environment, transformation, outputTag);
    }

    @Override
    public SingleOutputStreamOperator<T> forceNonParallel() {
        if (transformation != null) {
            transformation.lockParallelismToOne();
        }
        // WI6 S-E2: the IR node is the execution truth — parallelism 1 + locked
        // (the compiler propagates the lock to the JobVertex; plan/build faces
        // force it against deployment overrides)
        if (irNodeId != null) {
            environment.apiIr().setNodeParallelism(irNodeId, 1);
            io.nop.stream.core.model.graph.GraphNode node = environment.apiIr().node(irNodeId);
            if (node != null) {
                node.setParallelismLocked(true);
            }
        }
        return this;
    }
}
