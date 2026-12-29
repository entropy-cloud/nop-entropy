/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Result of a proof check for one obligation (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6).
 *
 * <p>WI8 freezes the field positions and delivers the skeleton: {@code witness} stays null until
 * WI7 constructs witnesses, {@code branchStatuses}/{@code assumptions}/{@code bounds} stay empty
 * until WI7 populates them, and {@code UNPROVABLE} reasons travel through
 * {@link UnprovableReason} in WI6 lowering. The field names are frozen for the WI11 conformance
 * suite (plan 2702, Non-Blocking Follow-ups).</p>
 *
 * <p>Immutable; all collection components are defensively copied.</p>
 */
public record ProofResult(CheckVerdict verdict, Witness witness, String obligationId, Origin origin,
                          List<BranchStatus> branchStatuses, Map<String, Object> assumptions,
                          List<String> bounds, String engine, String engineVersion,
                          UnprovableReason reason) {

    /** Engine identifier written into every proof result produced by this module. */
    public static final String DEFAULT_ENGINE = "nop-constraint";

    /** Engine version written into every proof result produced by this module. */
    public static final String DEFAULT_ENGINE_VERSION = "1.0";

    public ProofResult {
        if (verdict == null)
            throw new IllegalArgumentException("verdict must not be null");
        branchStatuses = branchStatuses == null ? List.of() : List.copyOf(branchStatuses);
        assumptions = assumptions == null ? Map.of()
                : Map.copyOf(new LinkedHashMap<>(assumptions));
        bounds = bounds == null ? List.of() : List.copyOf(bounds);
    }

    public ProofResult(CheckVerdict verdict, String obligationId, Origin origin) {
        this(verdict, null, obligationId, origin, List.of(), Map.of(), List.of(),
                DEFAULT_ENGINE, DEFAULT_ENGINE_VERSION, null);
    }

    /**
     * The WI7 convenience constructor for fully recorded results; {@code reason} is non-null only
     * for {@code UNPROVABLE} verdicts.
     */
    public ProofResult(CheckVerdict verdict, Witness witness, String obligationId, Origin origin,
                       List<BranchStatus> branchStatuses, Map<String, Object> assumptions,
                       List<String> bounds) {
        this(verdict, witness, obligationId, origin, branchStatuses, assumptions, bounds,
                DEFAULT_ENGINE, DEFAULT_ENGINE_VERSION,
                verdict == CheckVerdict.UNPROVABLE ? UnprovableReason.ENGINE_ERROR : null);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ProofResult other))
            return false;
        return verdict == other.verdict && Objects.equals(witness, other.witness)
                && Objects.equals(obligationId, other.obligationId) && Objects.equals(origin, other.origin)
                && branchStatuses.equals(other.branchStatuses) && assumptions.equals(other.assumptions)
                && bounds.equals(other.bounds) && engine.equals(other.engine)
                && engineVersion.equals(other.engineVersion) && reason == other.reason;
    }

    @Override
    public int hashCode() {
        return Objects.hash(verdict, witness, obligationId, origin, branchStatuses, assumptions,
                bounds, engine, engineVersion, reason);
    }

    @Override
    public String toString() {
        return "ProofResult[verdict=" + verdict + ", obligationId=" + obligationId + ", origin="
                + origin + ", branches=" + branchStatuses.size() + "]";
    }
}
