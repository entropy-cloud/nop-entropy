/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Objects;

/**
 * Result of evaluating a constraint model on a value: the public {@link EvalOutcome} and
 * reason-carrying {@link Applicability} axes (both projections of {@link RuleResult}), diagnostics
 * and summary.
 *
 * <p>{@link #isValid()} is {@code outcome == SATISFIED}: {@code NOT_APPLICABLE} is accepted, and
 * {@code UNKNOWN} is not valid. See {@code ai-dev/design/nop-constraint/02-model-semantics.md}
 * section 5.1.</p>
 */
public final class ConstraintResult {

    private final EvalOutcome outcome;
    private final Applicability applicability;
    private final List<ConstraintDiagnostic> diagnostics;
    private final String summary;

    ConstraintResult(EvalOutcome outcome, Applicability applicability,
                     List<ConstraintDiagnostic> diagnostics, String summary) {
        this.outcome = Guard.notNull(outcome, "outcome");
        this.applicability = Guard.notNull(applicability, "applicability");
        this.diagnostics = List.copyOf(Guard.notNull(diagnostics, "diagnostics"));
        this.summary = summary;
    }

    static ConstraintResult of(EvalOutcome outcome, Applicability applicability,
                               List<ConstraintDiagnostic> diagnostics, String summary) {
        return new ConstraintResult(outcome, applicability, diagnostics, summary);
    }

    /**
     * Builds a result by projecting an internal {@link RuleResult} onto both public axes.
     */
    static ConstraintResult of(RuleResult ruleResult, List<ConstraintDiagnostic> diagnostics, String summary) {
        Guard.notNull(ruleResult, "ruleResult");
        return of(ruleResult.toEvalOutcome(), ruleResult.toApplicability(), diagnostics, summary);
    }

    public EvalOutcome outcome() {
        return outcome;
    }

    public Applicability applicability() {
        return applicability;
    }

    public List<ConstraintDiagnostic> diagnostics() {
        return diagnostics;
    }

    public String summary() {
        return summary;
    }

    public boolean isValid() {
        return outcome == EvalOutcome.SATISFIED;
    }

    public boolean isApplicable() {
        return applicability.kind() == ApplicabilityKind.APPLICABLE;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintResult))
            return false;
        ConstraintResult other = (ConstraintResult) o;
        return outcome == other.outcome && applicability.equals(other.applicability)
                && diagnostics.equals(other.diagnostics) && Objects.equals(summary, other.summary);
    }

    @Override
    public int hashCode() {
        return Objects.hash(outcome, applicability, diagnostics, summary);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintResult[outcome=");
        sb.append(outcome).append(", applicability=").append(applicability)
                .append(", diagnostics=").append(diagnostics.size()).append(']');
        return sb.toString();
    }
}
