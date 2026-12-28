/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

/**
 * Reason-carrying applicability axis: {@code APPLICABLE | NOT_APPLICABLE(reason) | UNKNOWN(reason)}.
 *
 * <p>{@code NOT_APPLICABLE} only means the guard was false, the collection was missing, or the
 * {@code Focus} target was missing; it is not a truth value and not a governance disposition.
 * See {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 5.1.</p>
 */
public record Applicability(ApplicabilityKind kind, String reason) {

    public static final Applicability APPLICABLE = new Applicability(ApplicabilityKind.APPLICABLE, null);

    public Applicability {
        Guard.notNull(kind, "kind");
        if (kind != ApplicabilityKind.APPLICABLE)
            Guard.notNull(reason, "reason");
    }

    public static Applicability notApplicable(String reason) {
        return new Applicability(ApplicabilityKind.NOT_APPLICABLE, reason);
    }

    public static Applicability unknown(String reason) {
        return new Applicability(ApplicabilityKind.UNKNOWN, reason);
    }
}
