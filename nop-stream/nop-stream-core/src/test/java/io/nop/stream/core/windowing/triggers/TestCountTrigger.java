package io.nop.stream.core.windowing.triggers;

import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.windowing.windows.TimeWindow;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestCountTrigger {

    @Test
    void testCountTriggerCannotMerge() {
        CountTrigger<TimeWindow> trigger = CountTrigger.of(5);
        assertFalse(trigger.canMerge(), "CountTrigger.canMerge() should return false");
    }

    /**
     * BS-2 fix (audit 2026-12-02): onMerge must fail fast (aligning with the
     * Trigger base contract) instead of the previous empty body that silently
     * cleared the trigger state of merged-away windows.
     */
    @Test
    void testOnMergeFailsFast() {
        CountTrigger<TimeWindow> trigger = CountTrigger.of(5);
        StreamException ex = assertThrows(StreamException.class, () -> trigger.onMerge(
                new TimeWindow(0, 100), null));
        assertTrue(String.valueOf(ex.getMessage()).contains("does not support merging"),
                "onMerge must fail fast for a non-mergeable trigger, got: " + ex.getMessage());
    }
}
