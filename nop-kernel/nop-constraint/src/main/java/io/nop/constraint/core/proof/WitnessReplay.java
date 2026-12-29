/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.model.ConstraintDiagnostic;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintSeverity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Witness replay through the WI3 reference evaluator (design
 * {@code ai-dev/design/nop-constraint/05-proof-and-traceability.md} sections 4 and 6). A
 * {@code VIOLATED} proof result is accepted only when its witness replays:
 * {@code ConstraintEngine.validate(witness.groundValue, model, context carrying the witness
 * params)} must produce at least one VIOLATED diagnostic matching
 * {@code witness.obligationId} AND every {@code witness.causes} entry must replay the same way.
 * Any failure is answered {@code UNPROVABLE(WITNESS_REPLAY_FAILED)} &mdash; never a silent pass.
 *
 * <p>Parameter/element-variable separation: the witness assignment's parameter entries (keys
 * declared by the model or present in the base context) are injected into the replay context
 * params; quantifier/{@code ForEach} element variables are derived by the engine itself and are
 * deliberately not injected.</p>
 */
public final class WitnessReplay {

    private WitnessReplay() {
    }

    /**
     * Replays the witness of a {@code VIOLATED} result; a valid witness returns the result
     * unchanged, a failed replay returns {@code UNPROVABLE(WITNESS_REPLAY_FAILED)} with the same
     * obligation identity, assumptions and bounds. Non-VIOLATED results are returned unchanged.
     */
    public static ProofResult replay(ProofResult result, ConstraintModel model,
                                     ConstraintValidationContext contextBase) {
        if (result == null)
            throw new IllegalArgumentException("result must not be null");
        if (model == null)
            throw new IllegalArgumentException("model must not be null");
        if (result.verdict() != CheckVerdict.VIOLATED)
            return result;
        if (!(result.witness() instanceof Witness witness))
            return new ProofResult(CheckVerdict.UNPROVABLE, null, result.obligationId(),
                    result.origin(), result.branchStatuses(), result.assumptions(),
                    result.bounds(), result.engine(), result.engineVersion(),
                    UnprovableReason.WITNESS_REPLAY_FAILED);
        if (!replays(witness, model, contextBase))
            return new ProofResult(CheckVerdict.UNPROVABLE, null, result.obligationId(),
                    result.origin(), result.branchStatuses(), result.assumptions(),
                    result.bounds(), result.engine(), result.engineVersion(),
                    UnprovableReason.WITNESS_REPLAY_FAILED);
        return result;
    }

    /**
     * True when the witness replays against the reference evaluator: at least one VIOLATED
     * diagnostic matches {@code witness.obligationId} and every direct cause replays a VIOLATED
     * diagnostic with its own obligation id.
     */
    public static boolean replays(Witness witness, ConstraintModel model,
                                  ConstraintValidationContext contextBase) {
        if (!(witness instanceof ProofWitness concrete))
            return false;
        ConstraintValidationContext context = contextWithParams(concrete, model, contextBase);
        ConstraintResult engineResult = io.nop.constraint.core.engine.ConstraintEngine
                .validate(concrete.groundValue(), model, context);
        Set<String> violatedIds = violatedObligationIds(engineResult);
        if (!violatedIds.contains(concrete.obligationId()))
            return false;
        for (Witness cause : concrete.causes()) {
            if (!(cause instanceof ProofWitness causeWitness))
                return false;
            if (!violatedIds.contains(causeWitness.obligationId()))
                return false;
        }
        return true;
    }

    private static Set<String> violatedObligationIds(ConstraintResult engineResult) {
        Set<String> ids = new LinkedHashSet<>();
        for (ConstraintDiagnostic diagnostic : engineResult.diagnostics())
            collectViolatedIds(diagnostic, ids);
        return ids;
    }

    /** Branch failures travel as diagnostic causes; the replay contract covers all of them. */
    private static void collectViolatedIds(ConstraintDiagnostic diagnostic, Set<String> into) {
        if (diagnostic.severity() == ConstraintSeverity.ERROR)
            into.add(diagnostic.obligationId());
        for (ConstraintDiagnostic cause : diagnostic.causes())
            collectViolatedIds(cause, into);
    }

    /**
     * Rebuilds the base context with the witness assignment injected. The full assignment (params
     * plus quantifier/{@code ForEach} element variables) is injected: the engine still derives
     * element variables locally inside their quantifier scope, so the injected bindings only
     * matter outside it &mdash; which is exactly what makes a tampered assignment replay-fail.
     */
    private static ConstraintValidationContext contextWithParams(ProofWitness witness,
                                                                 ConstraintModel model,
                                                                 ConstraintValidationContext base) {
        ConstraintValidationContext.Builder builder = ConstraintValidationContext.builder();
        Map<String, Object> params = new LinkedHashMap<>(base.params());
        params.putAll(witness.assignment());
        builder.params(params);
        builder.locale(base.locale());
        if (base.facts() != null)
            builder.facts(base.facts());
        if (base.schemaResolver() != null)
            builder.schemaResolver(base.schemaResolver());
        builder.propertyResolver(base.propertyResolver());
        builder.collectionStrategy(base.collectionStrategy());
        builder.unknownPolicy(base.unknownPolicy());
        builder.limits(base.limits());
        if (base.serviceContext() != null)
            builder.serviceContext(base.serviceContext());
        if (base.evalContext() != null)
            builder.evalContext(base.evalContext());
        return builder.build();
    }

    /**
     * The obligation ids that must replay for a witness: its own id plus every direct cause's id
     * (a fresh list per call; used by tests to assert the all-causes-replayed contract).
     */
    public static List<String> replayObligationIds(Witness witness) {
        List<String> ids = new ArrayList<>();
        if (witness instanceof ProofWitness concrete) {
            ids.add(concrete.obligationId());
            for (Witness cause : concrete.causes()) {
                if (cause instanceof ProofWitness causeWitness)
                    ids.add(causeWitness.obligationId());
            }
        }
        return ids;
    }
}
