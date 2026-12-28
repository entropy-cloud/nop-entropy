/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.Guard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mutable, freezable draft of a constraint plan, produced by the {@link ConstraintModelBuilder}.
 *
 * <p>This is NOT the canonical plan: it directly holds canonical AST node types (built through the
 * package-private factories) and must be validated by the compiler (roadmap WI2) before a
 * {@link ConstraintModel} can exist. Mutating an operation on a frozen draft throws
 * {@link NopException}; getters always return unmodifiable snapshots, so a frozen draft is
 * effectively immutable. See {@code ai-dev/design/nop-constraint/01-architecture-baseline.md}
 * section 2.</p>
 */
public class ConstraintModelDraft {

    private String targetType;
    private String schema;
    private SourceRef source;
    private ConstraintRule rootRule;
    private boolean frozen;

    private final Map<String, Object> params = new LinkedHashMap<>();
    private final List<ConstraintFactDecl> factDeclarations = new ArrayList<>();
    private final List<ConstraintDerivedProperty> derivedProperties = new ArrayList<>();
    private final List<ConstraintSet> constraintSets = new ArrayList<>();

    public void freeze(boolean frozen) {
        this.frozen = frozen;
    }

    public boolean isFrozen() {
        return frozen;
    }

    private void checkMutable() {
        if (frozen)
            throw new NopException("nop-constraint:model-draft-frozen", null, false, false)
                    .description("ConstraintModelDraft is frozen and cannot be modified");
    }

    public String getTargetType() {
        return targetType;
    }

    public void setTargetType(String targetType) {
        checkMutable();
        this.targetType = Guard.notNull(targetType, "targetType");
    }

    public String getSchema() {
        return schema;
    }

    public void setSchema(String schema) {
        checkMutable();
        this.schema = Guard.notNull(schema, "schema");
    }

    public SourceRef getSource() {
        return source;
    }

    public void setSource(SourceRef source) {
        checkMutable();
        this.source = Guard.notNull(source, "source");
    }

    public ConstraintRule getRootRule() {
        return rootRule;
    }

    public void setRootRule(ConstraintRule rootRule) {
        checkMutable();
        this.rootRule = Guard.notNull(rootRule, "rootRule");
    }

    public Map<String, Object> getParams() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    public void putParam(String name, Object value) {
        checkMutable();
        this.params.put(Guard.notNull(name, "name"), value);
    }

    public List<ConstraintFactDecl> getFactDeclarations() {
        return Collections.unmodifiableList(new ArrayList<>(factDeclarations));
    }

    public void addFactDeclaration(ConstraintFactDecl factDecl) {
        checkMutable();
        this.factDeclarations.add(Guard.notNull(factDecl, "factDecl"));
    }

    public List<ConstraintDerivedProperty> getDerivedProperties() {
        return Collections.unmodifiableList(new ArrayList<>(derivedProperties));
    }

    public void addDerivedProperty(ConstraintDerivedProperty derivedProperty) {
        checkMutable();
        this.derivedProperties.add(Guard.notNull(derivedProperty, "derivedProperty"));
    }

    public List<ConstraintSet> getConstraintSets() {
        return Collections.unmodifiableList(new ArrayList<>(constraintSets));
    }

    public void addConstraintSet(ConstraintSet constraintSet) {
        checkMutable();
        this.constraintSets.add(Guard.notNull(constraintSet, "constraintSet"));
    }
}
