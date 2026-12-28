/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Objects;

/**
 * Declared derived property: a pure, deterministic, typed value definition.
 *
 * <p>{@code opaque=true} (or undeclared computed properties) return {@code UNPROVABLE} in proof;
 * a declared {@code expr} is inlined by proof. This is a value definition, not a type definition;
 * XMeta stays the only type owner. See {@code ai-dev/design/nop-constraint/02-model-semantics.md}
 * section 4.4.</p>
 */
public final class ConstraintDerivedProperty {

    private final String name;
    private final TypeRef sourceType;
    private final TypeRef resultType;
    private final ValueExpr expr;
    private final List<String> dependencies;
    private final boolean opaque;

    ConstraintDerivedProperty(String name, TypeRef sourceType, TypeRef resultType, ValueExpr expr,
                              List<String> dependencies, boolean opaque) {
        this.name = Guard.notNull(name, "name");
        this.sourceType = Guard.notNull(sourceType, "sourceType");
        this.resultType = Guard.notNull(resultType, "resultType");
        this.expr = expr;
        this.dependencies = List.copyOf(Guard.notNull(dependencies, "dependencies"));
        this.opaque = opaque;
    }

    static ConstraintDerivedProperty of(String name, TypeRef sourceType, TypeRef resultType, ValueExpr expr,
                                        List<String> dependencies, boolean opaque) {
        return new ConstraintDerivedProperty(name, sourceType, resultType, expr, dependencies, opaque);
    }

    public String name() {
        return name;
    }

    public TypeRef sourceType() {
        return sourceType;
    }

    public TypeRef resultType() {
        return resultType;
    }

    public ValueExpr expr() {
        return expr;
    }

    public List<String> dependencies() {
        return dependencies;
    }

    public boolean opaque() {
        return opaque;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintDerivedProperty))
            return false;
        ConstraintDerivedProperty other = (ConstraintDerivedProperty) o;
        return name.equals(other.name) && sourceType.equals(other.sourceType) && resultType.equals(other.resultType)
                && Objects.equals(expr, other.expr) && dependencies.equals(other.dependencies)
                && opaque == other.opaque;
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, sourceType, resultType, expr, dependencies, opaque);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintDerivedProperty[name=");
        sb.append(name).append(", resultType=").append(resultType).append(", opaque=").append(opaque)
                .append(']');
        return sb.toString();
    }
}
