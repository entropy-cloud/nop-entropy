/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;

/**
 * Common authoring-surface contract of the constraint DSL DTOs: every node can serialize itself
 * back to an {@link XNode} that re-parses to an equivalent model (toNode round-trip).
 */
public interface ConstraintDslNode {

    /**
     * Serializes this authoring node back to its xdef-bound XML form.
     */
    XNode toNode();
}
