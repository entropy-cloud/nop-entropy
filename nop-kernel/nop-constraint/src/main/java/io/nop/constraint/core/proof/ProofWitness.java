/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.SourceRef;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The concrete {@link Witness} of the reference proof adapter (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6): the ground value,
 * the complete variable assignment (model/context params plus quantifier/{@code ForEach} element
 * variables), the stable obligation id, the runtime data path, the source ref of the owning origin,
 * the per-branch statuses of a composite violation and the nested causes that must all replay.
 *
 * <p>This is the sole {@link Witness} implementation in v1: the WI8 marker interface stays the
 * type contract of {@link BranchStatus} and {@link ProofResult}, and this record fills it without
 * changing the field positions frozen by WI8.</p>
 *
 * <p>Common-witness equality is equality of the <em>complete</em> assignment: two witnesses on the
 * same ground value but different params or element variables are different witnesses (design
 * section 5). Immutable; every collection component is defensively copied.</p>
 */
public record ProofWitness(Object groundValue, Map<String, Object> assignment, String obligationId,
                           DataPath dataPath, SourceRef source, List<BranchStatus> branchStatuses,
                           List<Witness> causes) implements Witness {

    public ProofWitness {
        if (groundValue == null)
            throw new IllegalArgumentException("groundValue must not be null");
        // null-tolerant copy: quantifier element bindings may be null values
        Map<String, Object> copied = new java.util.LinkedHashMap<>();
        if (assignment != null)
            copied.putAll(assignment);
        assignment = java.util.Collections.unmodifiableMap(copied);
        branchStatuses = branchStatuses == null ? List.of() : List.copyOf(branchStatuses);
        causes = causes == null ? List.of() : List.copyOf(causes);
    }

    /**
     * A leaf witness: ground value, assignment, obligation id and data path; no branch statuses
     * and no causes.
     */
    public static ProofWitness leaf(Object groundValue, Map<String, Object> assignment,
                                    String obligationId, DataPath dataPath, SourceRef source) {
        return new ProofWitness(groundValue, assignment, obligationId, dataPath, source, List.of(),
                List.of());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ProofWitness other))
            return false;
        return groundValue.equals(other.groundValue) && assignment.equals(other.assignment)
                && Objects.equals(obligationId, other.obligationId)
                && Objects.equals(dataPath, other.dataPath) && Objects.equals(source, other.source)
                && branchStatuses.equals(other.branchStatuses) && causes.equals(other.causes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(groundValue, assignment, obligationId, dataPath, source, branchStatuses,
                causes);
    }

    @Override
    public String toString() {
        return "ProofWitness[obligationId=" + obligationId + ", dataPath=" + dataPath + ", assignment="
                + assignment.keySet() + ", causes=" + causes.size() + "]";
    }
}
