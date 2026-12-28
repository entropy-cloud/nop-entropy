/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.api.core.util.Guard;

/**
 * Proof-IR decorator that fills the WI6 {@code obligationId}/{@code origin} placeholders of an
 * obligation with the compiler-assigned trace entry (plan 2702 WI8).
 *
 * <p>Equality and hash code delegate to the wrapped obligation ONLY: the trace metadata is
 * non-semantic identity bookkeeping, so a traced obligation stays equal to its untraced shape and
 * does not disturb obligation-tree comparisons. (Consequently {@code raw.equals(traced)} is false
 * while {@code traced.equals(raw)} is true; consumers must compare traced trees as traced, which
 * the only producer, {@link ProofTracer}, guarantees.)</p>
 */
public record Traced(ConstraintObligation obligation, String obligationId, Origin origin)
        implements ConstraintObligation {

    public Traced {
        Guard.notNull(obligation, "obligation");
        if (obligationId != null && obligationId.isEmpty())
            throw new IllegalArgumentException("obligationId must not be empty when present");
    }

    @Override
    public String obligationId() {
        return obligationId;
    }

    @Override
    public Origin origin() {
        return origin;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Traced other && obligation.equals(other.obligation));
    }

    @Override
    public int hashCode() {
        return obligation.hashCode();
    }

    @Override
    public String toString() {
        return "Traced[" + obligation + ", obligationId=" + obligationId + ", origin=" + origin
                + "]";
    }
}
