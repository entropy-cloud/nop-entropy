/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.datastream;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import io.nop.commons.partition.IPartitioner;

import io.nop.stream.core.checkpoint.CheckpointConfig;
import io.nop.stream.core.common.eventtime.WatermarkStrategy;
import io.nop.stream.core.common.functions.FilterFunction;
import io.nop.stream.core.common.functions.FlatMapFunction;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.functions.MapFunction;
import io.nop.stream.core.common.functions.ProcessFunction;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.functions.sink.PrintSinkFunction;
import io.nop.stream.core.common.state.backend.IStateBackend;
import io.nop.stream.core.common.state.shard.KeyGroup;
import io.nop.stream.core.common.state.shard.KeyGroupAssignment;
import io.nop.stream.core.common.typeinfo.BasicTypeInfo;
import io.nop.stream.core.common.typeinfo.TypeInformation;
import io.nop.stream.core.common.typeinfo.UnknownTypeInformation;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.execution.plan.PartitionPolicy;
import io.nop.stream.core.execution.plan.PartitionPolicyAware;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.operators.ProcessOperator;
import io.nop.stream.core.operators.SimpleStreamOperatorFactory;
import io.nop.stream.core.operators.StreamFilter;
import io.nop.stream.core.operators.StreamFlatMap;
import io.nop.stream.core.operators.StreamMap;
import io.nop.stream.core.operators.StreamOperator;
import io.nop.stream.core.operators.StreamOperatorFactory;
import io.nop.stream.core.operators.TimestampsAndWatermarksOperator;
import io.nop.stream.core.transformation.OneInputTransformation;
import io.nop.stream.core.transformation.PartitionTransformation;
import io.nop.stream.core.transformation.SinkTransformation;
import io.nop.stream.core.transformation.TimestampsAndWatermarksTransformation;
import io.nop.stream.core.transformation.Transformation;
import io.nop.stream.core.transformation.UnionTransformation;
import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_ARG_NAME;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_PARTITION_KEY_FAILED;

/**
 * The implementation of the {@link DataStream} interface. This class represents a data stream
 * in the streaming program and provides methods to apply transformations to the stream.
 * 
 * <p>Each DataStreamImpl instance holds a reference to the execution environment and a
 * transformation that represents the current state of the stream. When operations are applied,
 * new transformations are created and registered with the environment.
 * 
 * <p>This class follows the builder pattern where each operation returns a new DataStream
 * instance, allowing for method chaining.
 * 
 * @param <T> The type of the elements in this stream
 */
public class DataStreamImpl<T> implements DataStream<T> {
    
    /**
     * The execution environment that this data stream belongs to
     */
    protected final StreamExecutionEnvironment environment;
    
    /**
     * The transformation that produces this data stream (client-side validation
     * metadata only — WI6 S-E2: execution compiles the IR graph).
     */
    protected final Transformation<T> transformation;

    /**
     * WI6 S-E2: this stream's own IR node id (null on virtual streams — keyed /
     * windowed views have no vertex of their own).
     */
    protected final String irNodeId;

    /**
     * WI6 S-E2: the node id whose output feeds the NEXT emitted operator (the edge
     * source); null only before a source registers.
     */
    protected final String irUpstreamNodeId;

    /** WI6 S-E2: pending partitioning for the next edge (HASH after keyBy, else null). */
    protected final io.nop.stream.core.model.graph.EdgePartitioning irPartitioning;

    /**
     * WI6 S-E2: declared parallelism for the NEXT emitted node (a keyBy-declared
     * setParallelism retargets the partition vertex whose parallelism the legacy
     * compile propagated to the consuming operator). Null = environment default.
     */
    protected java.util.concurrent.atomic.AtomicInteger irDeclaredParallelism;

    /** WI6 S-E2: the keyBy partitioner owning the pending HASH edge (maxParallelism carrier). */
    protected io.nop.commons.partition.IPartitioner<?> irPartitioner;

    /**
     * Creates a new DataStreamImpl with the specified environment and transformation.
     * 
     * @param environment the execution environment
     * @param transformation the transformation that produces this stream
     */
    public DataStreamImpl(StreamExecutionEnvironment environment, Transformation<T> transformation) {
        this(environment, transformation, null, null, null);
    }

    public DataStreamImpl(StreamExecutionEnvironment environment, Transformation<T> transformation,
                          String irNodeId, String irUpstreamNodeId,
                          io.nop.stream.core.model.graph.EdgePartitioning irPartitioning) {
        this(environment, transformation, irNodeId, irUpstreamNodeId, irPartitioning, null);
    }

    public DataStreamImpl(StreamExecutionEnvironment environment, Transformation<T> transformation,
                          String irNodeId, String irUpstreamNodeId,
                          io.nop.stream.core.model.graph.EdgePartitioning irPartitioning,
                          java.util.concurrent.atomic.AtomicInteger irDeclaredParallelism) {
        this.environment = environment;
        this.transformation = transformation;
        this.irNodeId = irNodeId;
        this.irUpstreamNodeId = irUpstreamNodeId;
        this.irPartitioning = irPartitioning;
        this.irDeclaredParallelism = irDeclaredParallelism;
        this.irPartitioner = null;
    }

    public DataStreamImpl(StreamExecutionEnvironment environment, Transformation<T> transformation,
                          String irNodeId, String irUpstreamNodeId,
                          io.nop.stream.core.model.graph.EdgePartitioning irPartitioning,
                          java.util.concurrent.atomic.AtomicInteger irDeclaredParallelism,
                          io.nop.commons.partition.IPartitioner<?> irPartitioner) {
        this.environment = environment;
        this.transformation = transformation;
        this.irNodeId = irNodeId;
        this.irUpstreamNodeId = irUpstreamNodeId;
        this.irPartitioning = irPartitioning;
        this.irDeclaredParallelism = irDeclaredParallelism;
        this.irPartitioner = irPartitioner;
    }
    
    /**
     * Gets the type information for the elements in this stream.
     *
     * @return the type information for the elements
     */
    @Override
    public TypeInformation<T> getType() {
        return transformation.getOutputType();
    }

    /**
     * Item 29: per-operator parallelism entry. Delegates to the wrapped
     * transformation (guarded setter: {@code >= 1}; rejected on a
     * {@code forceNonParallel()}-locked transformation for non-1 values).
     */
    @Override
    public DataStream<T> setParallelism(int parallelism) {
        this.transformation.setParallelism(parallelism);
        // WI6 S-E2: the IR node is the execution truth — keep it in sync
        if (irNodeId != null) {
            environment.apiIr().setNodeParallelism(irNodeId, parallelism);
        }
        if (irDeclaredParallelism != null) {
            irDeclaredParallelism.set(parallelism);
        }
        return this;
    }
    
    /**
     * Applies a transformation to the data stream. This is the low-level method for adding
     * operators to the stream. All higher-level operations (map, filter, flatMap) use this
     * method internally.
     * 
     * @param operatorName the name of the operator for logging and debugging
     * @param outTypeInfo the type information for the output elements
     * @param operator the operator to apply to the stream
     * @param <R> the type of the output elements
     * @return a new SingleOutputStreamOperator representing the transformed stream
     */
    @Override
    public <R> SingleOutputStreamOperator<R> transform(
            String operatorName,
            TypeInformation<R> outTypeInfo,
            OneInputStreamOperator<T, R> operator) {
        
        // Create the transformation
        StreamOperatorFactory<R> operatorFactory = new SimpleStreamOperatorFactory<R>(
            operator, operatorName, environment.getParallelism());
        OneInputTransformation<T, R> transform = new OneInputTransformation<>(
            this.transformation,
            operatorName,
            operatorFactory,
            outTypeInfo,
            environment.getParallelism()
        );
        
        // Register the transformation with the environment
        environment.addTransformation(transform);

        // WI6 S-E2: the operator object is assembled at the API call-site — bind it
        // under the IR node id and emit a custom-kind node (assembly resolves the
        // bound operator; semantics identical to the legacy compile, pinned by the
        // WI6 double-run differential tests).
        return emitOperator(operatorName, operator, outTypeInfo, transform);
    }

    /**
     * WI6 S-E2: the single IR emission point for one-input operators — IR node
     * (custom kind, bean = the bound operator ref) + the incoming edge carrying
     * this stream's pending partitioning.
     */
    protected <R> SingleOutputStreamOperator<R> emitOperator(String operatorName,
            OneInputStreamOperator<T, R> operator, TypeInformation<R> outTypeInfo,
            Transformation<R> transform) {
        String id = environment.apiIr().nextId(operatorName, irUpstreamNodeId);
        int parallelism = irDeclaredParallelism != null
                ? irDeclaredParallelism.get() : environment.getParallelism();
        environment.apiIr().addOperator(id, "custom", parallelism,
                irUpstreamNodeId, irPartitioning);
        environment.apiIr().bind(id, operator);
        if (irPartitioning != null && irPartitioner != null) {
            environment.apiIr().registerEdgePartitioner(id + "-in", irPartitioner);
        }
        // the emitted node's own declared parallelism retargets THIS node
        java.util.concurrent.atomic.AtomicInteger own =
                new java.util.concurrent.atomic.AtomicInteger(parallelism);
        return new SingleOutputStreamOperatorImpl<>(environment, transform, id, id, null, own);
    }
    
    /**
     * {@inheritDoc}
     *
     * <p>WI6: builds a {@link UnionTransformation} over this stream's transformation and
     * every argument's transformation, registered with the environment so graph generation
     * picks it up. The union vertex's parallelism is the environment-level parallelism;
     * declare {@code setParallelism} on the returned stream to override.
     */
    @Override
    @SuppressWarnings("unchecked")
    public DataStream<T> union(DataStream<T>... streams) {
        if (streams == null || streams.length == 0) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "streams")
                    .param(ARG_DETAIL, "union requires at least one argument stream");
        }
        List<Transformation<T>> inputs = new ArrayList<>(streams.length + 1);
        inputs.add(this.transformation);
        for (DataStream<T> stream : streams) {
            if (stream == null) {
                throw new StreamException(ERR_STREAM_INVALID_ARG)
                        .param(ARG_ARG_NAME, "streams")
                        .param(ARG_DETAIL, "union argument stream must not be null");
            }
            inputs.add(((DataStreamImpl<T>) stream).transformation);
        }
        UnionTransformation<T> unionTransform = new UnionTransformation<>(
                "Union", inputs, environment.getParallelism());
        environment.addTransformation(unionTransform);
        // WI6 S-E2: union IR node — one incoming edge per input (FORWARD; the legacy
        // UnionTransformation does not propagate input partitioning either)
        List<String> upstreamIds = new ArrayList<>(streams.length + 1);
        upstreamIds.add(effectiveUpstreamNodeId(this));
        for (DataStream<T> stream : streams) {
            upstreamIds.add(effectiveUpstreamNodeId(stream));
        }
        List<String> unionLineage = new ArrayList<>(upstreamIds);
        java.util.Collections.sort(unionLineage);
        String id = environment.apiIr().nextId("Union", String.join("+", unionLineage));
        environment.apiIr().addUnion(id, environment.getParallelism(), upstreamIds);
        return new DataStreamImpl<>(environment, unionTransform, id, id, null);
    }

    /**
     * WI6 S-E2: the node id whose output feeds a downstream operator (virtual
     * streams — keyed/windowed — pass their parent's node through).
     */
    static String effectiveUpstreamNodeId(DataStream<?> stream) {
        if (stream instanceof DataStreamImpl) {
            DataStreamImpl<?> impl = (DataStreamImpl<?>) stream;
            if (impl.irUpstreamNodeId != null) {
                return impl.irUpstreamNodeId;
            }
        }
        throw new StreamException(ERR_STREAM_INVALID_ARG)
                .param(ARG_DETAIL, "stream has no IR upstream (was it created on this environment?)");
    }

    static io.nop.stream.core.model.graph.EdgePartitioning effectivePartitioning(DataStream<?> stream) {
        if (stream instanceof DataStreamImpl) {
            io.nop.stream.core.model.graph.EdgePartitioning p =
                    ((DataStreamImpl<?>) stream).irPartitioning;
            if (p != null) {
                return p;
            }
        }
        return null;
    }

    /**
     * Applies a map transformation to this data stream. The map function is called for each
     * element in the stream and produces exactly one output element for each input element.
     * 
     * @param mapper the map function to apply
     * @param <R> the type of the output elements
     * @return a new data stream with the mapped elements
     */
    @SuppressWarnings("unchecked")
    public <R> SingleOutputStreamOperator<R> map(MapFunction<T, R> mapper) {
        TypeInformation<R> inferredType = inferMapReturnType(mapper);
        return transform(
            "Map",
            inferredType != null ? inferredType : (TypeInformation<R>) UnknownTypeInformation.INSTANCE,
            new StreamMap<>(mapper)
        );
    }

    /**
     * Applies a map transformation to this data stream with explicit type information.
     *
     * @param mapper the map function to apply
     * @param typeInfo the type information for the output elements
     * @param <R> the type of the output elements
     * @return a new data stream with the mapped elements
     */
    public <R> SingleOutputStreamOperator<R> map(MapFunction<T, R> mapper, TypeInformation<R> typeInfo) {
        return transform("Map", typeInfo, new StreamMap<>(mapper));
    }
    
    /**
     * Applies a filter transformation to this data stream. The filter function is called for
     * each element and decides whether to keep or discard the element.
     * 
     * @param filter the filter function to apply
     * @return a new data stream with only the elements that passed the filter
     */
    public SingleOutputStreamOperator<T> filter(FilterFunction<T> filter) {
        return transform(
            "Filter",
            getType(),
            new StreamFilter<>(filter)
        );
    }
    
    /**
     * Applies a flat map transformation to this data stream. The flat map function is called
     * for each element and can produce zero, one, or more output elements for each input element.
     * 
     * @param flatMapper the flat map function to apply
     * @param <R> the type of the output elements
     * @return a new data stream with the flat mapped elements
     */
    public <R> SingleOutputStreamOperator<R> flatMap(FlatMapFunction<T, R> flatMapper) {
        return transform(
            "FlatMap",
            (TypeInformation<R>) UnknownTypeInformation.INSTANCE,
            new StreamFlatMap<>(flatMapper)
        );
    }

    /**
     * Applies a flat map transformation to this data stream with explicit type information.
     *
     * @param flatMapper the flat map function to apply
     * @param typeInfo the type information for the output elements
     * @param <R> the type of the output elements
     * @return a new data stream with the flat mapped elements
     */
    public <R> SingleOutputStreamOperator<R> flatMap(FlatMapFunction<T, R> flatMapper, TypeInformation<R> typeInfo) {
        return transform("FlatMap", typeInfo, new StreamFlatMap<>(flatMapper));
    }

    @Override
    public <R> SingleOutputStreamOperator<R> process(ProcessFunction<T, R> processFunction) {
        return transform(
                "Process",
                (TypeInformation<R>) UnknownTypeInformation.INSTANCE,
                new ProcessOperator<>(processFunction)
        );
    }

    @Override
    public SingleOutputStreamOperator<T> assignTimestampsAndWatermarks(WatermarkStrategy<T> strategy) {
        return assignTimestampsAndWatermarks(strategy, environment.getWatermarkInterval());
    }

    /**
     * F-04 (plan 1326-2 Phase 4): per-node watermark interval — the DSL's
     * {@code <timestampsAndWatermarks watermarkInterval="...">} declaration now
     * actually reaches the operator (previously the node-level value was parsed
     * and silently dropped; every job ran with the env-level interval).
     */
    @Override
    public SingleOutputStreamOperator<T> assignTimestampsAndWatermarks(
            WatermarkStrategy<T> strategy, long watermarkInterval) {
        TimestampsAndWatermarksTransformation<T> transformation = new TimestampsAndWatermarksTransformation<>(
            "Timestamps/Watermarks",
            getType(),
            environment.getParallelism(),
            this.transformation,
            strategy,
            watermarkInterval
        );
        environment.addTransformation(transformation);
        // WI6 S-E2: bind the prebuilt strategy under the node id; the assembly layer
        // resolves a launcher/builder-bound WatermarkStrategy before the bean face
        // (StreamJobBuilder timestamps case), and the operator construction is the
        // same TimestampsAndWatermarksOperator both paths use.
        String id = environment.apiIr().nextId("Timestamps/Watermarks", irUpstreamNodeId);
        environment.apiIr().bind(id, strategy);
        environment.apiIr().addOperator(id, "timestamps-and-watermarks",
                environment.getParallelism(), irUpstreamNodeId, irPartitioning);
        io.nop.stream.core.model.graph.GraphNode node =
                environment.apiIr().node(id);
        node.getParams().remove("bean");
        node.getParams().put("watermarkInterval", watermarkInterval);
        return new SingleOutputStreamOperatorImpl<>(environment, transformation, id, id, null);
    }
    
    /**
     * Creates a new {@link KeyedStream} that uses the provided key for partitioning its
     * operator states.
     * 
     * @param key the KeySelector to be used for extracting the key for partitioning
     * @param <K> the type of the key
     * @return the {@link KeyedStream} with partitioned state
     */
    @Override
    public <K> KeyedStream<T, K> keyBy(KeySelector<T, K> key) {
        // Create a partition transformation based on the key selector. Routing
        // must use the same key-group ownership formula as the keyed state
        // backends (AR-01), so records always land on the subtask that owns
        // (or will own, after a rescale restore) their keyed state.
        int keyByMaxParallelism = resolveKeyGroupMaxParallelism();
        // R5 KR-3b/REG-7: fail at graph time when the declared parallelism
        // already exceeds the key-group bound (the runtime would otherwise
        // fail on the first record, far from the misconfiguration).
        int declaredParallelism = environment.getParallelism();
        if (declaredParallelism > keyByMaxParallelism) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_DETAIL, "parallelism " + declaredParallelism
                            + " exceeds keyBy maxParallelism " + keyByMaxParallelism
                            + " (raise maxParallelism on the state backend"
                            + " or lower the job parallelism)");
        }
        IPartitioner<T> partitioner = new KeySelectorPartitioner<>(key, keyByMaxParallelism);
        
        PartitionTransformation<T> partitionTransform = new PartitionTransformation<>(
            this.transformation,
            "KeyBy",
            partitioner,
            key,
            getType(),
            environment.getParallelism()
        );
        
        // Register the transformation
        environment.addTransformation(partitionTransform);

        // WI6 S-E2: the keyed view emits no node — the NEXT operator's incoming edge
        // carries HASH partitioning with the bound key-selector ref
        String keyRef = environment.apiIr().nextId("keyBy", irUpstreamNodeId);
        environment.apiIr().bind(keyRef, key);
        io.nop.stream.core.model.graph.EdgePartitioning hash =
                new io.nop.stream.core.model.graph.EdgePartitioning();
        hash.setType("HASH");
        hash.setKeyExpr(keyRef);
        return new KeyedStreamImpl<>(environment, partitionTransform, key, irUpstreamNodeId, hash,
                partitioner);
    }
    
    /**
     * Prints the elements of the DataStream to the standard output.
     */
    @Override
    public void print() {
        print(new PrintSinkFunction<>());
    }

    /**
     * WI8 DSL v2 (optional broadcast): the returned view stamps BROADCAST on the next
     * emitted edge's incoming partitioning — same pending-partitioning mechanism as
     * {@link #keyBy(io.nop.stream.core.common.functions.KeySelector)} stamps HASH.
     */
    @Override
    public DataStream<T> broadcast() {
        io.nop.stream.core.model.graph.EdgePartitioning broadcast =
                new io.nop.stream.core.model.graph.EdgePartitioning();
        broadcast.setType("BROADCAST");
        return new DataStreamImpl<>(environment, transformation, irNodeId, irUpstreamNodeId,
                broadcast);
    }
    
    /**
     * Prints the elements of the DataStream to the standard output using a custom sink function.
     */
    @Override
    public void print(SinkFunction<T> sinkFunction) {
        sink(sinkFunction);
    }
    
    /**
     * Collects the elements of the DataStream using a collector function.
     */
    @Override
    public void collect(SinkFunction<T> collectorFunction) {
        sink(collectorFunction);
    }
    
    /**
     * Sends the elements of the DataStream to a sink function.
     */
    @Override
    public void sink(SinkFunction<T> sinkFunction) {
        sink(sinkFunction, environment.getParallelism());
    }

    /**
     * Item 29: sink registration with an explicit per-operator parallelism — the
     * sink transformation is terminal (no downstream stream object to call
     * {@link #setParallelism(int)} on), so the parallelism rides the registration.
     * Validation mirrors the guarded {@code Transformation.setParallelism}: the
     * value must be at least 1.
     */
    @Override
    public void sink(SinkFunction<T> sinkFunction, int parallelism) {
        if (parallelism < 1) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_ARG_NAME, "parallelism")
                    .param(ARG_DETAIL, "must be at least 1, got: " + parallelism);
        }
        SinkTransformation<T> sinkTransform = new SinkTransformation<>(
            this.transformation,
            "Sink",
            sinkFunction,
            null, // Void type for sinks
            parallelism
        );

        // Register the sink transformation
        environment.addTransformation(sinkTransform);

        // WI6 S-E2: IR sink spec (bean = the bound sink object) + its edge
        String id = environment.apiIr().nextId("Sink", irUpstreamNodeId);
        environment.apiIr().addSink(id, sinkFunction, parallelism);
        environment.apiIr().addStream(id + "-in", irUpstreamNodeId, id, irPartitioning);
    }
    
    /**
     * Gets the execution environment for this data stream.
     * 
     * @return the execution environment
     */
    public StreamExecutionEnvironment getEnvironment() {
        return environment;
    }
    
    /**
     * Gets the transformation that produces this data stream.
     * 
     * @return the transformation
     */
    public Transformation<T> getTransformation() {
        return transformation;
    }

    /** WI6 S-E2: this stream's own IR node id (null on virtual streams). */
    public String getIrNodeId() {
        return irNodeId;
    }
    
    @SuppressWarnings("unchecked")
    private static <R> TypeInformation<R> inferMapReturnType(MapFunction<?, R> mapper) {
        Class<?> clazz = mapper.getClass();
        java.lang.reflect.Type genericSuper = clazz.getGenericSuperclass();
        if (genericSuper instanceof java.lang.reflect.ParameterizedType) {
            java.lang.reflect.ParameterizedType paramType = (java.lang.reflect.ParameterizedType) genericSuper;
            if (MapFunction.class.equals(paramType.getRawType())) {
                java.lang.reflect.Type[] typeArgs = paramType.getActualTypeArguments();
                if (typeArgs.length >= 2 && typeArgs[1] instanceof Class) {
                    return BasicTypeInfo.of((Class<R>) typeArgs[1]);
                }
            }
        }
        for (java.lang.reflect.Type iface : clazz.getGenericInterfaces()) {
            if (iface instanceof java.lang.reflect.ParameterizedType) {
                java.lang.reflect.ParameterizedType paramType = (java.lang.reflect.ParameterizedType) iface;
                if (MapFunction.class.equals(paramType.getRawType())) {
                    java.lang.reflect.Type[] typeArgs = paramType.getActualTypeArguments();
                    if (typeArgs.length >= 2 && typeArgs[1] instanceof Class) {
                        return BasicTypeInfo.of((Class<R>) typeArgs[1]);
                    }
                }
            }
        }
        return null;
    }

    /**
     * A partitioner that uses a KeySelector to extract keys for partitioning.
     * 
     * @param <T> the type of elements being partitioned
     */
    /**
     * Resolves the job-global key-group upper bound used by keyBy routing: the
     * configured state backend's {@code maxParallelism}, or
     * {@link KeyGroup#DEFAULT_MAX_PARALLELISM} when no backend is configured
     * (matching the runtime wiring, which provisions a default backend then).
     */
    private int resolveKeyGroupMaxParallelism() {
        CheckpointConfig checkpointConfig = environment.getCheckpointConfig();
        IStateBackend backend = checkpointConfig != null ? checkpointConfig.getStateBackend() : null;
        int maxParallelism = backend != null ? backend.getMaxParallelism() : KeyGroup.DEFAULT_MAX_PARALLELISM;
        if (maxParallelism < 1) {
            throw new StreamException(ERR_STREAM_INVALID_ARG)
                    .param(ARG_DETAIL, "maxParallelism must be at least 1: " + maxParallelism);
        }
        return maxParallelism;
    }

    /**
     * Production hash partitioner for {@code keyBy}: routes each record to the
     * subtask that owns its key's key-group (stableHash &#8594; key-group &#8594;
     * range owner), so record routing and keyed-state ownership share one
     * formula (AR-01) and a rescale restore never leaves a record on a subtask
     * that does not hold its state. Public so graph builders and tests can
     * attach the exact production partitioner to a JobEdge.
     */
    public static class KeySelectorPartitioner<T> implements IPartitioner<T>, PartitionPolicyAware, Serializable {
        private static final long serialVersionUID = 1L;

        private final KeySelector<T, ?> keySelector;

        /**
         * Job-global key-group upper bound, fixed at graph construction so the
         * routing mapping stays stable for the job lifetime (same contract as
         * the keyed state backend's {@code maxParallelism}).
         */
        private final int maxParallelism;

        public KeySelectorPartitioner(KeySelector<T, ?> keySelector, int maxParallelism) {
            this.keySelector = keySelector;
            this.maxParallelism = maxParallelism;
        }

        /** R5 KR-3/KR-1: the graph-frozen key-group bound, for deployment-time parity checks. */
        public int getMaxParallelism() {
            return maxParallelism;
        }

        @Override
        public int partition(T value, int numPartitions) {
            try {
                Object key = keySelector.getKey(value);
                if (key == null) {
                    return 0;
                }
                return KeyGroupAssignment.assignToSubtask(key, maxParallelism, numPartitions);
            } catch (StreamException e) {
                throw e;
            } catch (Exception e) {
                throw new StreamException(ERR_STREAM_PARTITION_KEY_FAILED, e);
            }
        }

        @Override
        public PartitionPolicy getPartitionPolicy() {
            return PartitionPolicy.HASH;
        }
    }

    /**
     * WI8 (optional broadcast): the IR-compiled BROADCAST edge carries this declared
     * partitioner so {@code PartitionedPlanGenerator.inferPartitionPolicy} classifies
     * the edge as BROADCAST without class-name matching (AR-3 contract) — the routing
     * itself is the RecordWriter's {@code BroadcastPartitionRouter} (all channels).
     * The partition() value is unused for broadcast routing (router overrides), but
     * must return a valid channel: 0.
     */
    public static class BroadcastPartitioner<T> implements IPartitioner<T>, PartitionPolicyAware, Serializable {
        private static final long serialVersionUID = 1L;

        @Override
        public int partition(T record, int numPartitions) {
            return 0;
        }

        @Override
        public PartitionPolicy getPartitionPolicy() {
            return PartitionPolicy.BROADCAST;
        }
    }
}
