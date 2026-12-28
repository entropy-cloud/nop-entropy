/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Objects;

/**
 * Parameters of a {@code Sorted} collection check: comparator, direction and null policy.
 *
 * <p>Violation paths are collection paths and params carry the first out-of-order index
 * ({@code ai-dev/design/nop-constraint/02-model-semantics.md} section 6.3).</p>
 */
public final class SortedSpec {

    private final SortComparator comparator;
    private final SortDirection direction;
    private final SortNullPolicy nullPolicy;

    SortedSpec(SortComparator comparator, SortDirection direction, SortNullPolicy nullPolicy) {
        this.comparator = Guard.notNull(comparator, "comparator");
        this.direction = Guard.notNull(direction, "direction");
        this.nullPolicy = Guard.notNull(nullPolicy, "nullPolicy");
    }

    static SortedSpec of(SortComparator comparator, SortDirection direction, SortNullPolicy nullPolicy) {
        return new SortedSpec(comparator, direction, nullPolicy);
    }

    public SortComparator comparator() {
        return comparator;
    }

    public SortDirection direction() {
        return direction;
    }

    public SortNullPolicy nullPolicy() {
        return nullPolicy;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof SortedSpec))
            return false;
        SortedSpec other = (SortedSpec) o;
        return comparator == other.comparator && direction == other.direction && nullPolicy == other.nullPolicy;
    }

    @Override
    public int hashCode() {
        return Objects.hash(comparator, direction, nullPolicy);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("SortedSpec[comparator=");
        sb.append(comparator).append(", direction=").append(direction).append(", nullPolicy=").append(nullPolicy)
                .append(']');
        return sb.toString();
    }
}
