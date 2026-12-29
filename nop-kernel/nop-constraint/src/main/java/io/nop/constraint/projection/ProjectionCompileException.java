/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.core.ConstraintCompileError;

import java.util.List;

/**
 * Thrown by {@link ProjectionModelCompiler#compile} when a projection model fails validation:
 * fail-fast semantics with the FIRST collected error, mirroring
 * {@code io.nop.constraint.core.ConstraintCompileException}.
 */
public class ProjectionCompileException extends RuntimeException {

    private final ConstraintCompileError error;
    private final List<ConstraintCompileError> errors;

    public ProjectionCompileException(ConstraintCompileError error, List<ConstraintCompileError> errors) {
        super(error == null ? "projection compile failed" : error.toString());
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
