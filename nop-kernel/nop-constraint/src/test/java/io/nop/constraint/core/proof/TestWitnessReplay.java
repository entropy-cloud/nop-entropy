/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 witness replay through the WI3 reference evaluator: a valid witness replays its VIOLATED
 * diagnostics (all causes included); a tampered assignment fails into
 * {@code UNPROVABLE(WITNESS_REPLAY_FAILED)}.
 */
public class TestWitnessReplay {

    /** Model: the check compares the context param {@code threshold} to 10; no model default. */
    private ConstraintModel thresholdModel() {
        ConstraintRule.Check check = ConstraintModelBuilder.check(
                compare(CompareOp.EQ, valVar("threshold"), lit(10)));
        return ProofAdapterTestSupport.tracedModel(check, "ob-root", Map.of());
    }

    private ProofResult solvedViolation() {
        ConstraintObligation obligation = ProofAdapterTestSupport.traced(
                new ConstraintObligation.Eq(new ValueCarrier.VarValue("threshold"),
                        new ValueCarrier.LiteralValue(10)), "ob-root");
        ProofResult result = new ReferenceProofAdapter().solve(obligation,
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()),
                        Map.of("threshold", List.of(5)), java.util.Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        return result;
    }

    @Test
    public void testValidWitnessReplays() {
        ProofResult violated = solvedViolation();
        ProofWitness witness = assertInstanceOf(ProofWitness.class, violated.witness());
        assertEquals(5, witness.assignment().get("threshold"));
        ConstraintModel model = thresholdModel();
        assertTrue(WitnessReplay.replays(witness, model, ConstraintValidationContext.builder()
                .build()));
        ProofResult replayed = WitnessReplay.replay(violated, model,
                ConstraintValidationContext.builder().build());
        assertEquals(CheckVerdict.VIOLATED, replayed.verdict());
    }

    @Test
    public void testTamperedAssignmentFailsReplay() {
        ProofResult violated = solvedViolation();
        ProofWitness witness = assertInstanceOf(ProofWitness.class, violated.witness());
        // tamper: replace the violating param value with the satisfying one
        Map<String, Object> tampered = new java.util.LinkedHashMap<>(witness.assignment());
        tampered.put("threshold", 10);
        ProofWitness fake = new ProofWitness(witness.groundValue(), tampered,
                witness.obligationId(), witness.dataPath(), witness.source(),
                witness.branchStatuses(), witness.causes());
        ConstraintModel model = thresholdModel();
        assertFalse(WitnessReplay.replays(fake, model,
                ConstraintValidationContext.builder().build()));
        ProofResult result = WitnessReplay.replay(
                new ProofResult(CheckVerdict.VIOLATED, fake, violated.obligationId(),
                        violated.origin(), List.of(), violated.assumptions(), violated.bounds(),
                        violated.engine(), violated.engineVersion(), null),
                model, ConstraintValidationContext.builder().build());
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.WITNESS_REPLAY_FAILED, result.reason());
    }

    @Test
    public void testMultiCauseWitnessReplaysAllCauses() {
        // model: anyOf of two failing checks; both branch diagnostics and the composite diagnostic
        // carry their trace ids, so a witness rooted at the composite replays all causes
        ConstraintRule.Check checkA = ConstraintModelBuilder.check(
                compare(CompareOp.EQ, lit(1), lit(2)));
        ConstraintRule.Check checkB = ConstraintModelBuilder.check(
                compare(CompareOp.EQ, lit(3), lit(4)));
        ConstraintRule.AnyOf root = ConstraintModelBuilder.anyOf(List.of(checkA, checkB));
        ConstraintModel model = ProofAdapterTestSupport.tracedModel(root, "ob-root", Map.of());
        // register the branch ids too, so engine diagnostics for the branches are traceable
        TraceIndex.Builder builder = TraceIndex.builder();
        builder.add(checkA, "ob-a", new Origin(OriginRole.RULE, null, "ob-a", null));
        builder.add(checkB, "ob-b", new Origin(OriginRole.RULE, null, "ob-b", null));
        builder.add(root, "ob-root", new Origin(OriginRole.RULE, null, "ob-root", null));
        ConstraintModel traced = io.nop.constraint.model.ConstraintModels.withTrace(model,
                builder.build());
        java.util.Set<String> violatedIds = new java.util.HashSet<>();
        io.nop.constraint.model.ConstraintResult engineResult = io.nop.constraint.core.engine.ConstraintEngine
                .validate(ProofAdapterTestSupport.mapValue(), traced,
                        ConstraintValidationContext.builder().build());
        // branch failures travel as diagnostic causes; collect recursively like the replay does
        java.util.List<io.nop.constraint.model.ConstraintDiagnostic> all = new java.util.ArrayList<>();
        for (io.nop.constraint.model.ConstraintDiagnostic d : engineResult.diagnostics()) {
            all.add(d);
            all.addAll(d.causes());
        }
        for (io.nop.constraint.model.ConstraintDiagnostic d : all) {
            if (d.obligationId() != null)
                violatedIds.add(d.obligationId());
        }
        assertTrue(violatedIds.contains("ob-root"));
        assertTrue(violatedIds.contains("ob-a"));
        assertTrue(violatedIds.contains("ob-b"));

        ProofWitness causeA = ProofWitness.leaf(ProofAdapterTestSupport.mapValue(), Map.of(),
                "ob-a", io.nop.constraint.model.DataPath.NONE, null);
        ProofWitness causeB = ProofWitness.leaf(ProofAdapterTestSupport.mapValue(), Map.of(),
                "ob-b", io.nop.constraint.model.DataPath.NONE, null);
        ProofWitness composite = new ProofWitness(ProofAdapterTestSupport.mapValue(), Map.of(),
                "ob-root", io.nop.constraint.model.DataPath.NONE, null, List.of(),
                List.of(causeA, causeB));
        assertTrue(WitnessReplay.replays(composite, traced,
                ConstraintValidationContext.builder().build()));
        assertEquals(List.of("ob-root", "ob-a", "ob-b"),
                WitnessReplay.replayObligationIds(composite));

        // dropping one cause breaks the all-causes-replayed contract
        ProofWitness missingCause = new ProofWitness(composite.groundValue(), composite.assignment(),
                composite.obligationId(), composite.dataPath(), composite.source(),
                composite.branchStatuses(), List.of(causeA, causeB,
                ProofWitness.leaf(ProofAdapterTestSupport.mapValue(), Map.of(), "ob-missing",
                        io.nop.constraint.model.DataPath.NONE, null)));
        assertFalse(WitnessReplay.replays(missingCause, traced,
                ConstraintValidationContext.builder().build()));
    }

    @Test
    public void testNonViolatedResultIsReturnedUnchanged() {
        ProofResult proved = new ProofResult(CheckVerdict.PROVED, "ob-1", null);
        assertEquals(proved, WitnessReplay.replay(proved, thresholdModel(),
                ConstraintValidationContext.builder().build()));
    }
}
