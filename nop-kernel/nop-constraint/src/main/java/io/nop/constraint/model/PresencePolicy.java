/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Presence policy: {@code EXISTS | NOT_NULL | NOT_BLANK | NOT_EMPTY}.
 *
 * <p>{@code Missing}, {@code Null}, blank and empty are distinct concepts
 * ({@code ai-dev/design/nop-constraint/02-model-semantics.md} section 4.3).</p>
 */
public enum PresencePolicy {
    EXISTS, NOT_NULL, NOT_BLANK, NOT_EMPTY
}
