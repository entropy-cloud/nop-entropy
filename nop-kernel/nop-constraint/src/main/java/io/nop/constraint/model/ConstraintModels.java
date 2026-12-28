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
     * Compiler-only WI8 seam: attaches the traceability index produced by
     * {@code io.nop.constraint.core.proof.TraceIndexBuilder} to a canonical plan, returning a new
     * immutable model. Must only be used by {@code io.nop.constraint.core.ConstraintModelCompiler}
     * after its validation pass; a null index is replaced by the empty index.
     */
    public static ConstraintModel withTrace(ConstraintModel model,
                                            io.nop.constraint.core.proof.TraceIndex traceIndex) {
        if (model == null)
            throw new IllegalArgumentException("ConstraintModel must not be null");
        return model.withTraceIndex(traceIndex);
    }

    /**
     * Compiler-only assembly of a named constraint set from validated pieces.
     */
    public static ConstraintSet setOf(String id, TypeRef subjectType, Map<String, Object> params,
                                      List<ConstraintRule> rules) {
        return ConstraintSet.of(id, subjectType, params == null ? Map.of() : params,
                rules == null ? List.of() : rules);
    }

    /**
     * Runtime bridge used by {@code io.nop.constraint.core.engine} to emit typed diagnostics. The
     * canonical {@link ConstraintDiagnostic} factory stays package-private (visibility contract),
     * so the engine assembles diagnostics through this explicit seam instead of a public raw
     * constructor.
     */
    public static ConstraintDiagnostic diagnosticOf(String code, String messageKey,
                                                    Map<String, Object> params,
                                                    ConstraintSeverity severity, DataPath dataPath,
                                                    SourceRef source, String constraintId,
                                                    String obligationId,
                                                    List<ConstraintDiagnostic> causes,
                                                    Disposition disposition) {
        return ConstraintDiagnostic.of(code, messageKey,
                params == null ? Map.of() : params, severity, dataPath == null ? DataPath.NONE : dataPath,
                source, constraintId, obligationId, causes == null ? List.of() : causes,
                disposition == null ? Disposition.EVALUATED : disposition);
    }

    /**
     * Runtime bridge used by {@code io.nop.constraint.core.engine} to build the public
     * {@link ConstraintResult} from the internal four-valued {@link RuleResult} and the collected
     * diagnostics.
     */
    public static ConstraintResult resultOf(RuleResult ruleResult, List<ConstraintDiagnostic> diagnostics,
                                            String summary) {
        return ConstraintResult.of(ruleResult, diagnostics == null ? List.of() : diagnostics, summary);
    }
}
