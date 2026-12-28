/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.SourceRef;
import io.nop.constraint.model.dsl.ConstraintDslModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Compiles a constraint authoring model into the immutable canonical {@link ConstraintModel}.
 * Both entry points — the XML authoring surface ({@link ConstraintDslModel}) and the programmatic
 * {@link ConstraintModelDraft} — funnel through ONE internal validation pass, so both paths reject
 * the same invalid models and produce field-equal canonical plans for the same valid model.
 *
 * <p>Fail-fast semantics: {@link #compile} throws a {@link ConstraintCompileException} carrying the
 * FIRST collected {@link ConstraintCompileError} (aligned with Nop xdef validation). The full error
 * list is available on the exception; package-private {@code collectErrors} exposes the internal
 * collector to tests.</p>
 */
public class ConstraintModelCompiler {

    /**
     * Compiles the authoring model produced by the xdsl-loader.
     *
     * @throws ConstraintCompileException with the first collected error when validation fails
     */
    public ConstraintModel compile(ConstraintDslModel model) {
        List<ConstraintCompileError> errors = collectErrors(model);
        throwIfFailed(errors);
        return compileLowered(model);
    }

    /**
     * Validates and compiles a programmatically built draft through the same validation pass.
     *
     * @throws ConstraintCompileException with the first collected error when validation fails
     */
    public ConstraintModel compile(ConstraintModelDraft draft) {
        List<ConstraintCompileError> errors = collectErrors(draft);
        throwIfFailed(errors);
        return asCanonical(draft);
    }

    /**
     * Internal collector API (tests): lowers the DSL model and runs the single validation pass,
     * returning every collected error without throwing.
     */
    List<ConstraintCompileError> collectErrors(ConstraintDslModel model) {
        List<ConstraintCompileError> errors = new ArrayList<>();
        if (model == null) {
            errors.add(new ConstraintCompileError(ConstraintCompileError.MODEL_ROOT_RULE,
                    "constraint model must not be null", SourceRef.NONE, null));
            return errors;
        }
        ConstraintModelDraft lowered = new ConstraintDslLowerer(errors, SourceRef.NONE).lowerModel(model);
        if (!errors.isEmpty())
            return errors;
        new ConstraintModelValidator(errors).validate(lowered);
        return errors;
    }

    /**
     * Internal collector API (tests): validates a programmatic draft, returning every collected
     * error without throwing.
     */
    List<ConstraintCompileError> collectErrors(ConstraintModelDraft draft) {
        List<ConstraintCompileError> errors = new ArrayList<>();
        if (draft == null) {
            errors.add(new ConstraintCompileError(ConstraintCompileError.MODEL_ROOT_RULE,
                    "constraint model draft must not be null", SourceRef.NONE, null));
            return errors;
        }
        new ConstraintModelValidator(errors).validate(draft);
        return errors;
    }

    private ConstraintModel compileLowered(ConstraintDslModel model) {
        ConstraintModelDraft lowered = new ConstraintDslLowerer(new ArrayList<>(), SourceRef.NONE)
                .lowerModel(model);
        lowered.freeze(true);
        return ConstraintModels.asCanonical(lowered);
    }

    private ConstraintModel asCanonical(ConstraintModelDraft draft) {
        ConstraintModelDraft copy = new ConstraintModelDraft();
        copy.setTargetType(draft.getTargetType());
        if (draft.getSchema() != null)
            copy.setSchema(draft.getSchema());
        copy.setSource(draft.getSource() == null ? SourceRef.NONE : draft.getSource());
        copy.setRootRule(draft.getRootRule());
        for (java.util.Map.Entry<String, Object> entry : draft.getParams().entrySet())
            copy.putParam(entry.getKey(), entry.getValue());
        for (io.nop.constraint.model.ConstraintFactDecl fact : draft.getFactDeclarations())
            copy.addFactDeclaration(fact);
        for (io.nop.constraint.model.ConstraintDerivedProperty property : draft.getDerivedProperties())
            copy.addDerivedProperty(property);
        for (io.nop.constraint.model.ConstraintSet set : draft.getConstraintSets())
            copy.addConstraintSet(set);
        copy.freeze(true);
        return ConstraintModels.asCanonical(copy);
    }

    private void throwIfFailed(List<ConstraintCompileError> errors) {
        if (!errors.isEmpty())
            throw new ConstraintCompileException(errors.get(0), errors);
    }
}
