/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.core.operators.windowing;

import io.nop.api.core.annotations.data.DataBean;
import io.nop.stream.core.windowing.windows.TimeWindow;

import java.io.Serializable;
import java.util.Objects;

/**
 * BS-1 fix (audit 2026-12-02 30-blindspot §盲区1): JSON-serializable state element
 * for the merging-window-set {@code ListState} of {@link WindowOperator}.
 *
 * <p>The previous element type was the non-DataBean {@code Tuple2<W, W>} generic
 * pair. Under the default {@code nop.core.json.serialize-only-data-bean=true}
 * gate, the checkpoint snapshot path (writeListPayload → SnapshotCopyUtil
 * defensiveCopy → JsonTool.serialize) rejected every element with the typed
 * {@code only-data-bean-is-serializable} error, so session-window jobs could not
 * checkpoint at all; with the gate off, the JSON round-trip degraded the pair to
 * a {@code LinkedHashMap} whose keys no longer equal live {@code Window}
 * instances, silently dropping windows on merge after restore.
 *
 * <p>Both fields are declared as the concrete {@link TimeWindow} type: every
 * {@code MergingWindowAssigner} in this module produces {@code TimeWindow}s (the
 * checkpoint path already restricts merging windows to the reversible
 * {@code TW:start,end} namespace form), and the concrete declared type lets the
 * restore-side bean parser re-materialize the field without relying on
 * polymorphic {@code @type} hints. Existing checkpoints taken under the old
 * Tuple2 element type are NOT compatible (they could not be taken under the
 * default gate anyway).
 */
@DataBean
public class MergingWindowEntry implements Serializable {
    private static final long serialVersionUID = 1L;

    private TimeWindow window;
    private TimeWindow stateWindow;

    public MergingWindowEntry() {
    }

    public MergingWindowEntry(TimeWindow window, TimeWindow stateWindow) {
        this.window = window;
        this.stateWindow = stateWindow;
    }

    public TimeWindow getWindow() {
        return window;
    }

    public void setWindow(TimeWindow window) {
        this.window = window;
    }

    public TimeWindow getStateWindow() {
        return stateWindow;
    }

    public void setStateWindow(TimeWindow stateWindow) {
        this.stateWindow = stateWindow;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MergingWindowEntry)) {
            return false;
        }
        MergingWindowEntry other = (MergingWindowEntry) o;
        return Objects.equals(window, other.window)
                && Objects.equals(stateWindow, other.stateWindow);
    }

    @Override
    public int hashCode() {
        return Objects.hash(window, stateWindow);
    }

    @Override
    public String toString() {
        return "MergingWindowEntry{window=" + window + ", stateWindow=" + stateWindow + "}";
    }
}
