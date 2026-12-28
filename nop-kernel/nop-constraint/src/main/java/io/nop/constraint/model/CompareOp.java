/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

/**
 * Comparison operators of a {@code Compare} boolean expression. Comparison only; set membership or
 * range sugar is lowered by the compiler (roadmap WI2).
 */
public enum CompareOp {
    EQ, NE, GT, GE, LT, LE
}
