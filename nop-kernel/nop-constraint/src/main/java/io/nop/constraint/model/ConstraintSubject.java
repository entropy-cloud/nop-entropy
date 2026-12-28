/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Objects;

/**
 * Description of the focus a rule applies to: subject reference, declared type
 * (see {@link TypeRef#DYNAMIC}) and cardinality.
 *
 * <p>See {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 2.2.</p>
 */
public final class ConstraintSubject {

    private final ConstraintSubjectRef ref;
    private final TypeRef declaredType;
    private final SubjectCardinality cardinality;

    ConstraintSubject(ConstraintSubjectRef ref, TypeRef declaredType, SubjectCardinality cardinality) {
        this.ref = Guard.notNull(ref, "ref");
        this.declaredType = Guard.notNull(declaredType, "declaredType");
        this.cardinality = Guard.notNull(cardinality, "cardinality");
    }

    static ConstraintSubject of(ConstraintSubjectRef ref, TypeRef declaredType, SubjectCardinality cardinality) {
        return new ConstraintSubject(ref, declaredType, cardinality);
    }

    public ConstraintSubjectRef ref() {
        return ref;
    }

    public TypeRef declaredType() {
        return declaredType;
    }

    public SubjectCardinality cardinality() {
        return cardinality;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintSubject))
            return false;
        ConstraintSubject other = (ConstraintSubject) o;
        return ref.equals(other.ref) && declaredType.equals(other.declaredType)
                && cardinality == other.cardinality;
    }

    @Override
    public int hashCode() {
        return Objects.hash(ref, declaredType, cardinality);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintSubject[declaredType=");
        sb.append(declaredType).append(", cardinality=").append(cardinality).append(']');
        return sb.toString();
    }
}
