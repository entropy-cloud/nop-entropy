/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

/**
 * The result of the single selection {@link MigrationSelector#select} (plan D1): whether the
 * migration would run, the stable reason token and the full unit decision when one was made.
 *
 * <p>{@link Disposition} tells the {@code migrate} loop what to do without re-interpreting the
 * reason:</p>
 * <ul>
 *   <li>{@link Disposition#EXECUTE}: run the unit;</li>
 *   <li>{@link Disposition#LOOP_SKIP}: the loop-level skip (filter / baseline / out-of-order
 *       {@code fail|ignore}); the loop records the structured summary and continues;</li>
 *   <li>{@link Disposition#UNIT}: the unit decision (D2) is {@code SKIP} or {@code ERROR}; the
 *       unit handler consumes the decision (legacy-checksum warning, typed error, early
 *       return) exactly as before.</li>
 * </ul>
 */
public final class MigrationSelection {

    /** What the caller does with this selection. */
    public enum Disposition {
        EXECUTE,
        LOOP_SKIP,
        UNIT
    }

    private final boolean selected;
    private final MigrationDecisionReason reason;
    private final MigrationUnitDecision decision;
    private final Disposition disposition;

    MigrationSelection(boolean selected, MigrationDecisionReason reason,
                       MigrationUnitDecision decision, Disposition disposition) {
        this.selected = selected;
        this.reason = reason;
        this.decision = decision;
        this.disposition = disposition;
    }

    public boolean isSelected() {
        return selected;
    }

    public MigrationDecisionReason getReason() {
        return reason;
    }

    /** The unit decision, or {@code null} when the selection stopped at the loop filters. */
    public MigrationUnitDecision getDecision() {
        return decision;
    }

    public Disposition getDisposition() {
        return disposition;
    }

    public boolean isLoopSkip() {
        return disposition == Disposition.LOOP_SKIP;
    }

    @Override
    public String toString() {
        return (selected ? "SELECTED" : "NOT_SELECTED") + "(" + reason + ")"
                + (decision == null ? "" : " decision=" + decision);
    }
}
