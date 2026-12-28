/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.ValueExpr;

import java.util.Optional;

/**
 * Lowering context handed to every {@link LoweringRule}: access to the compiled model (for
 * {@code Ref} set resolution), the reference-cycle guard, and the registry-mediated child
 * lowering entry points (so custom registries override child lowering too).
 */
public interface LoweringContext {

    /**
     * The compiled canonical model this lowering runs against.
     */
    ConstraintModel model();

    /**
     * Finds a named constraint set of the model; empty when the set id is unknown.
     */
    Optional<ConstraintSet> findSet(String setId);

    /**
     * Enters a constraint set during inlining; returns false when the set is already being
     * lowered (reference cycle).
     */
    boolean enterRef(String setId);

    /**
     * Leaves a constraint set after its body was inlined.
     */
    void exitRef(String setId);

    /**
     * The data path of the current focus (e.g. {@code $this}, {@code items[].sku}).
     */
    String focusPath();

    /**
     * Enters a focus path for the duration of a body lowering and returns the previous path.
     */
    String pushFocusPath(String path);

    /**
     * Registry-mediated total lowering entry points; unknown kinds fail fast.
     */
    LoweringResult lower(ConstraintRule node);

    LoweringResult lower(BoolExpr node);

    LoweringResult lower(ValueExpr node);

    LoweringResult lower(CollectionCheckSpec node);

    /**
     * Built-in total semantic dispatch by node type (no registry mediation); this is what the
     * default registry rules delegate to, so that custom rules override child lowering instead of
     * recursing into themselves.
     */
    LoweringResult lowerNode(Object node);
}
