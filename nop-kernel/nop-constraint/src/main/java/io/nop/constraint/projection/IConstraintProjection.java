/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import java.util.Map;

/**
 * Optional DTO projection surface (design
 * {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 3): computes a DTO
 * value tree from a source object tree.
 *
 * <p>Implementation contract (roadmap WI9): pure, deterministic and read-only. No hidden state, no
 * {@code ThreadLocal}s, no external service calls, no mutation of the source objects (including
 * nested objects). Equal inputs always produce equal results. Non-pure/unsupported field
 * expressions fail explicitly with an exception carrying an English message — the evaluator never
 * silently produces values for computations outside the conservative subset.</p>
 */
public interface IConstraintProjection {

    /**
     * The canonical projection plan this evaluator executes.
     */
    ProjectionModel model();

    /**
     * Computes the DTO value tree for the given source object. The returned value map contains one
     * entry per declared pure field; the provenance side-map carries the (fieldName, sourcePath)
     * pair of every field. The source object and its nested objects are never modified.
     *
     * @param source the source object tree ({@code $this} of every field expression)
     * @param params evaluation parameter values overriding the plan's declared defaults
     * @return the immutable projection result
     * @throws ProjectionEvalException when a field expression is non-pure or unsupported
     */
    ProjectionResult evaluate(Object source, Map<String, Object> params);
}
