/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.RuleResult;

import java.util.Objects;

/**
 * Per-branch evaluation status of a composite obligation (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6).
 *
 * <p>WI8 delivers the typed record shape only; populating it is WI7 proof-adapter work, so every
 * field position is stable but v1 producers leave the instances unwritten. {@code witness} is null
 * until WI7 (the {@link Witness} marker keeps the slot typed).</p>
 */
public record BranchStatus(String obligationId, Origin origin, RuleResult result, Witness witness) {

    public BranchStatus {
        if (result == null)
            throw new IllegalArgumentException("result must not be null");
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof BranchStatus other))
            return false;
        return Objects.equals(obligationId, other.obligationId) && Objects.equals(origin, other.origin)
                && result == other.result && Objects.equals(witness, other.witness);
    }

    @Override
    public int hashCode() {
        return Objects.hash(obligationId, origin, result, witness);
    }

    @Override
    public String toString() {
        return "BranchStatus[obligationId=" + obligationId + ", origin=" + origin + ", result="
                + result + "]";
    }
}
