/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

/**
 * One registered lowering rule of the {@link ConstraintObligationRegistry}: a total function from
 * a canonical AST node to a {@link LoweringResult}. The node type is the exact sealed-variant
 * class the rule is registered under.
 */
@FunctionalInterface
public interface LoweringRule {

    LoweringResult lower(Object node, LoweringContext context);
}
