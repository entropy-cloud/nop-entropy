/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.nop;

import io.nop.api.core.beans.ErrorBean;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.validate.IValidationErrorCollector;
import io.nop.api.core.validate.IValidator;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.model.ApplicabilityKind;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintSeverity;
import io.nop.constraint.model.DataPath;
import io.nop.constraint.model.Disposition;
import io.nop.constraint.model.EvalOutcome;

import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * Nop {@link IValidator} adapter over the constraint engine (design
 * {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 3.1). The model and
 * the explicit {@link ConstraintValidationContext} are bound at construction; there is no per-call
 * context overload, no ThreadLocal access, and no swallowing of collector exceptions.
 *
 * <p>{@link #validate} runs {@code ConstraintEngine.validate} synchronously (PENDING facts degrade
 * to UNKNOWN); {@link #validateAsync} unconditionally delegates to
 * {@code ConstraintEngine.validateAsync}, which awaits asynchronous facts through
 * {@code IFactResolver.resolveAsync} — so with asynchronous fact providers validation really is
 * asynchronous, satisfying the intent of "override only when truly async".</p>
 *
 * <p>With {@code UnknownPolicy.FAIL_CLOSED} an UNKNOWN result (outcome or applicability) is
 * fail-closed into an {@code ERR_CONSTRAINT_UNKNOWN} violation (default severity ERROR); with
 * {@code INDETERMINATE} the result stays UNKNOWN and no violation is fabricated
 * ({@code isValid()} is still false).</p>
 */
public class ConstraintIValidatorAdapter<T> implements IValidator<T> {

    private final ConstraintModel model;
    private final ConstraintValidationContext context;

    public ConstraintIValidatorAdapter(ConstraintModel model, ConstraintValidationContext context) {
        this.model = model;
        this.context = context;
    }

    public ConstraintModel getModel() {
        return model;
    }

    public ConstraintValidationContext getContext() {
        return context;
    }

    @Override
    public void validate(T value, IValidationErrorCollector collector) {
        ConstraintResult result = ConstraintEngine.validate(value, model, context);
        report(result, collector);
    }

    @Override
    public CompletionStage<Void> validateAsync(T value, IValidationErrorCollector collector) {
        return ConstraintEngine.validateAsync(value, model, context)
                .thenAccept(result -> report(result, collector));
    }

    /**
     * Sends the effective diagnostics (FAIL_CLOSED unknown synthesis included) to the collector.
     * Collector exceptions — fatal severity, {@code THROW_ERROR}, any caller behavior — propagate
     * unswallowed.
     */
    private void report(ConstraintResult result, IValidationErrorCollector collector) {
        String locale = locale();
        List<io.nop.constraint.model.ConstraintDiagnostic> effective =
                new ArrayList<>(ConstraintErrorBeanMapper.effectiveDiagnostics(result.diagnostics()));
        if (isUnknown(result) && context.unknownPolicy() == ConstraintValidationContext.UnknownPolicy.FAIL_CLOSED)
            effective.add(unknownDiagnostic());
        ConstraintErrorBeanMapper.toCollector(effective, locale, collector);
    }

    private boolean isUnknown(ConstraintResult result) {
        return result.outcome() == EvalOutcome.UNKNOWN
                || result.applicability().kind() == ApplicabilityKind.UNKNOWN;
    }

    /**
     * The fail-closed synthetic violation: stable code, authoritative i18n message key, ERROR
     * severity, and a dataPath/obligationId so the diagnostic participates in ordering and dedup.
     */
    private io.nop.constraint.model.ConstraintDiagnostic unknownDiagnostic() {
        return ConstraintModels.diagnosticOf(ConstraintErrors.ERR_CONSTRAINT_UNKNOWN,
                ConstraintErrors.MESSAGE_UNKNOWN, Map.of(), ConstraintSeverity.ERROR, DataPath.NONE,
                model.source(), null, ConstraintErrors.OBLIGATION_UNKNOWN, List.of(),
                Disposition.EVALUATED);
    }

    /**
     * Explicit context locale wins; otherwise the current call locale from {@code ContextProvider}
     * ({@code null} lets {@code ErrorMessageManager} apply its default locale). No ThreadLocal is
     * read by the adapter itself beyond this standard accessor.
     */
    private String locale() {
        Locale contextLocale = context.locale();
        if (contextLocale != null && !Locale.ROOT.equals(contextLocale))
            return contextLocale.toLanguageTag();
        return ContextProvider.currentLocale();
    }
}
