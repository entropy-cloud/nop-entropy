/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Policy for missing unique keys: {@code IGNORE | VIOLATION | UNPROVABLE}.
 *
 * <p>{@code VIOLATION} means the missing key itself produces a violation; {@code IGNORE} skips the
 * element; {@code UNPROVABLE} returns unprovable in proof
 * ({@code ai-dev/design/nop-constraint/02-model-semantics.md} section 6.3).</p>
 */
public enum KeyMissingPolicy {
    IGNORE, VIOLATION, UNPROVABLE
}
