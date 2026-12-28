/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compiler-only assembly seam for the canonical plan: bridges a validated {@link ConstraintModelDraft}
 * to the immutable {@link ConstraintModel} without exposing any new public raw constructor on the
 * canonical types (the package-private factories stay package-private).
 *
 * <p>This class must only be used by {@code io.nop.constraint.core.ConstraintModelCompiler} after its
 * single validation pass has accepted the draft; assembling from an unvalidated draft bypasses the
 * compile-time guarantees of the constraint model. Programmatic construction of drafts belongs to
 * {@link ConstraintModelBuilder}; XML construction belongs to the DSL DTOs.</p>
 */
public final class ConstraintModels {

    private ConstraintModels() {
    }

    /**
     * Assembles the immutable canonical plan from a validated draft. The draft is not modified and
     * not frozen here; freezing remains an explicit compiler decision.
     *
     * @param draft the validated draft; must have a target type and a root rule
     * @return the canonical plan with defensively copied collections and {@code SourceRef.NONE}
     *         when the draft carries no source
     */
    public static ConstraintModel asCanonical(ConstraintModelDraft draft) {
        if (draft == null)
            throw new IllegalArgumentException("ConstraintModelDraft must not be null");
        if (draft.getTargetType() == null)
            throw new IllegalArgumentException("ConstraintModelDraft targetType must not be null");
        if (draft.getRootRule() == null)
            throw new IllegalArgumentException("ConstraintModelDraft rootRule must not be null");

        Map<String, Object> params = new LinkedHashMap<>(draft.getParams());
        List<ConstraintFactDecl> facts = new ArrayList<>(draft.getFactDeclarations());
        List<ConstraintDerivedProperty> derivedProperties = new ArrayList<>(draft.getDerivedProperties());
        List<ConstraintSet> constraintSets = new ArrayList<>(draft.getConstraintSets());
        return ConstraintModel.of(draft.getTargetType(), draft.getSchema(), params, facts,
                derivedProperties, constraintSets, draft.getRootRule(),
                draft.getSource() == null ? SourceRef.NONE : draft.getSource());
    }

    /**
     * Compiler-only assembly of a named constraint set from validated pieces.
     */
    public static ConstraintSet setOf(String id, TypeRef subjectType, Map<String, Object> params,
                                      List<ConstraintRule> rules) {
        return ConstraintSet.of(id, subjectType, params == null ? Map.of() : params,
                rules == null ? List.of() : rules);
    }
}
