/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

/**
 * Module-local structured projection compile error codes, in the style of
 * {@code io.nop.constraint.core.ConstraintCompileError} (roadmap WI9). Codes are module-local
 * string constants; no platform ErrorCode registry entry is required.
 */
public final class ProjectionCompileError {

    private ProjectionCompileError() {
    }

    public static final String MODEL_TYPE_MISSING = "PROJECTION_MODEL_TYPE_MISSING";
    public static final String FIELD_NAME_MISSING = "PROJECTION_FIELD_NAME_MISSING";
    public static final String FIELD_EXPR_MISSING = "PROJECTION_FIELD_EXPR_MISSING";
    public static final String FIELD_DUPLICATE = "PROJECTION_FIELD_DUPLICATE";
    public static final String PARAM_DUPLICATE = "PROJECTION_PARAM_DUPLICATE";
    public static final String PARAM_NAME_MISSING = "PROJECTION_PARAM_NAME_MISSING";
    public static final String VAR_UNKNOWN = "PROJECTION_VAR_UNKNOWN";
}
