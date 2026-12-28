/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Public evaluation outcome axis: the result of evaluating a rule on a value.
 *
 * <p>{@code UNKNOWN} is not {@code false}; no composition may silently degrade it. This axis is a
 * projection of the internal four-valued {@link RuleResult}, see
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 5.1.</p>
 */
public enum EvalOutcome {
    SATISFIED, VIOLATED, UNKNOWN
}
