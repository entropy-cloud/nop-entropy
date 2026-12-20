/*
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.stream.core.integration;

import io.nop.stream.core.environment.StreamExecutionEnvironment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Plan 2648 Phase 1 end-to-end proof (Anti-Hollow rule 22): a
 * {@link SubtaskShardedSourceFunction} source at {@code parallelism=2} on the IR
 * execution path must deliver every partition EXACTLY ONCE — the two subtask
 * instances route mutually exclusive partitions that jointly cover the full domain.
 * Before the assembly fix the shared template function made both subtasks route
 * with subtaskIndex=0, duplicating one shard and starving the other.
 */
class TestShardedSourceParallelismE2E {

    @Test
    void shardedSourceAtParallelism2DeliversEveryPartitionExactlyOnce() throws Exception {
        ShardedTestSource.resetSeenInstances();
        List<Integer> results = Collections.synchronizedList(new ArrayList<>());
        StreamExecutionEnvironment env = StreamExecutionEnvironment.createTestEnvironment();
        env.setParallelism(2);
        env.addSource(new ShardedTestSource(), "sharded-src")
                .sink(results::add);
        env.execute("sharded-src-par2");

        Map<Integer, Integer> counts = new HashMap<>();
        for (Integer value : results) {
            counts.merge(value, 1, Integer::sum);
        }

        Map<Integer, Integer> expected = new HashMap<>();
        for (int p = 0; p < ShardedTestSource.PARTITION_COUNT; p++) {
            expected.put(p, 1);
        }
        assertEquals(expected, counts,
                "each partition must reach the sink exactly once (mutually exclusive "
                        + "subtask shards covering the full domain), got: " + counts);
        assertEquals(2, ShardedTestSource.seenInstanceCount(),
                "two DISTINCT subtask function instances must have executed");
    }
}
