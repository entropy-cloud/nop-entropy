/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.spi;

/**
 * Resolves logical property names, aliases and computed attributes during constraint evaluation
 * (design {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 2.1). It only answers
 * value questions for a given target; it never defines types. Declared derived properties from the
 * {@code ConstraintModel} always take precedence over this resolver; the resolver is consulted only
 * when no declaration exists for the name.
 */
public interface IPropertyResolver {

    /**
     * True when this resolver can provide a value for the named property on the given target. A
     * {@code true} answer does not guarantee a non-null result; {@code resolve} may return null.
     */
    boolean canResolve(Object target, String name);

    /**
     * Resolves the named property value on the given target. Returns {@code null} when the logical
     * value is null; the engine wraps the answer as a null value, while {@code canResolve} returning
     * {@code false} maps to a missing value.
     */
    Object resolve(Object target, String name);
}
