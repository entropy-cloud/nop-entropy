/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

/**
 * Status of a {@link Selection}: {@code MISSING | NULL | EMPTY | NON_EMPTY}
 * (design {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 2).
 */
public enum SelectionStatus {
    MISSING, NULL, EMPTY, NON_EMPTY;

    /**
     * True when the selection has no usable collection at all (missing reference or null value);
     * {@code ForEach} and quantifiers apply different policies to this case.
     */
    public boolean isAbsentCollection() {
        return this == MISSING || this == NULL;
    }
}
