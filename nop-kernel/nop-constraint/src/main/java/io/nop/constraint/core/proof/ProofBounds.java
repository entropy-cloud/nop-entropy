/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.List;

/**
 * Enumeration bounds of a {@link ConstraintProofAdapter#solve} call (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 4). An enumeration
 * that would exceed {@code maxEnumeration} points is answered
 * {@code UNPROVABLE(BOUND_EXCEEDED)}; it is never truncated silently. {@code deadlineMillis} is an
 * epoch deadline; {@code <= 0} disables the deadline and an exceeded deadline answers
 * {@code UNPROVABLE(TIMEOUT)}.
 *
 * <p>Immutable. The {@link #toRecord()} snapshot is written into {@link ProofResult#bounds()} on
 * every solve.</p>
 */
public record ProofBounds(int maxEnumeration, long deadlineMillis) {

    /** Default bounds: up to 10,000 enumerated points, no deadline. */
    public static final ProofBounds DEFAULT = new ProofBounds(10_000, 0);

    public ProofBounds {
        if (maxEnumeration <= 0)
            throw new IllegalArgumentException("maxEnumeration must be positive: " + maxEnumeration);
    }

    public static ProofBounds of(int maxEnumeration, long deadlineMillis) {
        return new ProofBounds(maxEnumeration, deadlineMillis);
    }

    /** The bounds snapshot written into {@link ProofResult#bounds()}. */
    public List<String> toRecord() {
        return List.of("maxEnumeration=" + maxEnumeration, "deadlineMillis=" + deadlineMillis);
    }

    @Override
    public String toString() {
        return "ProofBounds[maxEnumeration=" + maxEnumeration + ", deadlineMillis=" + deadlineMillis
                + "]";
    }
}
