/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Internal closed four-valued composition value: {@code SATISFIED | VIOLATED | UNKNOWN | NOT_APPLICABLE}.
 *
 * <p>The public axes {@link EvalOutcome} and {@link Applicability} are projections of this value per
 * the table in {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 5.1.
 * {@code NOT_APPLICABLE} is not a truth value; {@code UNKNOWN} is not {@code false}.
 * The composition table itself is evaluated by the engine (roadmap WI3).</p>
 */
public enum RuleResult {
    SATISFIED, VIOLATED, UNKNOWN, NOT_APPLICABLE;

    /**
     * Projects this result onto the public outcome axis: {@code NOT_APPLICABLE} is accepted as
     * {@code SATISFIED} (no applicable rule), {@code UNKNOWN} stays {@code UNKNOWN}.
     */
    public EvalOutcome toEvalOutcome() {
        return this == NOT_APPLICABLE ? EvalOutcome.SATISFIED : EvalOutcome.valueOf(name());
    }

    /**
     * Projects this result onto the public applicability axis: {@code SATISFIED}/{@code VIOLATED}
     * were evaluated ({@code APPLICABLE}); {@code UNKNOWN} and {@code NOT_APPLICABLE} carry a reason.
     */
    public Applicability toApplicability() {
        return switch (this) {
            case SATISFIED, VIOLATED -> Applicability.APPLICABLE;
            case UNKNOWN -> Applicability.unknown("rule result is UNKNOWN");
            case NOT_APPLICABLE -> Applicability.notApplicable("rule result is NOT_APPLICABLE");
        };
    }
}
