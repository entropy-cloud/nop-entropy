/*
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.stream.core.integration;

import io.nop.stream.core.common.functions.source.SubtaskShardedSourceFunction;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plan 2648 Phase 1 test fixture: a bounded {@link SubtaskShardedSourceFunction} over the
 * fixed partition domain {@code [0, PARTITION_COUNT)} with the deterministic route
 * {@code partition % routingParallelism == subtaskIndex}. When the assembly path honors the
 * per-subtask contract, two subtasks emit mutually exclusive partitions that jointly cover
 * the full domain; when it shares the template instance (the F-nop-stream-core-part1-01
 * defect), every subtask routes with the template's subtaskIndex=0 and duplicates a subset
 * while starving the rest — observable as duplicate sink records.
 */
public class ShardedTestSource implements SubtaskShardedSourceFunction<Integer> {

    public static final int PARTITION_COUNT = 6;

    private static final Set<Integer> SEEN_INSTANCES = ConcurrentHashMap.newKeySet();

    private int routingParallelism = 1;
    private final int subtaskIndex;

    public ShardedTestSource() {
        this.subtaskIndex = 0;
    }

    private ShardedTestSource(int subtaskIndex, int routingParallelism) {
        this.subtaskIndex = subtaskIndex;
        this.routingParallelism = routingParallelism;
    }

    @Override
    public void validateParallelism(int parallelism) {
        if (parallelism > PARTITION_COUNT) {
            throw new IllegalArgumentException("parallelism " + parallelism
                    + " exceeds the fixture partition count " + PARTITION_COUNT);
        }
        this.routingParallelism = parallelism;
    }

    @Override
    public SubtaskShardedSourceFunction<Integer> forSubtaskIndex(int index) {
        return new ShardedTestSource(index, routingParallelism);
    }

    public int getSubtaskIndex() {
        return subtaskIndex;
    }

    /** The partition subset this instance routes (pure function of index + parallelism). */
    public List<Integer> ownedPartitions() {
        List<Integer> partitions = new ArrayList<>();
        for (int p = 0; p < PARTITION_COUNT; p++) {
            if (p % routingParallelism == subtaskIndex) {
                partitions.add(p);
            }
        }
        return partitions;
    }

    @Override
    public void run(SourceContext<Integer> ctx) {
        SEEN_INSTANCES.add(System.identityHashCode(this));
        for (int p = 0; p < PARTITION_COUNT; p++) {
            if (p % routingParallelism == subtaskIndex) {
                ctx.collect(p);
            }
        }
    }

    @Override
    public void cancel() {
        // bounded fixture: nothing to cancel
    }

    public static void resetSeenInstances() {
        SEEN_INSTANCES.clear();
    }

    public static int seenInstanceCount() {
        return SEEN_INSTANCES.size();
    }

    /** Serializable without touching the static set. */
    private Object writeReplace() {
        return new SerProxy(routingParallelism, subtaskIndex);
    }

    private record SerProxy(int routingParallelism, int subtaskIndex) implements Serializable {
    }
}
