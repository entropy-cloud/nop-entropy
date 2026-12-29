/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.RuleResult;
import io.nop.constraint.model.TypeRef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 common-witness contract: composite violations carry one witness on the SAME complete
 * assignment (params plus element variables); the WI6 {@code WitnessProvider.NONE} seam rejects
 * stitching; {@code ExactlyOne} multi-satisfaction carries &ge;2 SATISFIED branch statuses.
 */
public class TestCommonWitness {

    private final ReferenceProofAdapter adapter = new ReferenceProofAdapter();

    @Test
    public void testAnyOfViolationHasCommonWitnessOnOneAssignment() {
        ConstraintObligation branchA = ProofAdapterTestSupport.traced(
                new ConstraintObligation.NotNull("name"), "ob-a");
        ConstraintObligation branchB = ProofAdapterTestSupport.traced(
                new ConstraintObligation.NotNull("count"), "ob-b");
        Map<String, Object> value = ProofAdapterTestSupport.mapValue();
        ProofResult result = adapter.solve(new ConstraintObligation.Or(branchA, branchB),
                ProofAssumptions.ofGroundDomain(List.of(value)), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness());
        assertEquals(value, witness.groundValue());
        assertEquals(2, witness.branchStatuses().size());
        // every branch status witnesses the same complete assignment: identical params and element
        // variables, not just the same ground value
        for (BranchStatus status : witness.branchStatuses()) {
            assertEquals(RuleResult.VIOLATED, status.result());
            ProofWitness branchWitness = assertInstanceOf(ProofWitness.class, status.witness());
            assertEquals(witness.assignment(), branchWitness.assignment());
            assertEquals(witness.groundValue(), branchWitness.groundValue());
        }
        // the failing branches replay as causes
        assertEquals(List.of("ob-a", "ob-b"), WitnessReplay.replayObligationIds(witness).subList(1,
                3));
    }

    @Test
    public void testStitchRejectionViaNoneSeam() {
        // the WI6 default seam cannot produce a common witness: the combinator refuses to stitch
        // independently built branch witnesses and answers COMMON_WITNESS_UNAVAILABLE instead
        PointwiseResult result = ObligationCombinator.combineAnyOf(
                List.of(new PointwiseResult.Violated(null), new PointwiseResult.Violated(null)),
                WitnessProvider.NONE);
        PointwiseResult.UnprovablePoint unprovable = assertInstanceOf(
                PointwiseResult.UnprovablePoint.class, result);
        assertEquals(UnprovableReason.COMMON_WITNESS_UNAVAILABLE, unprovable.reason());
    }

    @Test
    public void testExactlyOneMultiSatisfiedCarriesTwoSatisfiedBranches() {
        Map<String, Object> value = ProofAdapterTestSupport.mapValue("a", 1, "b", 2);
        ProofResult result = adapter.solve(new ConstraintObligation.ExactlyOne(
                new ConstraintObligation.NotNull("a"), new ConstraintObligation.NotNull("b")),
                ProofAssumptions.ofGroundDomain(List.of(value)), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness());
        long satisfied = witness.branchStatuses().stream()
                .filter(status -> status.result() == RuleResult.SATISFIED)
                .count();
        assertTrue(satisfied >= 2, "multi-satisfied ExactlyOne needs >=2 SATISFIED branches");
    }

    @Test
    public void testQuantifierWitnessCarriesElementVariable() {
        Map<String, Object> elementWithoutName = ProofAdapterTestSupport.mapValue();
        Map<String, Object> root = ProofAdapterTestSupport.mapValue("rows", List.of(
                ProofAdapterTestSupport.mapValue("name", "x"), elementWithoutName));
        ProofResult result = adapter.solve(new ConstraintObligation.QuantifierExists(
                Selection.unbound(
                        io.nop.constraint.model.ConstraintModelBuilder.select(
                                io.nop.constraint.model.ConstraintModelBuilder.valNav(
                                        io.nop.constraint.model.ConstraintModelBuilder.valVar("$this"),
                                        io.nop.constraint.model.ConstraintModelBuilder.prop("rows")),
                                "e", io.nop.constraint.model.ConstraintModelBuilder.valVar("e"), null)),
                "e", TypeRef.DYNAMIC, new ConstraintObligation.NotNull("missing")),
                ProofAssumptions.ofGroundDomain(List.of(root)), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        ProofWitness witness = assertInstanceOf(ProofWitness.class, result.witness());
        // the common witness assignment includes the violating element's variable binding
        assertTrue(witness.assignment().containsKey("e"));
        Object bound = witness.assignment().get("e");
        assertTrue(bound.equals(elementWithoutName)
                        || bound.equals(ProofAdapterTestSupport.mapValue("name", "x")),
                "the bound element must be one of the quantifier domain elements");
    }
}
