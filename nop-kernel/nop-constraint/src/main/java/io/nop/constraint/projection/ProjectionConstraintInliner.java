/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.proof.Origin;
import io.nop.constraint.model.ConstraintDerivedProperty;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.ConstraintFactDecl;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.ValueExpr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Proof-face seam of the WI9 projection layer (mechanism pinned by plan 2704): when a
 * {@link ProjectionModel}'s {@code targetType} equals a {@code ConstraintModel}'s target type, the
 * projection field definitions are inlined as <em>declared derived properties</em> on a COPY of the
 * constraint model draft, and the inlined draft is validated by the NORMAL
 * {@link ConstraintModelCompiler} pass. Proof therefore sees plain declared derived properties —
 * one semantic source, no new proof pipeline: pure field exprs (navigation/arithmetic) stay
 * provable through the WI6/WI7 derived support; external/non-deterministic forms become
 * {@code opaque} derived properties, which proof answers {@code UNPROVABLE(UNSUPPORTED_EXPR)}.
 *
 * <p>The original draft/model is never mutated: the inliner copies every base declaration into a
 * fresh {@link ConstraintModelDraft} before adding the derived properties. Provenance origins
 * ({@code Origin(PROJECTION, nodeId=<fieldName>)}) are exposed as a side-map keyed by DTO field
 * name.</p>
 */
public final class ProjectionConstraintInliner {

    private final ConstraintModelCompiler compiler;

    public ProjectionConstraintInliner() {
        this(new ConstraintModelCompiler());
    }

    public ProjectionConstraintInliner(ConstraintModelCompiler compiler) {
        this.compiler = compiler == null ? new ConstraintModelCompiler() : compiler;
    }

    /**
     * Inlines the projection fields as declared derived properties on a fresh copy of the base
     * draft. The base draft is not modified; the returned draft still has to go through the
     * compiler.
     *
     * @throws IllegalArgumentException when the target types do not match
     */
    public ConstraintModelDraft inline(ProjectionModel projection, ConstraintModelDraft base) {
        if (projection == null || base == null)
            throw new IllegalArgumentException("projection and base draft must not be null");
        requireMatchingTargetType(projection, base.getTargetType());

        ConstraintModelDraft merged = new ConstraintModelDraft();
        merged.setTargetType(base.getTargetType());
        if (base.getSchema() != null)
            merged.setSchema(base.getSchema());
        if (base.getSource() != null)
            merged.setSource(base.getSource());
        if (base.getRootRule() != null)
            merged.setRootRule(base.getRootRule());
        for (Map.Entry<String, Object> entry : base.getParams().entrySet())
            merged.putParam(entry.getKey(), entry.getValue());
        for (ConstraintFactDecl fact : base.getFactDeclarations())
            merged.addFactDeclaration(fact);
        for (ConstraintDerivedProperty derived : base.getDerivedProperties())
            merged.addDerivedProperty(derived);
        for (ConstraintSet set : base.getConstraintSets())
            merged.addConstraintSet(set);
        for (ConstraintDerivedProperty derived : projectionDerived(projection))
            merged.addDerivedProperty(derived);
        return merged;
    }

    /**
     * Inlines the projection fields as declared derived properties on a fresh copy of the compiled
     * base model's declarations and validates the result through the normal compiler pass.
     *
     * @throws IllegalArgumentException when the target types do not match
     */
    public ConstraintModel compileInlined(ProjectionModel projection, ConstraintModel base) {
        if (base == null)
            throw new IllegalArgumentException("base model must not be null");
        ConstraintModelDraft baseDraft = new ConstraintModelDraft();
        baseDraft.setTargetType(base.targetType());
        if (base.schema() != null)
            baseDraft.setSchema(base.schema());
        if (base.source() != null)
            baseDraft.setSource(base.source());
        if (base.rootRule() != null)
            baseDraft.setRootRule(base.rootRule());
        for (Map.Entry<String, Object> entry : base.params().entrySet())
            baseDraft.putParam(entry.getKey(), entry.getValue());
        for (ConstraintFactDecl fact : base.factDeclarations())
            baseDraft.addFactDeclaration(fact);
        for (ConstraintSet set : base.constraintSets())
            baseDraft.addConstraintSet(set);
        return compiler.compile(inline(projection, baseDraft));
    }

    /**
     * Compiles the inlined draft (base draft + projection derived properties) through the normal
     * constraint compiler validation pass.
     */
    public ConstraintModel compileInlined(ProjectionModel projection, ConstraintModelDraft base) {
        return compiler.compile(inline(projection, base));
    }

    /**
     * The declared derived properties the projection contributes, in field order: pure fields
     * carry their canonical expr; non-pure fields are {@code opaque} with no expr, which proof
     * answers {@code UNPROVABLE(UNSUPPORTED_EXPR)}. Identity passthrough fields (expr exactly the
     * field's own name on the source root) are NOT declared as derived: their DTO value-tree entry
     * IS the value, and a declared definition would self-shadow it at engine evaluation time.
     */
    public List<ConstraintDerivedProperty> projectionDerived(ProjectionModel projection) {
        if (projection == null)
            throw new IllegalArgumentException("projection must not be null");
        List<ConstraintDerivedProperty> derived = new ArrayList<>(projection.fields().size());
        for (ProjectionField field : projection.fields()) {
            if (isIdentityPassthrough(field))
                continue;
            derived.add(ConstraintModelBuilder.derivedProperty(field.name(), TypeRef.DYNAMIC,
                    TypeRef.DYNAMIC, field.exprValue().orElse(null), List.of(), !field.isPure()));
        }
        return derived;
    }

    /**
     * True when the field expr is exactly {@code <fieldName>} (navigation of the field's own name
     * from the source root): a value-tree copy, not a computation.
     */
    private boolean isIdentityPassthrough(ProjectionField field) {
        if (!field.isPure())
            return false;
        ValueExpr expr = field.exprValue().get();
        if (!(expr instanceof ValueExpr.Nav nav)
                || !(nav.target() instanceof ValueExpr.Var var)
                || !("$this".equals(var.name()) || "$root".equals(var.name())))
            return false;
        PathSegment segment = nav.segment();
        return segment instanceof PathSegment.Property property
                && property.name().equals(field.name());
    }

    /**
     * The provenance origins of the projection fields: an immutable map from DTO field name to
     * {@code Origin(PROJECTION, nodeId=<fieldName>)} carrying the field's authored source.
     */
    public Map<String, Origin> projectionOrigins(ProjectionModel projection) {
        if (projection == null)
            throw new IllegalArgumentException("projection must not be null");
        Map<String, Origin> origins = new LinkedHashMap<>();
        for (ProjectionField field : projection.fields()) {
            SourceRef source = field.source() == null ? SourceRef.NONE : field.source();
            origins.put(field.name(),
                    new Origin(io.nop.constraint.core.proof.OriginRole.PROJECTION, source,
                            field.name(), null));
        }
        return Collections.unmodifiableMap(origins);
    }

    private void requireMatchingTargetType(ProjectionModel projection, String baseTargetType) {
        if (baseTargetType == null || !baseTargetType.equals(projection.targetType()))
            throw new IllegalArgumentException("Projection targetType '" + projection.targetType()
                    + "' does not match the constraint model target type '" + baseTargetType
                    + "'; projection inlining requires equal target types");
    }
}
