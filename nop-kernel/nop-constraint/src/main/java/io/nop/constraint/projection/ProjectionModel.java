/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.api.core.util.Guard;
import io.nop.constraint.model.SourceRef;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Canonical, immutable projection plan (roadmap WI9): computes a DTO value tree from a source
 * object tree. Produced only by {@link ProjectionModelCompiler}; consumed by
 * {@link ProjectionEvaluator} and the proof-face inliner. Pure, deterministic, read-only — the
 * plan never calls external services and produces no side effects (design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 5).
 */
public final class ProjectionModel {

    private final String sourceType;
    private final String targetType;
    private final Map<String, Object> params;
    private final List<ProjectionField> fields;
    private final SourceRef source;

    ProjectionModel(String sourceType, String targetType, Map<String, Object> params,
                    List<ProjectionField> fields, SourceRef source) {
        this.sourceType = Guard.notEmpty(sourceType, "sourceType");
        this.targetType = Guard.notEmpty(targetType, "targetType");
        this.params = Map.copyOf(params);
        this.fields = List.copyOf(fields);
        this.source = source == null ? SourceRef.NONE : source;
    }

    static ProjectionModel of(String sourceType, String targetType, Map<String, Object> params,
                              List<ProjectionField> fields, SourceRef source) {
        return new ProjectionModel(sourceType, targetType, params, fields, source);
    }

    public String sourceType() {
        return sourceType;
    }

    public String targetType() {
        return targetType;
    }

    /**
     * Declared parameter defaults keyed by param name; immutable. Explicitly provided evaluation
     * params override these defaults.
     */
    public Map<String, Object> params() {
        return params;
    }

    /**
     * The computed DTO fields in canonical (authored) order; immutable.
     */
    public List<ProjectionField> fields() {
        return fields;
    }

    public SourceRef source() {
        return source;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ProjectionModel other))
            return false;
        return sourceType.equals(other.sourceType) && targetType.equals(other.targetType)
                && params.equals(other.params) && fields.equals(other.fields)
                && source.equals(other.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sourceType, targetType, params, fields, source);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ProjectionModel[sourceType=");
        sb.append(sourceType).append(", targetType=").append(targetType)
                .append(", params=").append(params.size())
                .append(", fields=").append(fields.size())
                .append(']');
        return sb.toString();
    }
}
