/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.datastream;

import io.nop.stream.core.common.functions.KeySelector;
import io.nop.stream.core.environment.StreamExecutionEnvironment;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.windowing.assigners.EventTimeSessionWindows;
import io.nop.stream.core.windowing.assigners.WindowAssigner;
import io.nop.stream.core.windowing.triggers.CountTrigger;
import io.nop.stream.core.windowing.triggers.EventTimeTrigger;
import io.nop.stream.core.windowing.triggers.Trigger;
import io.nop.stream.core.windowing.windows.TimeWindow;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BS-2 fix (audit 2026-12-02): {@link WindowedStreamImpl#trigger(Trigger)} must
 * reject, at declaration time, a trigger with {@code canMerge()==false} combined
 * with a {@code MergingWindowAssigner}. Previously the combination was accepted
 * and merged-away windows silently lost their trigger state (counters cleared,
 * firing restarted from zero).
 */
public class TestWindowedStreamMergingTriggerGuard {

    @SuppressWarnings("unchecked")
    private WindowedStreamImpl<Integer, Integer, TimeWindow> sessionWindowed(
            StreamExecutionEnvironment env) {
        return new WindowedStreamImpl<>(env.fromElements(1, 2, 3)
                .keyBy((KeySelector<Integer, Integer>) v -> 0),
                (WindowAssigner<? super Integer, TimeWindow>)
                        EventTimeSessionWindows.withGap(300L));
    }

    @Test
    void mergingAssignerRejectsNonMergeableTriggerAtDeclarationTime() {
        WindowedStreamImpl<Integer, Integer, TimeWindow> windowed =
                sessionWindowed(StreamExecutionEnvironment.createTestEnvironment());

        StreamException ex = assertThrows(StreamException.class,
                () -> windowed.trigger(
                        (Trigger<? super Integer, ? super TimeWindow>) CountTrigger.of(3)),
                "trigger() must fail fast for canMerge()=false on a merging assigner");
        assertTrue(String.valueOf(ex.getMessage()).contains("does not support merging"),
                "expected the typed unsupported error, got: " + ex.getMessage());
    }

    @Test
    void mergingAssignerAcceptsMergeableTrigger() {
        WindowedStreamImpl<Integer, Integer, TimeWindow> windowed =
                sessionWindowed(StreamExecutionEnvironment.createTestEnvironment());

        assertDoesNotThrow(() -> windowed.trigger(
                (Trigger<? super Integer, ? super TimeWindow>) EventTimeTrigger.create()));
    }
}
