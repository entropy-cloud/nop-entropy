/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Post-evaluation governance axis: {@code EVALUATED | WAIVED | NOT_REGISTERED}.
 *
 * <p>This is a disposition, not a truth value; {@code WAIVED} does not participate in the boolean
 * algebra of {@code AnyOf}/{@code ExactlyOne}/{@code Not}.</p>
 */
public enum Disposition {
    EVALUATED, WAIVED, NOT_REGISTERED
}
