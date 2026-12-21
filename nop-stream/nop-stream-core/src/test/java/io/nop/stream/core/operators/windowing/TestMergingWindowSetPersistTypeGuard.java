package io.nop.stream.core.operators.windowing;

import io.nop.stream.core.common.state.ListState;
import io.nop.stream.core.exceptions.StreamException;
import io.nop.stream.core.windowing.triggers.Trigger;
import io.nop.stream.core.windowing.assigners.MergingWindowAssigner;
import io.nop.stream.core.windowing.windows.TimeWindow;
import io.nop.stream.core.windowing.windows.Window;
import io.nop.core.context.IServiceContext;
import jakarta.annotation.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 regression pin (nop-stream-core-part3-08): {@link MergingWindowSet#persist()} used
 * to hard-cast mapping entries to {@link TimeWindow}, so a custom non-TimeWindow merging
 * window failed at checkpoint time with a context-free ClassCastException. It now fails
 * fast with a {@link StreamException} describing the checkpoint-format constraint.
 */
public class TestMergingWindowSetPersistTypeGuard {

    /** A minimal non-TimeWindow merging window (pre-fix: CCE inside persist()). */
    static class CustomWindow extends Window {
        final long ts;

        CustomWindow(long ts) {
            this.ts = ts;
        }

        @Override
        public long maxTimestamp() {
            return ts;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof CustomWindow && ((CustomWindow) o).ts == ts;
        }

        @Override
        public int hashCode() {
            return (int) ts;
        }
    }

    private static MergingWindowAssigner<Object, CustomWindow> customAssigner() {
        return new MergingWindowAssigner<>() {
            @Override
            public Collection<CustomWindow> assignWindows(Object element, long timestamp,
                                                          WindowAssignerContext ctx) {
                return Collections.singleton(new CustomWindow(timestamp));
            }

            @Override
            public Trigger<Object, CustomWindow> getDefaultTrigger(@Nullable IServiceContext env) {
                return null;
            }

            @Override
            public boolean isEventTime() {
                return true;
            }

            @Override
            public void mergeWindows(Collection<CustomWindow> windows, MergeCallback<CustomWindow> callback) {
            }
        };
    }

    private static MergingWindowAssigner<Object, TimeWindow> timeAssigner() {
        return new MergingWindowAssigner<>() {
            @Override
            public Collection<TimeWindow> assignWindows(Object element, long timestamp,
                                                        WindowAssignerContext ctx) {
                return Collections.singleton(new TimeWindow(timestamp, timestamp + 10));
            }

            @Override
            public Trigger<Object, TimeWindow> getDefaultTrigger(@Nullable IServiceContext env) {
                return null;
            }

            @Override
            public boolean isEventTime() {
                return true;
            }

            @Override
            public void mergeWindows(Collection<TimeWindow> windows, MergeCallback<TimeWindow> callback) {
            }
        };
    }

    private static ListState<io.nop.stream.core.operators.windowing.MergingWindowEntry> emptyState() {
        return new ListState<>() {
            @Override
            public Iterable<io.nop.stream.core.operators.windowing.MergingWindowEntry> get() {
                return null;
            }

            @Override
            public void add(io.nop.stream.core.operators.windowing.MergingWindowEntry value) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void update(Iterable<io.nop.stream.core.operators.windowing.MergingWindowEntry> values) {
                // record nothing; the guard must fire before any write matters
            }

            @Override
            public void addAll(Iterable<io.nop.stream.core.operators.windowing.MergingWindowEntry> values) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void clear() {
            }
        };
    }

    @Test
    void persistRejectsNonTimeWindowWithStreamException() throws Exception {
        MergingWindowSet<CustomWindow> set = new MergingWindowSet<>(customAssigner(), emptyState());
        set.addWindow(new CustomWindow(1), (mergeResult, mergedWindows, stateWindow, mergedStateWindows) -> {
        });
        StreamException ex = assertThrows(StreamException.class, set::persist,
                "non-TimeWindow merging windows must fail fast, not with a bare CCE");
        assertTrue(String.valueOf(ex).contains("TimeWindow"),
                "error must explain the TimeWindow checkpoint constraint: " + ex);
    }

    @Test
    void persistAcceptsTimeWindows() throws Exception {
        MergingWindowSet<TimeWindow> set = new MergingWindowSet<>(timeAssigner(), emptyState());
        set.addWindow(new TimeWindow(0, 10),
                (mergeResult, mergedWindows, stateWindow, mergedStateWindows) -> {
                });
        try {
            set.persist();
        } catch (StreamException e) {
            throw new AssertionError("TimeWindow mapping must persist cleanly", e);
        } catch (Exception e) {
            throw new AssertionError("unexpected exception: " + e, e);
        }
    }
}
