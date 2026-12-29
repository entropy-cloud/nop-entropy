/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable result of a projection evaluation (roadmap WI9): the DTO value tree (one entry per
 * declared pure field) plus the provenance side-map. The value map is the artifact a
 * {@code ConstraintModel} can validate against the projection's {@code targetType}.
 */
public final class ProjectionResult {

    private final Map<String, Object> values;
    private final Map<String, ProjectionProvenance> provenance;

    ProjectionResult(Map<String, Object> values, Map<String, ProjectionProvenance> provenance) {
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        this.provenance = Collections.unmodifiableMap(new LinkedHashMap<>(provenance));
    }

    /**
     * The projected DTO value tree; immutable.
     */
    public Map<String, Object> values() {
        return values;
    }

    /**
     * The provenance side-map: DTO field name to (fieldName, sourcePath); immutable.
     */
    public Map<String, ProjectionProvenance> provenance() {
        return provenance;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ProjectionResult other))
            return false;
        return values.equals(other.values) && provenance.equals(other.provenance);
    }

    @Override
    public int hashCode() {
        return values.hashCode() * 31 + provenance.hashCode();
    }

    @Override
    public String toString() {
        return "ProjectionResult[values=" + values + ", provenance=" + provenance + "]";
    }
}
