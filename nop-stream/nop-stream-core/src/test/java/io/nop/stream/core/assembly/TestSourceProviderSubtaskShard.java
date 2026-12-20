/*
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.stream.core.assembly;

import io.nop.stream.core.checkpoint.TaskLocation;
import io.nop.stream.core.common.functions.source.SourceFunction;
import io.nop.stream.core.integration.ShardedTestSource;
import io.nop.stream.core.model.graph.GraphIR;
import io.nop.stream.core.model.graph.GraphIRBuilder;
import io.nop.stream.core.model.graph.GraphSourceSpec;
import io.nop.stream.core.operators.StreamSourceOperator;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2648 Phase 1 red-test (F-nop-stream-core-part1-01): the IR assembly
 * {@code StreamJobBuilder#sourceProvider} must honor the
 * {@code SubtaskShardedSourceFunction} contract exactly like
 * {@code StreamSourceOperator#provider()} — per-subtask function copies routed by
 * {@code forSubtaskIndex(subtaskIndex)} — instead of handing every subtask the same
 * template instance. Pins the bean/pre-resolved branch (assembly line ~322 family).
 */
class TestSourceProviderSubtaskShard {

    private static SubtaskCtx ctx(int idx) {
        return new SubtaskCtx(new TaskLocation("job", "pipeline-0", "src1", idx));
    }

    private static GraphSourceSpec spec(String id, String beanRef) {
        GraphSourceSpec spec = new GraphSourceSpec();
        spec.setId(id);
        spec.getParams().put("bean", beanRef);
        return spec;
    }

    private static OperatorProvider providerFor(GraphSourceSpec spec, Object fn) {
        AssemblyContext ctx = new AssemblyContext((ref, expectedType) -> {
            if (!expectedType.isInstance(fn)) {
                throw new IllegalArgumentException("ref '" + ref + "' does not implement "
                        + expectedType.getName());
            }
            return fn;
        });
        GraphIR ir = new GraphIRBuilder().build();
        return new StreamJobBuilder(ir, ctx).sourceProvider(spec);
    }

    @Test
    void shardedSourceAssemblyProducesDistinctPerSubtaskCopiesWithDisjointFullCoverage() {
        ShardedTestSource template = new ShardedTestSource();
        // deployment-time validation records the effective parallelism (template face)
        template.validateParallelism(2);
        OperatorProvider provider = providerFor(spec("src1", "shardedSrc"), template);

        StreamSourceOperator<?> op0 = (StreamSourceOperator<?>)   provider.setup(ctx(0));
        StreamSourceOperator<?> op1 = (StreamSourceOperator<?>)   provider.setup(ctx(1));

        ShardedTestSource fn0 = (ShardedTestSource) op0.getSourceFunction();
        ShardedTestSource fn1 = (ShardedTestSource) op1.getSourceFunction();

        assertNotSame(fn0, fn1,
                "each subtask must receive its OWN function copy via forSubtaskIndex "
                        + "(shared template instance duplicates partitions)");
        assertEquals(0, fn0.getSubtaskIndex());
        assertEquals(1, fn1.getSubtaskIndex());

        Set<Integer> p0 = new HashSet<>(fn0.ownedPartitions());
        Set<Integer> p1 = new HashSet<>(fn1.ownedPartitions());
        assertTrue(Collections.disjoint(p0, p1),
                "subtask partitions must be mutually exclusive, got " + p0 + " vs " + p1);
        Set<Integer> all = new HashSet<>(p0);
        all.addAll(p1);
        Set<Integer> expected = new HashSet<>();
        for (int p = 0; p < ShardedTestSource.PARTITION_COUNT; p++) {
            expected.add(p);
        }
        assertEquals(expected, all,
                "the two subtasks' partitions must jointly cover the full domain");
    }

    @Test
    void plainSourceAssemblyKeepsTheSharedFunctionInstance() {
        SourceFunction<Object> plain = new SourceFunction<Object>() {
            @Override
            public void run(SourceContext<Object> ctx) {
                // not executed here: assembly face only
            }

            @Override
            public void cancel() {
                // no-op
            }
        };
        OperatorProvider provider = providerFor(spec("src1", "plainSrc"), plain);

        StreamSourceOperator<?> op0 = (StreamSourceOperator<?>)   provider.setup(ctx(0));
        StreamSourceOperator<?> op1 = (StreamSourceOperator<?>)   provider.setup(ctx(1));

        assertSame(op0.getSourceFunction(), op1.getSourceFunction(),
                "a non-sharded source keeps legacy shared-instance semantics "
                        + "(no per-subtask re-instantiation)");
    }
}
