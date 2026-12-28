/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

/**
 * Role of an {@link Origin} chain entry (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} section 6).
 *
 * <p>{@code PROJECTION} is reserved and unused in v1: projections are a WI9/ConstraintCatalog
 * surface, so no v1 compiler or engine path produces this role. The value exists so the enum shape
 * is frozen for WI9 (asserted by the traceability tests).</p>
 */
public enum OriginRole {

    /** A canonical {@code ConstraintRule} node (including nested combinators and checks). */
    RULE,

    /** A guard expression of {@code When} / {@code Cases} branches. */
    GUARD,

    /** A boolean quantifier expression ({@code ALL} / {@code ANY} / {@code NONE}). */
    QUANTIFIER,

    /** The definition site of a named constraint set. */
    REF_DEFINITION,

    /** A use site of a named constraint set; its parent is the REF_DEFINITION origin. */
    REF_USE,

    /** A rule-level collection check ({@code Size}/{@code Unique}/{@code Sorted}/{@code Distinct}). */
    COLLECTION_CHECK,

    /** A node synthesized by the compiler/lowerer with no authored counterpart. */
    GENERATED,

    /** A declared parameter of a constraint set. */
    PARAM,

    /** A declared external fact. */
    FACT,

    /** A declared derived property. */
    DERIVED,

    /**
     * Reserved for the WI9 projection surface; unused in v1 (no producer exists yet).
     */
    PROJECTION
}
