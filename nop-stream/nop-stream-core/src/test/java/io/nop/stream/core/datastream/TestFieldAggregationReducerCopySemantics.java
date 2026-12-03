package io.nop.stream.core.datastream;

import io.nop.stream.core.common.functions.ReduceFunction;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Plan 2601 Phase 1 (C9-001): FieldAggregationReducer reflection-metadata caching
 * must preserve the copy-on-reduce semantics exactly — fresh copy per reduce,
 * original accumulator never mutated, superclass fields copied, and the missing
 * no-arg-constructor failure keeps its explicit message.
 */
class TestFieldAggregationReducerCopySemantics {

    public static class Bean {
        public String tag;
        public int value;

        public Bean() {
        }

        public Bean(String tag, int value) {
            this.tag = tag;
            this.value = value;
        }
    }

    public static class SubBean extends Bean {
        public long extra;

        public SubBean() {
        }

        public SubBean(String tag, int value, long extra) {
            super(tag, value);
            this.extra = extra;
        }
    }

    public static class NoNoArgCtor {
        public int v;

        public NoNoArgCtor(int v) {
            this.v = v;
        }
    }

    @SuppressWarnings("unchecked")
    private ReduceFunction<Bean> sumReducer() {
        KeyedStreamImpl.FieldAggregationReducer<Bean> r =
                new KeyedStreamImpl.FieldAggregationReducer<>("value",
                        KeyedStreamImpl.FieldAggregationReducer.AggregationType.SUM);
        return (ReduceFunction<Bean>) r;
    }

    @Test
    void reduce_returnsFreshCopy_accumulatorNeverMutated() throws Exception {
        ReduceFunction<Bean> reduce = sumReducer();
        Bean a = new Bean("a", 1);
        Bean b = new Bean("b", 2);

        Bean out = reduce.reduce(a, b);

        assertEquals(3, out.value);
        assertNotSame(a, out);
        assertNotSame(b, out);
        // stored accumulator untouched (copy-on-reduce contract)
        assertEquals(1, a.value);
        assertEquals(2, b.value);
        // other fields carried over from the accumulator
        assertEquals("a", out.tag);

        // repeated reduces keep working off the cached metadata
        Bean out2 = reduce.reduce(out, new Bean("c", 10));
        assertEquals(13, out2.value);
        assertEquals(3, out.value);
        assertEquals("a", out2.tag);
    }

    @Test
    void reduce_copiesSuperclassInstanceFields() throws Exception {
        KeyedStreamImpl.FieldAggregationReducer<SubBean> r =
                new KeyedStreamImpl.FieldAggregationReducer<>("value",
                        KeyedStreamImpl.FieldAggregationReducer.AggregationType.SUM);
        SubBean a = new SubBean("a", 1, 100L);
        SubBean b = new SubBean("b", 2, 200L);

        SubBean out = r.reduce(a, b);

        assertEquals(3, out.value);
        assertEquals(100L, out.extra); // superclass instance field copied from acc
        assertEquals("a", out.tag);
        assertEquals(1, a.value);
    }

    @Test
    void reduce_missingNoArgConstructor_failsWithExplicitMessage() {
        KeyedStreamImpl.FieldAggregationReducer<NoNoArgCtor> r =
                new KeyedStreamImpl.FieldAggregationReducer<>("v",
                        KeyedStreamImpl.FieldAggregationReducer.AggregationType.SUM);
        // fails on the first record, and keeps failing (never silently green)
        for (int i = 0; i < 2; i++) {
            Exception e = assertThrows(RuntimeException.class,
                    () -> r.reduce(new NoNoArgCtor(1), new NoNoArgCtor(2)));
            assertEquals(true, String.valueOf(e.getMessage()).contains("no-arg constructor"));
        }
    }
}
