/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.ValueExpr;

import java.util.List;
import java.util.Objects;

/**
 * Selection state of a collection-valued proof position (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 2).
 *
 * <p>At lowering time (no runtime values) the status is null: it is bound at proof time. The
 * status is never silently collapsed to an empty sequence &mdash; {@code ForEach} treats
 * {@code MISSING}/{@code NULL} as {@code NOT_APPLICABLE} while quantifiers treat them as an
 * {@code UNPROVABLE} path, and that difference is carried by the obligation constructor
 * ({@code RuleForAll} vs {@code QuantifierForAll}/{@code QuantifierExists}).</p>
 */
public record Selection(ValueExpr collection, SelectionStatus status, List<ValueCarrier> values) {

    public Selection {
        if (collection == null)
            throw new IllegalArgumentException("collection must not be null");
        values = values == null ? List.of() : List.copyOf(values);
    }

    public static Selection unbound(ValueExpr collection) {
        return new Selection(collection, null, List.of());
    }

    public static Selection of(ValueExpr collection, SelectionStatus status, List<ValueCarrier> values) {
        return new Selection(collection, status, values);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof Selection other))
            return false;
        return collection.equals(other.collection) && status == other.status
                && values.equals(other.values);
    }

    @Override
    public int hashCode() {
        return Objects.hash(collection, status, values);
    }

    @Override
    public String toString() {
        return "Selection[collection=" + collection + ", status=" + status + ", values=" + values.size()
                + "]";
    }
}
