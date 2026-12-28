/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Aggregate kinds of v1: {@code COUNT | SUM | MIN | MAX}. {@code AVG} is not in v1.
 *
 * <p>Aggregates produce no diagnostics; they are value expressions, and
 * {@code AggregateCompare} is the corresponding boolean form
 * ({@code ai-dev/design/nop-constraint/02-model-semantics.md} section 6.4).</p>
 */
public enum AggregateKind {
    COUNT, SUM, MIN, MAX
}
