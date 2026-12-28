/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

/**
 * Three-valued verdict of a proof check (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6). Delivered as a WI8
 * skeleton; WI7 proof adapters consume and produce it and must not redefine it.
 */
public enum CheckVerdict {

    /** The check holds for every value in the (bounded) domain. */
    PROVED,

    /** The check fails; a {@code Witness} pinpoints the violating ground value. */
    VIOLATED,

    /** The check cannot be decided (incomplete domain, missing fact, unsupported construct). */
    UNPROVABLE
}
