/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModels;
import io.nop.constraint.model.ConstraintResult;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Pure evaluator for canonical {@link ConstraintModel}s over in-memory values (roadmap WI3;
 * design {@code ai-dev/design/nop-constraint/04-runtime-and-integration.md} section 1.3). The
 * engine only reads its inputs and returns a {@link ConstraintResult}: it never writes a collector,
 * applies waivers, mutates the model, or touches ThreadLocals — the context is passed explicitly.
 *
 * <p>{@link #validate} never blocks: a {@code FactResult.PENDING} maps to UNKNOWN.
 * {@link #validateAsync} awaits {@code IFactResolver.resolveAsync} stages for pending facts (v1
 * awaits by joining the stage on a common-pool worker), so async facts are awaited instead of
 * silently degrading to UNKNOWN.</p>
 */
public final class ConstraintEngine {

    private ConstraintEngine() {
    }

    /**
     * Synchronous validation entry.
     *
     * @param value   the root value to validate ({@code $root}); may be null (the value model Null)
     * @param model   the compiled canonical constraint model
     * @param context the explicit validation context
     * @return the projected result with deterministic, deduplicated diagnostics
     */
    public static ConstraintResult validate(Object value, ConstraintModel model,
                                            ConstraintValidationContext context) {
        EngineState state = EngineState.create(model, context, false);
        return run(state, value);
    }

    /**
     * Asynchronous validation entry: awaits asynchronous facts through
     * {@code IFactResolver.resolveAsync} instead of degrading PENDING to UNKNOWN. The evaluation
     * runs on a common-pool worker so the awaiting (v1: stage join) does not block the caller's
     * thread; the returned stage completes with the final result.
     */
    public static CompletionStage<ConstraintResult> validateAsync(Object value, ConstraintModel model,
                                                                  ConstraintValidationContext context) {
        EngineState state = EngineState.create(model, context, true);
        return CompletableFuture.supplyAsync(() -> run(state, value));
    }

    private static ConstraintResult run(EngineState state, Object value) {
        if (state.schemaFailed()) {
            // Fail-fast: a non-null schema reference that cannot be resolved yields UNKNOWN with the
            // schema diagnostic instead of silently evaluating without a schema.
            return ConstraintModels.resultOf(io.nop.constraint.model.RuleResult.UNKNOWN,
                    state.finishDiagnostics(), state.summary());
        }
        state.setRootValue(value);
        RuleEvaluator evaluator = new RuleEvaluator(state);
        EvalScope rootScope = EvalScope.root(value);
        RuleOutcome outcome = evaluator.eval(state.model.rootRule(), rootScope, "");
        List<ConstraintDiagnostic> diagnostics = state.finishDiagnostics();
        List<ConstraintDiagnostic> all = new java.util.ArrayList<>(diagnostics);
        all.addAll(outcome.violations);
        List<ConstraintDiagnostic> finalDiagnostics = resortAndDedup(all);
        return ConstraintModels.resultOf(outcome.result, finalDiagnostics, state.summary());
    }

    /**
     * Root-level violations are not routed through the state while they accumulate, so the final
     * list applies the same dedup key and deterministic sort order as state-collected diagnostics.
     */
    private static List<ConstraintDiagnostic> resortAndDedup(List<ConstraintDiagnostic> diagnostics) {
        java.util.LinkedHashMap<String, ConstraintDiagnostic> unique = new java.util.LinkedHashMap<>();
        for (ConstraintDiagnostic diagnostic : diagnostics) {
            String key = (diagnostic.obligationId() == null ? "\u0000" : "\u0001" + diagnostic.obligationId())
                    + "\u0000" + diagnostic.dataPath().value() + "\u0000" + diagnostic.code();
            unique.putIfAbsent(key, diagnostic);
        }
        List<ConstraintDiagnostic> sorted = new java.util.ArrayList<>(unique.values());
        sorted.sort((a, b) -> {
            int cmp = Integer.compare(a.severity().ordinal(), b.severity().ordinal());
            if (cmp != 0)
                return cmp;
            cmp = a.dataPath().value().compareTo(b.dataPath().value());
            if (cmp != 0)
                return cmp;
            cmp = a.code().compareTo(b.code());
            if (cmp != 0)
                return cmp;
            String oa = a.obligationId();
            String ob = b.obligationId();
            if (oa == null && ob == null)
                return 0;
            if (oa == null)
                return -1;
            if (ob == null)
                return 1;
            return oa.compareTo(ob);
        });
        return List.copyOf(sorted);
    }
}
