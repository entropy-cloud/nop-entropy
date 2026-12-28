/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;

import java.util.Objects;

/**
 * Parameters of a {@code Unique} collection check: optional key expression (null means identity),
 * ignoreNull, keyMissing policy and key equivalence.
 *
 * <p>{@code Unique(key=null)} is equivalent to {@code Distinct}; violation paths are collection
 * paths, not element paths. See {@code ai-dev/design/nop-constraint/02-model-semantics.md}
 * section 6.3.</p>
 */
public final class UniqueSpec {

    private final ValueExpr key;
    private final boolean ignoreNull;
    private final KeyMissingPolicy keyMissing;
    private final KeyEquivalence equivalence;

    UniqueSpec(ValueExpr key, boolean ignoreNull, KeyMissingPolicy keyMissing, KeyEquivalence equivalence) {
        this.key = key;
        this.ignoreNull = ignoreNull;
        this.keyMissing = Guard.notNull(keyMissing, "keyMissing");
        this.equivalence = Guard.notNull(equivalence, "equivalence");
    }

    static UniqueSpec of(ValueExpr key, boolean ignoreNull, KeyMissingPolicy keyMissing,
                         KeyEquivalence equivalence) {
        return new UniqueSpec(key, ignoreNull, keyMissing, equivalence);
    }

    public ValueExpr key() {
        return key;
    }

    public boolean ignoreNull() {
        return ignoreNull;
    }

    public KeyMissingPolicy keyMissing() {
        return keyMissing;
    }

    public KeyEquivalence equivalence() {
        return equivalence;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof UniqueSpec))
            return false;
        UniqueSpec other = (UniqueSpec) o;
        return Objects.equals(key, other.key) && ignoreNull == other.ignoreNull
                && keyMissing == other.keyMissing && equivalence == other.equivalence;
    }

    @Override
    public int hashCode() {
        return Objects.hash(key, ignoreNull, keyMissing, equivalence);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("UniqueSpec[key=");
        sb.append(key).append(", ignoreNull=").append(ignoreNull).append(", keyMissing=").append(keyMissing)
                .append(", equivalence=").append(equivalence).append(']');
        return sb.toString();
    }
}
