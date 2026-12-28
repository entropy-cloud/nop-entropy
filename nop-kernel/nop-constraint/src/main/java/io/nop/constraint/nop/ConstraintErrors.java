/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.nop;

/**
 * Stable runtime error codes of the constraint validation adapter (design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 3.4). Codes are
 * machine-matching identifiers; the {@code nop.err.constraint.*} message keys are the authoritative
 * i18n keys for the {@code description} of the mapped {@code ErrorBean} and double as the template
 * fallback when no message is registered. The two are independent fields and may differ.
 *
 * <p>English translations live in {@code _vfs/i18n/en/nop-constraint-errors.i18n.yaml}.</p>
 */
public final class ConstraintErrors {

    /**
     * Fail-closed violation synthesized by the adapter when the evaluation outcome is UNKNOWN and
     * the context uses {@code UnknownPolicy.FAIL_CLOSED}.
     */
    public static final String ERR_CONSTRAINT_UNKNOWN = "ERR_CONSTRAINT_UNKNOWN";

    /**
     * Value shape does not match the declared subject type.
     */
    public static final String ERR_CONSTRAINT_TYPE = "ERR_CONSTRAINT_TYPE";

    /**
     * A {@code Ref} to a registered constraint set failed.
     */
    public static final String ERR_CONSTRAINT_REF = "ERR_CONSTRAINT_REF";

    /**
     * A required value is missing.
     */
    public static final String ERR_CONSTRAINT_REQUIRED = "ERR_CONSTRAINT_REQUIRED";

    /**
     * A uniqueness constraint over a collection was violated.
     */
    public static final String ERR_CONSTRAINT_UNIQUE = "ERR_CONSTRAINT_UNIQUE";

    /**
     * A collection size constraint was violated.
     */
    public static final String ERR_CONSTRAINT_SIZE = "ERR_CONSTRAINT_SIZE";

    /**
     * A sort-order constraint over a collection was violated.
     */
    public static final String ERR_CONSTRAINT_SORTED = "ERR_CONSTRAINT_SORTED";

    /**
     * A case-policy (string case) constraint was violated.
     */
    public static final String ERR_CONSTRAINT_CASE = "ERR_CONSTRAINT_CASE";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_UNKNOWN}; authoritative key for the description.
     */
    public static final String MESSAGE_UNKNOWN = "nop.err.constraint.unknown";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_TYPE}.
     */
    public static final String MESSAGE_TYPE = "nop.err.constraint.type";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_REF}.
     */
    public static final String MESSAGE_REF = "nop.err.constraint.ref";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_REQUIRED}.
     */
    public static final String MESSAGE_REQUIRED = "nop.err.constraint.required";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_UNIQUE}.
     */
    public static final String MESSAGE_UNIQUE = "nop.err.constraint.unique";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_SIZE}.
     */
    public static final String MESSAGE_SIZE = "nop.err.constraint.size";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_SORTED}.
     */
    public static final String MESSAGE_SORTED = "nop.err.constraint.sorted";

    /**
     * i18n message key for {@link #ERR_CONSTRAINT_CASE}.
     */
    public static final String MESSAGE_CASE = "nop.err.constraint.case";

    /**
     * Obligation id assigned to the synthesized UNKNOWN violation so the diagnostic participates in
     * the deterministic ordering and dedup key {@code (obligationId, dataPath, code)}.
     */
    public static final String OBLIGATION_UNKNOWN = "unknown";

    private ConstraintErrors() {
    }
}
