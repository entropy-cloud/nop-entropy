/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.util.Guard;
import io.nop.constraint.core.proof.TraceIndex;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The unique canonical constraint plan: target type, schema reference, params, fact declarations,
 * derived properties, constraint sets, root rule and source origin.
 *
 * <p>Immutable and thread-safe; runtime and proof adapters consume only this type. It is produced
 * exclusively by the compiler (roadmap WI2) from a {@link ConstraintModelDraft}; the constructor and
 * factory are package-private so no external caller can build a canonical plan directly.
 * See {@code ai-dev/design/nop-constraint/01-architecture-baseline.md} section 2.</p>
 */
public final class ConstraintModel {

    private final String targetType;
    private final String schema;
    private final Map<String, Object> params;
    private final List<ConstraintFactDecl> factDeclarations;
    private final List<ConstraintDerivedProperty> derivedProperties;
    private final List<ConstraintSet> constraintSets;
    private final ConstraintRule rootRule;
    private final SourceRef source;
    // WI8 traceability: compiler-produced node -> (obligationId, Origin) map. Identity-based, so
    // it is deliberately EXCLUDED from equals/hashCode/toString (value equality of two compiled
    // models must not depend on instance identity of the trace).
    private final TraceIndex traceIndex;

    ConstraintModel(String targetType, String schema, Map<String, Object> params,
                    List<ConstraintFactDecl> factDeclarations,
                    List<ConstraintDerivedProperty> derivedProperties,
                    List<ConstraintSet> constraintSets, ConstraintRule rootRule, SourceRef source,
                    TraceIndex traceIndex) {
        this.targetType = Guard.notNull(targetType, "targetType");
        this.schema = schema;
        this.params = ConstraintSet.copyMap(params);
        this.factDeclarations = List.copyOf(Guard.notNull(factDeclarations, "factDeclarations"));
        this.derivedProperties = List.copyOf(Guard.notNull(derivedProperties, "derivedProperties"));
        this.constraintSets = List.copyOf(Guard.notNull(constraintSets, "constraintSets"));
        this.rootRule = Guard.notNull(rootRule, "rootRule");
        this.source = Guard.notNull(source, "source");
        this.traceIndex = traceIndex == null ? TraceIndex.empty() : traceIndex;
    }

    static ConstraintModel of(String targetType, String schema, Map<String, Object> params,
                              List<ConstraintFactDecl> factDeclarations,
                              List<ConstraintDerivedProperty> derivedProperties,
                              List<ConstraintSet> constraintSets, ConstraintRule rootRule, SourceRef source) {
        return new ConstraintModel(targetType, schema, params, factDeclarations, derivedProperties,
                constraintSets, rootRule, source, TraceIndex.empty());
    }

    /**
     * WI8 compiler seam: returns a copy of this model carrying the given trace index. Used only
     * by {@link ConstraintModels#withTrace(ConstraintModel, TraceIndex)} right after the
     * compiler's canonical assembly; the trace is reachable from the model alone because
     * {@code ConstraintEngine.validate(value, model, context)} has no other handle.
     */
    ConstraintModel withTraceIndex(TraceIndex traceIndex) {
        return new ConstraintModel(targetType, schema, params, factDeclarations, derivedProperties,
                constraintSets, rootRule, source,
                traceIndex == null ? TraceIndex.empty() : traceIndex);
    }

    public String targetType() {
        return targetType;
    }

    public String schema() {
        return schema;
    }

    public Map<String, Object> params() {
        return params;
    }

    public List<ConstraintFactDecl> factDeclarations() {
        return factDeclarations;
    }

    public List<ConstraintDerivedProperty> derivedProperties() {
        return derivedProperties;
    }

    public List<ConstraintSet> constraintSets() {
        return constraintSets;
    }

    public ConstraintRule rootRule() {
        return rootRule;
    }

    public SourceRef source() {
        return source;
    }

    /**
     * The compiler-produced traceability index (never null; empty for models assembled outside
     * the compiler). Maps model nodes to their stable {@code obligationId} and {@code Origin}
     * chain by node identity.
     */
    public TraceIndex traceIndex() {
        return traceIndex;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o)
            return true;
        if (!(o instanceof ConstraintModel))
            return false;
        ConstraintModel other = (ConstraintModel) o;
        return targetType.equals(other.targetType) && Objects.equals(schema, other.schema)
                && params.equals(other.params) && factDeclarations.equals(other.factDeclarations)
                && derivedProperties.equals(other.derivedProperties) && constraintSets.equals(other.constraintSets)
                && rootRule.equals(other.rootRule) && source.equals(other.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(targetType, schema, params, factDeclarations, derivedProperties,
                constraintSets, rootRule, source);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("ConstraintModel[targetType=");
        sb.append(targetType).append(", schema=").append(schema).append(", sets=").append(constraintSets.size())
                .append(", facts=").append(factDeclarations.size()).append(']');
        return sb.toString();
    }
}
