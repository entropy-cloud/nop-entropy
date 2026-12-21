package io.nop.stream.core.datastream;

import io.nop.stream.core.datastream.KeyedStreamImpl.FieldAggregationReducer;
import io.nop.stream.core.exceptions.StreamException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-nop-stream-core-part1-04: the reflection copy-metadata publishes as one
 * immutable holder with a cached-class guard — parallel in-process subtasks share
 * the assembly-captured reducer instance, so a torn two-field init (noArgCtor
 * written before instanceFields, neither volatile) could NPE in copyBean, and a
 * second accumulator type silently used the first type's fields.
 */
class TestFieldAggregationReducerCopyMetadata {

    public static class Acc {
        public int value;

        public Acc() {
        }

        public Acc(int value) {
            this.value = value;
        }
    }

    public static class OtherAcc {
        public int value;

        public OtherAcc() {
        }
    }

    @Test
    void reduceReturnsFreshCopyCarryingTheAggregate() throws Exception {
        FieldAggregationReducer<Acc> reducer =
                new FieldAggregationReducer<>("value", FieldAggregationReducer.AggregationType.SUM);
        Acc acc = new Acc(1);
        Acc out = reducer.reduce(acc, new Acc(2));
        assertEquals(3, out.value);
        assertNotSame(acc, out, "the stored accumulator is never mutated in place");
        assertEquals(1, acc.value);
    }

    @Test
    void secondAccumulatorTypeFailsTypedInsteadOfMisusingCachedFields() throws Exception {
        FieldAggregationReducer<Acc> reducer =
                new FieldAggregationReducer<>("value", FieldAggregationReducer.AggregationType.SUM);
        assertEquals(3, reducer.reduce(new Acc(1), new Acc(2)).value);
        // Same-name field on a different class: the cached metadata must not be
        // silently reused — fail typed naming the cached and actual classes.
        @SuppressWarnings({"unchecked", "rawtypes"})
        FieldAggregationReducer raw = reducer;
        StreamException e = assertThrows(StreamException.class,
                () -> raw.reduce(new OtherAcc(), new OtherAcc()));
        assertTrue(String.valueOf(e.getMessage()).contains("one accumulator type per reducer"));
    }
}
