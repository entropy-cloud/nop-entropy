/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import java.util.List;

/**
 * Outcome of evaluating one rule node: the four-valued {@code RuleResult} plus the violation
 * diagnostics produced by this node (already carrying element-level data paths). Violations are
 * attached to the node's result instead of being written into a collector, so combinators can keep
 * them as causes and the engine stays pure.
 */
final class RuleOutcome {

    static final RuleOutcome SATISFIED = new RuleOutcome(io.nop.constraint.model.RuleResult.SATISFIED,
            List.of());
    static final RuleOutcome UNKNOWN = new RuleOutcome(io.nop.constraint.model.RuleResult.UNKNOWN, List.of());
    static final RuleOutcome NOT_APPLICABLE = new RuleOutcome(
            io.nop.constraint.model.RuleResult.NOT_APPLICABLE, List.of());

    final io.nop.constraint.model.RuleResult result;
    final List<io.nop.constraint.model.ConstraintDiagnostic> violations;

    RuleOutcome(io.nop.constraint.model.RuleResult result,
                List<io.nop.constraint.model.ConstraintDiagnostic> violations) {
        this.result = result;
        this.violations = violations;
    }

    static RuleOutcome violated(io.nop.constraint.model.ConstraintDiagnostic violation) {
        return new RuleOutcome(io.nop.constraint.model.RuleResult.VIOLATED, List.of(violation));
    }

    static RuleOutcome violated(List<io.nop.constraint.model.ConstraintDiagnostic> violations) {
        return new RuleOutcome(io.nop.constraint.model.RuleResult.VIOLATED, violations);
    }
}
