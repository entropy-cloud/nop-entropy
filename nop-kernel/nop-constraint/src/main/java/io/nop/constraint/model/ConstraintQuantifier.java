/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Objects;

/**
 * Boolean quantifier node: {@code {kind, domain, elementVar, elementType, body}}.
 *
 * <p>It is a boolean expression and produces no diagnostics; element-level diagnostics need the
 * rule-level {@code ForEach}. Both bind element variables, but neither is a projection of the
 * other. See {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 2.3.</p>
 */
public final class ConstraintQuantifier {

    private final QuantifierKind kind;
    private final ValueExpr domain;
    private final String elementVar;
    private final TypeRef elementType;
    private final BoolExpr body;

    ConstraintQuantifier(QuantifierKind kind, ValueExpr domain, String elementVar,
                         TypeRef elementType, BoolExpr body) {
        this.kind = Guard.notNull(kind, "kind");
        this.domain = Guard.notNull(domain, "domain");
        this.elementVar = Guard.notNull(elementVar, "elementVar");
        this.elementType = Guard.notNull(elementType, "elementType");
        this.body = Guard.notNull(body, "body");
    }

    static ConstraintQuantifier of(QuantifierKind kind, ValueExpr domain, String elementVar,
                                   TypeRef elementType, BoolExpr body) {
        return new ConstraintQuantifier(kind, domain, elementVar, elementType, body);
    }

    public QuantifierKind kind() {
        return kind;
    }

    public ValueExpr domain() {
        return domain;
    }

    public String elementVar() {
        return elementVar;
    }

    public TypeRef elementType() {
        return elementType;
    }

    public BoolExpr body() {
        return body;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintQuantifier))
            return false;
        ConstraintQuantifier other = (ConstraintQuantifier) o;
        return kind == other.kind && domain.equals(other.domain) && elementVar.equals(other.elementVar)
                && elementType.equals(other.elementType) && body.equals(other.body);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, domain, elementVar, elementType, body);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintQuantifier[kind=");
        sb.append(kind).append(", elementVar=").append(elementVar).append(", elementType=").append(elementType)
                .append(']');
        return sb.toString();
    }
}
