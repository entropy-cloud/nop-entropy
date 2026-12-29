/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.SourceRef;

/**
 * A structured constraint compile error: stable module-local error code, English message, source
 * location and an optional model path (e.g. the constraint set id / rule id where the error was
 * found). Compile errors are static authoring problems — not runtime violations.
 *
 * <p>Error codes are module-local string constants (roadmap WI2); no platform ErrorCode registry
 * entry is required.</p>
 */
public final class ConstraintCompileError {

    // ----- ref resolution -----
    public static final String REF_UNKNOWN_SET = "CONSTRAINT_REF_UNKNOWN_SET";
    public static final String REF_UNKNOWN_ARG = "CONSTRAINT_REF_UNKNOWN_ARG";
    public static final String REF_MISSING_ARG = "CONSTRAINT_REF_MISSING_ARG";
    public static final String REF_CYCLE = "CONSTRAINT_REF_CYCLE";

    // ----- typing / assignability -----
    public static final String SUBJECT_TYPE_MISMATCH = "CONSTRAINT_SUBJECT_TYPE_MISMATCH";
    public static final String EXPR_TYPE_MISMATCH = "CONSTRAINT_EXPR_TYPE_MISMATCH";
    public static final String FOCUS_TARGET_TYPE = "CONSTRAINT_FOCUS_TARGET_TYPE";
    public static final String SELECT_BINDER = "CONSTRAINT_SELECT_BINDER";

    // ----- purity -----
    public static final String NOT_PURITY = "CONSTRAINT_NOT_PURITY";

    // ----- facts -----
    public static final String FACT_UNKNOWN = "CONSTRAINT_FACT_UNKNOWN";
    public static final String FACT_ARG_MISMATCH = "CONSTRAINT_FACT_ARG_MISMATCH";
    public static final String FACT_RESULT_MISMATCH = "CONSTRAINT_FACT_RESULT_MISMATCH";

    // ----- derived properties -----
    public static final String DERIVED_CYCLE = "CONSTRAINT_DERIVED_CYCLE";
    public static final String DERIVED_DEPENDENCY_UNKNOWN = "CONSTRAINT_DERIVED_DEPENDENCY_UNKNOWN";
    public static final String DERIVED_TYPE_MISMATCH = "CONSTRAINT_DERIVED_TYPE_MISMATCH";
    public static final String DERIVED_OPAQUE_ILLEGAL = "CONSTRAINT_DERIVED_OPAQUE_ILLEGAL";
    public static final String DERIVED_VALUE_MISSING = "CONSTRAINT_DERIVED_VALUE_MISSING";

    // ----- aggregates / collection checks -----
    public static final String AGG_FUNC_ILLEGAL = "CONSTRAINT_AGG_FUNC_ILLEGAL";
    public static final String COLLECTION_CHECK_ILLEGAL = "CONSTRAINT_COLLECTION_CHECK_ILLEGAL";
    public static final String FILTER_ILLEGAL = "CONSTRAINT_FILTER_ILLEGAL";

    // ----- rule structure -----
    public static final String CHECK_PREDICATE_COUNT = "CONSTRAINT_CHECK_PREDICATE_COUNT";
    public static final String AUTHORED_METADATA_ILLEGAL = "CONSTRAINT_AUTHORED_METADATA_ILLEGAL";
    public static final String RULE_BODY_COUNT = "CONSTRAINT_RULE_BODY_COUNT";
    public static final String RULE_EMPTY_COMBINATOR = "CONSTRAINT_RULE_EMPTY_COMBINATOR";
    public static final String CASE_ILLEGAL = "CONSTRAINT_CASE_ILLEGAL";
    public static final String CASES_EMPTY = "CONSTRAINT_CASES_EMPTY";
    public static final String LET_ILLEGAL = "CONSTRAINT_LET_ILLEGAL";
    public static final String REF_ILLEGAL = "CONSTRAINT_REF_ILLEGAL";
    public static final String FOCUS_ILLEGAL = "CONSTRAINT_FOCUS_ILLEGAL";
    public static final String FOR_EACH_ILLEGAL = "CONSTRAINT_FOR_EACH_ILLEGAL";
    public static final String RULE_MISPLACED = "CONSTRAINT_RULE_MISPLACED";
    public static final String MODEL_ROOT_RULE = "CONSTRAINT_MODEL_ROOT_RULE";

    // ----- proof lowering registry -----
    public static final String OBLIGATION_COVERAGE = "CONSTRAINT_OBLIGATION_COVERAGE";

    private final String code;
    private final String message;
    private final SourceRef source;
    private final String path;

    public ConstraintCompileError(String code, String message, SourceRef source, String path) {
        if (code == null || code.isEmpty())
            throw new IllegalArgumentException("code must not be empty");
        if (message == null || message.isEmpty())
            throw new IllegalArgumentException("message must not be empty");
        this.code = code;
        this.message = message;
        this.source = source == null ? SourceRef.NONE : source;
        this.path = path;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public SourceRef getSource() {
        return source;
    }

    /**
     * Optional model path of the failing node (set id / rule id chain); null when unknown.
     */
    public String getPath() {
        return path;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintCompileError[").append(code);
        if (path != null)
            sb.append(", path=").append(path);
        sb.append(", source=").append(source.sourcePath()).append(':').append(source.line());
        sb.append("] ").append(message);
        return sb.toString();
    }
}
