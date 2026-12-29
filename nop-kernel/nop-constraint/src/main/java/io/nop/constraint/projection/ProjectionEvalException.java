/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

/**
 * Thrown by {@link ProjectionEvaluator} when a field expression cannot be evaluated: non-pure or
 * unsupported expression forms (external service calls, non-deterministic functions, unknown
 * syntax) fail explicitly with an English message — the evaluator never silently produces values
 * for computations outside the conservative subset (roadmap WI9).
 */
public class ProjectionEvalException extends RuntimeException {

    public ProjectionEvalException(String message) {
        super(message);
    }

    public ProjectionEvalException(String message, Throwable cause) {
        super(message, cause);
    }
}
