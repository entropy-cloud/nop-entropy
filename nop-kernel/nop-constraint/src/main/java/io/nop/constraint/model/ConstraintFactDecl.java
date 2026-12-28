/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.List;
import java.util.Objects;

/**
 * Declaration of a fact callable by {@code FactCall}/{@code FactBool}: name, argument types,
 * result type and async flag.
 *
 * <p>{@code FactCall} is the only AST entry to the {@code IFactResolver}; the compiler checks call
 * sites against this declaration. See {@code ai-dev/design/nop-constraint/02-model-semantics.md}
 * section 4.4.</p>
 */
public final class ConstraintFactDecl {

    private final String name;
    private final List<String> argTypes;
    private final TypeRef resultType;
    private final boolean async;

    ConstraintFactDecl(String name, List<String> argTypes, TypeRef resultType, boolean async) {
        this.name = Guard.notNull(name, "name");
        this.argTypes = List.copyOf(Guard.notNull(argTypes, "argTypes"));
        this.resultType = Guard.notNull(resultType, "resultType");
        this.async = async;
    }

    static ConstraintFactDecl of(String name, List<String> argTypes, TypeRef resultType, boolean async) {
        return new ConstraintFactDecl(name, argTypes, resultType, async);
    }

    public String name() {
        return name;
    }

    public List<String> argTypes() {
        return argTypes;
    }

    public TypeRef resultType() {
        return resultType;
    }

    public boolean async() {
        return async;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintFactDecl))
            return false;
        ConstraintFactDecl other = (ConstraintFactDecl) o;
        return name.equals(other.name) && argTypes.equals(other.argTypes) && resultType.equals(other.resultType)
                && async == other.async;
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, argTypes, resultType, async);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintFactDecl[name=");
        sb.append(name).append(", argTypes=").append(argTypes).append(", resultType=").append(resultType)
                .append(", async=").append(async).append(']');
        return sb.toString();
    }
}
