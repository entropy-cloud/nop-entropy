/**
 * Copyright (c) 2017-2024 nop Commerce (c) 2025
 */
package io.nop.db.migration;

/**
 * Action taken when a precondition node does not hold (design 02 §八).
 *
 * <p>{@code HALT} is the default when a node declares no {@code onFail}. A container's
 * value is the default inherited by its descendants; it never overrides an explicit
 * value on a descendant. Severity order when several failing nodes contribute:
 * {@code HALT > MARK_RAN > WARN > CONTINUE}.</p>
 */
public enum PreconditionOnFail {
    /**
     * Stop the whole command: do not execute the changeset, do not let
     * {@code failOnError} / fail-fast continue past it.
     */
    HALT,

    /**
     * Keep evaluating; execute the changeset when the root condition holds, and
     * record an INFO diagnostic when it does not.
     */
    CONTINUE,

    /**
     * Do not execute the changeset; record a {@code MARKED_RAN} history row instead.
     * It is a skip, not a failure. Rejected for repeatable migrations.
     */
    MARK_RAN,

    /**
     * Like {@code CONTINUE} but with a WARN diagnostic, so operators can see it.
     */
    WARN;

    /**
     * Effective action of a node: its own declared value wins, otherwise the
     * nearest ancestor container's effective default, otherwise {@code HALT}.
     * A container's value is a default for descendants, never an override of an
     * explicit descendant value.
     *
     * @param own             the node's declared value (may be null)
     * @param inheritedDefault the effective value of the nearest ancestor container
     *                         (may be null when no ancestor declares one)
     */
    public static PreconditionOnFail effective(PreconditionOnFail own, PreconditionOnFail inheritedDefault) {
        if (own != null) {
            return own;
        }
        return inheritedDefault == null ? HALT : inheritedDefault;
    }

    /**
     * Position in the severity total order {@code HALT > MARK_RAN > WARN > CONTINUE}.
     * The action of a failing tree is the highest value among its contributing
     * failures, independent of declaration order.
     */
    public int severity() {
        switch (this) {
            case HALT:
                return 3;
            case MARK_RAN:
                return 2;
            case WARN:
                return 1;
            case CONTINUE:
            default:
                return 0;
        }
    }
}
