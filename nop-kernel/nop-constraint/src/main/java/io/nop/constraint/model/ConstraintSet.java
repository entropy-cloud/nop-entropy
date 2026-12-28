/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Named, reusable constraint fragment with its expected subject type and params.
 *
 * <p>Applied via {@code Ref}; the v1 ref graph must be acyclic. See
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 7.</p>
 */
public final class ConstraintSet {

    private final String id;
    private final TypeRef subjectType;
    private final Map<String, Object> params;
    private final List<ConstraintRule> rules;

    ConstraintSet(String id, TypeRef subjectType, Map<String, Object> params, List<ConstraintRule> rules) {
        this.id = Guard.notNull(id, "id");
        this.subjectType = Guard.notNull(subjectType, "subjectType");
        this.params = copyMap(params);
        this.rules = List.copyOf(Guard.notNull(rules, "rules"));
    }

    static ConstraintSet of(String id, TypeRef subjectType, Map<String, Object> params,
                            List<ConstraintRule> rules) {
        return new ConstraintSet(id, subjectType, params, rules);
    }

    /**
     * Null-tolerant immutable map copy: set/model param defaults may be null (an absent default),
     * which {@link Map#copyOf} rejects but the canonical plan must still represent.
     */
    static Map<String, Object> copyMap(Map<String, Object> params) {
        Map<String, Object> copy = new LinkedHashMap<>(Guard.notNull(params, "params"));
        return Collections.unmodifiableMap(copy);
    }

    public String id() {
        return id;
    }

    public TypeRef subjectType() {
        return subjectType;
    }

    public Map<String, Object> params() {
        return params;
    }

    public List<ConstraintRule> rules() {
        return rules;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintSet))
            return false;
        ConstraintSet other = (ConstraintSet) o;
        return id.equals(other.id) && subjectType.equals(other.subjectType) && params.equals(other.params)
                && rules.equals(other.rules);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, subjectType, params, rules);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintSet[id=");
        sb.append(id).append(", subjectType=").append(subjectType).append(", rules=").append(rules.size())
                .append(']');
        return sb.toString();
    }
}
