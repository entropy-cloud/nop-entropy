/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.datastream;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import io.nop.stream.core.common.functions.FilterFunction;
import io.nop.stream.core.common.functions.FlatMapFunction;
import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.common.functions.KeyedProcessFunction;
import io.nop.stream.core.common.functions.MapFunction;
import io.nop.stream.core.common.functions.ReduceFunction;
import io.nop.stream.core.common.functions.SinkFunction;
import io.nop.stream.core.common.typeinfo.TypeInformation;
import io.nop.stream.core.common.typeinfo.UnknownTypeInformation;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.operators.OneInputStreamOperator;
import io.nop.stream.core.operators.ProcessOperator;
import io.nop.stream.core.operators.StreamReduceOperator;
import io.nop.stream.core.transformation.Transformation;
import io.nop.stream.core.windowing.assigners.GlobalWindows;
import io.nop.stream.core.windowing.assigners.SlidingEventTimeWindows;
import io.nop.stream.core.windowing.assigners.TumblingEventTimeWindows;
import io.nop.stream.core.windowing.assigners.WindowAssigner;
import io.nop.stream.core.windowing.evictors.CountEvictor;
import io.nop.stream.core.windowing.triggers.CountTrigger;
import io.nop.stream.core.windowing.triggers.PurgingTrigger;
import io.nop.stream.core.windowing.windows.GlobalWindow;
import io.nop.stream.core.windowing.windows.TimeWindow;
import io.nop.stream.core.windowing.windows.Window;

import io.nop.stream.core.exceptions.StreamException;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_FIELD;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_COMPARABLE_REQUIRED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_NUMBER_REQUIRED;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_TUPLE_FIELD_REQUIRED;

public class KeyedStreamImpl<T, KEY> extends DataStreamImpl<T> implements KeyedStream<T, KEY> {
    private static final long serialVersionUID = 1L;

    private final KeySelector<T, KEY> keySelector;
    private final DataStream<T> parentStream;

    public KeyedStreamImpl(
            StreamExecutionEnvironment environment,
            Transformation<T> transformation,
            KeySelector<T, KEY> keySelector) {
        super(environment, transformation);
        this.keySelector = keySelector;
        this.parentStream = null;
    }

    /**
     * WI6 S-E2: keyed view ctor carrying the IR face — no node of its own; the
     * next operator's incoming edge carries the HASH partitioning bound to the
     * key-selector ref.
     */
    public KeyedStreamImpl(
            StreamExecutionEnvironment environment,
            Transformation<T> transformation,
            KeySelector<T, KEY> keySelector,
            String irUpstreamNodeId,
            io.nop.stream.core.model.graph.EdgePartitioning irPartitioning,
            io.nop.commons.partition.IPartitioner<?> irPartitioner) {
        super(environment, transformation, null, irUpstreamNodeId, irPartitioning,
                new java.util.concurrent.atomic.AtomicInteger(environment.getParallelism()),
                irPartitioner);
        this.keySelector = keySelector;
        this.parentStream = null;
    }

    public KeyedStreamImpl(DataStream<T> parentStream, KeySelector<T, KEY> keySelector) {
        super(parentStream instanceof DataStreamImpl ? ((DataStreamImpl<T>) parentStream).getEnvironment() : null,
              parentStream instanceof DataStreamImpl ? ((DataStreamImpl<T>) parentStream).getTransformation() : null);
        this.keySelector = keySelector;
        this.parentStream = parentStream;
    }

    @Override
    public TypeInformation<T> getType() {
        if (parentStream != null) {
            return parentStream.getType();
        }
        return super.getType();
    }

    @Override
    public KeySelector<T, KEY> getKeySelector() {
        return keySelector;
    }

    /**
     * Item 29: per-operator parallelism entry for the partition vertex (covariant
     * override). Follows the class's delegation pattern: a parent-backed keyed
     * stream delegates to its parent (the transformation feeding this stream),
     * an environment-built one sets its wrapped {@code PartitionTransformation}.
     */
    @Override
    public KeyedStream<T, KEY> setParallelism(int parallelism) {
        if (parentStream != null) {
            parentStream.setParallelism(parallelism);
            return this;
        }
        super.setParallelism(parallelism);
        // WI6 S-E2: a keyBy-declared parallelism retargets the partition vertex —
        // the legacy compile propagated it to the consuming operator, so the next
        // emitted node carries it (irNodeId is null on the keyed view)
        if (irDeclaredParallelism != null) {
            irDeclaredParallelism.set(parallelism);
        }
        return this;
    }

    @Override
    public <K> KeyedStream<T, K> keyBy(KeySelector<T, K> key) {
        if (parentStream != null) {
            return new KeyedStreamImpl<>(parentStream, key);
        }
        return super.keyBy(key);
    }

    @Override
    public <R> SingleOutputStreamOperator<R> map(MapFunction<T, R> mapper) {
        if (parentStream != null) {
            return parentStream.map(mapper);
        }
        return super.map(mapper);
    }

    @Override
    public SingleOutputStreamOperator<T> filter(FilterFunction<T> filter) {
        if (parentStream != null) {
            return parentStream.filter(filter);
        }
        return super.filter(filter);
    }

    @Override
    public <R> SingleOutputStreamOperator<R> flatMap(FlatMapFunction<T, R> flatMapper) {
        if (parentStream != null) {
            return parentStream.flatMap(flatMapper);
        }
        return super.flatMap(flatMapper);
    }

    @Override
    public <R> SingleOutputStreamOperator<R> transform(
            String operatorName,
            TypeInformation<R> outTypeInfo,
            OneInputStreamOperator<T, R> operator) {
        if (parentStream != null) {
            return parentStream.transform(operatorName, outTypeInfo, operator);
        }
        return super.transform(operatorName, outTypeInfo, operator);
    }

    @Override
    public void print() {
        if (parentStream != null) {
            parentStream.print();
        } else {
            super.print();
        }
    }

    @Override
    public void print(SinkFunction<T> sinkFunction) {
        if (parentStream != null) {
            parentStream.print(sinkFunction);
        } else {
            super.print(sinkFunction);
        }
    }

    @Override
    public void collect(SinkFunction<T> collectorFunction) {
        if (parentStream != null) {
            parentStream.collect(collectorFunction);
        } else {
            super.collect(collectorFunction);
        }
    }

    @Override
    public void sink(SinkFunction<T> sinkFunction) {
        if (parentStream != null) {
            parentStream.sink(sinkFunction);
        } else {
            super.sink(sinkFunction);
        }
    }

    @Override
    public WindowedStream<T, KEY, TimeWindow> timeWindow(long size) {
        return window(TumblingEventTimeWindows.of(size));
    }

    @Override
    public WindowedStream<T, KEY, TimeWindow> timeWindow(long size, long slide) {
        return window(SlidingEventTimeWindows.of(size, slide));
    }

    @Override
    public WindowedStream<T, KEY, GlobalWindow> countWindow(long size) {
        return window(GlobalWindows.create()).trigger(PurgingTrigger.of(CountTrigger.of(size)));
    }

    @Override
    public WindowedStream<T, KEY, GlobalWindow> countWindow(long size, long slide) {
        return window(GlobalWindows.create()).evictor(CountEvictor.of(size)).trigger(CountTrigger.of(slide));
    }

    @Override
    public <W extends Window> WindowedStream<T, KEY, W> window(WindowAssigner<? super T, W> assigner) {
        return new WindowedStreamImpl<>(this, assigner);
    }

    @Override
    public SingleOutputStreamOperator<T> reduce(ReduceFunction<T> reducer) {
        return transform("Reduce", getType(), new StreamReduceOperator<>(reducer));
    }

    @Override
    public <R> SingleOutputStreamOperator<R> process(KeyedProcessFunction<KEY, T, R> processFunction) {
        return transform(
                "Process",
                (TypeInformation<R>) UnknownTypeInformation.INSTANCE,
                new ProcessOperator<>(processFunction)
        );
    }

    @Override
    @SuppressWarnings("unchecked")
    public SingleOutputStreamOperator<T> sum(int field) {
        if (field != 0) {
            throw new StreamException(ERR_STREAM_TUPLE_FIELD_REQUIRED).param(ARG_FIELD, field);
        }
        ReduceFunction<T> reducer = (v1, v2) -> {
            if (v1 instanceof Integer) return (T) (Integer) (((Integer) v1) + ((Number) v2).intValue());
            if (v1 instanceof Long) return (T) (Long) (((Long) v1) + ((Number) v2).longValue());
            if (v1 instanceof Double) return (T) (Double) (((Double) v1) + ((Number) v2).doubleValue());
            if (v1 instanceof Float) return (T) (Float) (((Float) v1) + ((Number) v2).floatValue());
            throw new StreamException(ERR_STREAM_NUMBER_REQUIRED);
        };
        return transform("Sum", getType(), new StreamReduceOperator<>(reducer));
    }

    @Override
    public SingleOutputStreamOperator<T> sum(String field) {
        return transform("Sum", getType(),
                new StreamReduceOperator<>(new FieldAggregationReducer<>(field, FieldAggregationReducer.AggregationType.SUM)));
    }

    @Override
    @SuppressWarnings("unchecked")
    public SingleOutputStreamOperator<T> min(int field) {
        if (field != 0) {
            throw new StreamException(ERR_STREAM_TUPLE_FIELD_REQUIRED).param(ARG_FIELD, field);
        }
        ReduceFunction<T> reducer = (v1, v2) -> {
            if (v1 instanceof Comparable) {
                return ((Comparable<T>) v1).compareTo(v2) <= 0 ? v1 : v2;
            }
            throw new StreamException(ERR_STREAM_COMPARABLE_REQUIRED);
        };
        return transform("Min", getType(), new StreamReduceOperator<>(reducer));
    }

    @Override
    public SingleOutputStreamOperator<T> min(String field) {
        return transform("Min", getType(),
                new StreamReduceOperator<>(new FieldAggregationReducer<>(field, FieldAggregationReducer.AggregationType.MIN)));
    }

    @Override
    @SuppressWarnings("unchecked")
    public SingleOutputStreamOperator<T> max(int field) {
        if (field != 0) {
            throw new StreamException(ERR_STREAM_TUPLE_FIELD_REQUIRED).param(ARG_FIELD, field);
        }
        ReduceFunction<T> reducer = (v1, v2) -> {
            if (v1 instanceof Comparable) {
                return ((Comparable<T>) v1).compareTo(v2) >= 0 ? v1 : v2;
            }
            throw new StreamException(ERR_STREAM_COMPARABLE_REQUIRED);
        };
        return transform("Max", getType(), new StreamReduceOperator<>(reducer));
    }

    @Override
    public SingleOutputStreamOperator<T> max(String field) {
        return transform("Max", getType(),
                new StreamReduceOperator<>(new FieldAggregationReducer<>(field, FieldAggregationReducer.AggregationType.MAX)));
    }

    static class FieldAggregationReducer<T> implements ReduceFunction<T> {

        private static final long serialVersionUID = 1L;

        enum AggregationType { SUM, MIN, MAX }

        private final String fieldName;
        private final AggregationType type;
        private transient volatile Field fieldAccessor;
        // F-nop-stream-core-part1-04: the reflection metadata publishes as ONE
        // immutable holder (single volatile write) — the previous two separate
        // transient fields were written in order without volatile, so a parallel
        // in-process subtask sharing this assembly-captured reducer could observe
        // noArgCtor != null with instanceFields still null (NPE in copyBean).
        private static final class CopyMetadata {
            final Class<?> clazz;
            final Constructor<?> noArgCtor;
            final Field[] instanceFields;

            CopyMetadata(Class<?> clazz, Constructor<?> noArgCtor, Field[] instanceFields) {
                this.clazz = clazz;
                this.noArgCtor = noArgCtor;
                this.instanceFields = instanceFields;
            }
        }

        private transient volatile CopyMetadata copyMeta;

        FieldAggregationReducer(String fieldName, AggregationType type) {
            this.fieldName = fieldName;
            this.type = type;
        }

        @Override
        @SuppressWarnings("unchecked")
        public T reduce(T acc, T value) throws Exception {
            // The cached-class guard must run BEFORE any cached reflection access:
            // initField caches the first type's Field, so a different accumulator
            // class would otherwise surface as a bare IllegalArgumentException.
            requireAccumulatorType(acc.getClass());
            initField(acc.getClass());
            Number accVal = (Number) fieldAccessor.get(acc);
            Number newVal = (Number) fieldAccessor.get(value);
            Number result = aggregate(accVal, newVal);
            // The stored accumulator must not be mutated in place: the emitted
            // record is the same object reference as the stored value (same-JVM
            // channels share references), so a later reduce would retroactively
            // change the values of already-emitted records. Return a fresh copy
            // carrying the new aggregate value instead.
            T copy = copyBean(acc);
            fieldAccessor.set(copy, convert(accVal, result));
            return copy;
        }

        private <T> T copyBean(T source) throws Exception {
            CopyMetadata meta = initCopyMetadata(source.getClass());
            @SuppressWarnings("unchecked")
            T copy = (T) meta.noArgCtor.newInstance();
            for (Field f : meta.instanceFields) {
                f.set(copy, f.get(source));
            }
            return copy;
        }

        /**
         * Resolves the no-arg constructor and the instance-field snapshot once per
         * accumulator type. The metadata publishes as a single immutable holder so
         * parallel subtasks sharing this reducer never observe a torn init.
         */
        private CopyMetadata initCopyMetadata(Class<?> clazz) throws Exception {
            CopyMetadata meta = copyMeta;
            if (meta != null) {
                if (meta.clazz != clazz) {
                    throw typedAccumulatorMismatch(meta.clazz, clazz);
                }
                return meta;
            }
            Constructor<?> ctor;
            try {
                ctor = clazz.getDeclaredConstructor();
            } catch (NoSuchMethodException e) {
                throw new StreamException(ERR_STREAM_INVALID_STATE, e)
                        .param(ARG_DETAIL, "Field aggregation requires a public no-arg constructor on the "
                                + "accumulator type " + clazz.getName() + " so the stored value is never mutated "
                                + "in place (emitted records share the stored accumulator's reference across "
                                + "same-JVM channels)");
            }
            ctor.setAccessible(true);
            List<Field> fields = new ArrayList<>();
            Class<?> c = clazz;
            while (c != null && c != Object.class) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    fields.add(f);
                }
                c = c.getSuperclass();
            }
            meta = new CopyMetadata(clazz, ctor, fields.toArray(new Field[0]));
            copyMeta = meta;
            return meta;
        }

        private void requireAccumulatorType(Class<?> clazz) {
            CopyMetadata meta = copyMeta;
            if (meta != null && meta.clazz != clazz) {
                throw typedAccumulatorMismatch(meta.clazz, clazz);
            }
            if (fieldAccessor != null
                    && !fieldAccessor.getDeclaringClass().isAssignableFrom(clazz)) {
                throw typedAccumulatorMismatch(fieldAccessor.getDeclaringClass(), clazz);
            }
        }

        private static StreamException typedAccumulatorMismatch(Class<?> cached, Class<?> actual) {
            return (StreamException) new StreamException(ERR_STREAM_INVALID_STATE)
                    .param(ARG_DETAIL, "Field aggregation caches reflection metadata for one "
                            + "accumulator type per reducer instance: cached " + cached.getName()
                            + " but reducing " + actual.getName() + " — use one reducer per type");
        }

        private void initField(Class<?> clazz) throws NoSuchFieldException {
            if (fieldAccessor == null) {
                Field f = findField(clazz, fieldName);
                f.setAccessible(true);
                fieldAccessor = f;
            }
        }

        private static Field findField(Class<?> clazz, String name) throws NoSuchFieldException {
            Class<?> c = clazz;
            while (c != null) {
                try {
                    return c.getDeclaredField(name);
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                }
            }
            throw new NoSuchFieldException("Field '" + name + "' not found in " + clazz.getName());
        }

        private Number aggregate(Number a, Number b) {
            switch (type) {
                case SUM: return add(a, b);
                case MIN: return compare(a, b) <= 0 ? a : b;
                case MAX: return compare(a, b) >= 0 ? a : b;
                default: throw new StreamException(ERR_STREAM_INVALID_STATE)
                        .param(ARG_DETAIL, "Unknown aggregate type: " + type);
            }
        }

        private static Number add(Number a, Number b) {
            if (a instanceof Integer) return a.intValue() + b.intValue();
            if (a instanceof Long) return a.longValue() + b.longValue();
            if (a instanceof Double) return a.doubleValue() + b.doubleValue();
            if (a instanceof Float) return a.floatValue() + b.floatValue();
            return a.doubleValue() + b.doubleValue();
        }

        private static int compare(Number a, Number b) {
            if (a instanceof Integer) return Integer.compare(a.intValue(), b.intValue());
            if (a instanceof Long) return Long.compare(a.longValue(), b.longValue());
            if (a instanceof Double) return Double.compare(a.doubleValue(), b.doubleValue());
            if (a instanceof Float) return Float.compare(a.floatValue(), b.floatValue());
            return Double.compare(a.doubleValue(), b.doubleValue());
        }

        private static Object convert(Number template, Number result) {
            if (template instanceof Integer) return result.intValue();
            if (template instanceof Long) return result.longValue();
            if (template instanceof Double) return result.doubleValue();
            if (template instanceof Float) return result.floatValue();
            return result.doubleValue();
        }
    }
}
