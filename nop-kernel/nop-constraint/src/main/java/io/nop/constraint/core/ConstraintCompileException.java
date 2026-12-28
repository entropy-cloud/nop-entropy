/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import java.util.List;

/**
 * Thrown by {@link ConstraintModelCompiler#compile} when a constraint model fails validation:
 * fail-fast semantics with the FIRST collected error, in line with Nop xdef validation. The full
 * collected error list (filled by the compiler-internal collector, used by tests) is available via
 * {@link #getErrors()}.
 */
public class ConstraintCompileException extends RuntimeException {

    private final ConstraintCompileError error;
    private final List<ConstraintCompileError> errors;

    public ConstraintCompileException(ConstraintCompileError error, List<ConstraintCompileError> errors) {
        super(error == null ? "constraint compile failed" : error.toString());
        this.error = error;
        this.errors = errors == null ? List.of() : List.copyOf(errors);
    }

    /**
     * The first collected error (the fail-fast error).
     */
    public ConstraintCompileError getError() {
        return error;
    }

    /**
     * All errors collected by the compiler-internal validation pass.
     */
    public List<ConstraintCompileError> getErrors() {
        return errors;
    }
}
