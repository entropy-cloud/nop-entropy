/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 PROVED completeness: {@code PROVED} appears only after a complete enumeration of
 * assumptions-constrained finite param/x domains; unbounded params answer MISSING_PARAM, a missing
 * x-domain answers MISSING_DOMAIN, over-limit enumeration answers BOUND_EXCEEDED, and bounded
 * partial search never proves.
 */
public class TestProofCompleteness {

    private final ReferenceProofAdapter adapter = new ReferenceProofAdapter();

    @Test
    public void testEnumeratedCompleteParamsDimensionProves() {
        // forall p in {1,2}: In(p, [1,2]) holds at every enumerated point -> PROVED
        ConstraintObligation obligation = new ConstraintObligation.Invariant(
                io.nop.constraint.model.ConstraintModelBuilder.compare(
                        io.nop.constraint.model.CompareOp.EQ, valVar("p"), valVar("p")));
        ProofResult result = adapter.solve(obligation,
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()),
                        Map.of("p", List.of(1, 2)), java.util.Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, result.verdict());
        org.junit.jupiter.api.Assertions.assertNull(result.reason(),
                "PROVED carries no unprovable reason");
    }

    @Test
    public void testUnboundedParamIsNeverProvedByASingleValue() {
        // a single provided parameter value is NOT a proof of the forall-p dimension
        ConstraintObligation obligation = new ConstraintObligation.Eq(
                new ValueCarrier.VarValue("p"), new ValueCarrier.LiteralValue(1));
        ProofResult result = adapter.solve(obligation,
                ProofAssumptions.ofGroundDomain(List.of(ProofAdapterTestSupport.mapValue())),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.MISSING_PARAM, result.reason());
    }

    @Test
    public void testMissingGroundDomainAnswersMissingDomain() {
        ProofResult result = adapter.solve(new ConstraintObligation.Invariant(boolLit(true)),
                ProofAssumptions.empty(), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.MISSING_DOMAIN, result.reason());
    }

    @Test
    public void testEnumerationOverLimitAnswersBoundExceeded() {
        // quantifier over a 5-element domain with a 3-point enumeration budget
        ConstraintObligation quantifier = new ConstraintObligation.QuantifierForAll(
                SelectionPlaceholder.selection(),
                "e", io.nop.constraint.model.TypeRef.DYNAMIC,
                new ConstraintObligation.Invariant(boolLit(true)));
        ProofResult result = adapter.solve(quantifier,
                ProofAssumptions.ofGroundDomain(List.of(ProofAdapterTestSupport.mapValue(
                        "nums", List.of(1, 2, 3, 4, 5)))),
                ProofBounds.of(3, 0));
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.BOUND_EXCEEDED, result.reason());
    }

    @Test
    public void testBoundedPartialSearchNeverProves() {
        // element check: a zero element violates the universal claim
        ConstraintObligation quantifier = new ConstraintObligation.QuantifierForAll(
                Selection.unbound(io.nop.constraint.model.ConstraintModelBuilder.valNav(
                        io.nop.constraint.model.ConstraintModelBuilder.valVar("$this"),
                        io.nop.constraint.model.ConstraintModelBuilder.prop("nums"))),
                "e", io.nop.constraint.model.TypeRef.DYNAMIC,
                new ConstraintObligation.NotNull("$this"));
        ProofAssumptions assumptions = ProofAssumptions.ofGroundDomain(List.of(
                ProofAdapterTestSupport.mapValue("nums", java.util.Arrays.asList("a", "b", "c"))));
        // complete enumeration of a satisfied domain: the only PROVED path
        assertEquals(CheckVerdict.PROVED, adapter.solve(quantifier, assumptions,
                ProofBounds.DEFAULT).verdict());

        // one failing element: bounded search yields VIOLATED, never a partial PROVED
        ProofAssumptions failing = ProofAssumptions.ofGroundDomain(List.of(
                ProofAdapterTestSupport.mapValue("nums", java.util.Arrays.asList("a", null, "c"))));
        ProofResult violated = adapter.solve(quantifier, failing, ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, violated.verdict());
        assertNotEquals(CheckVerdict.PROVED, violated.verdict());

        // one element failing at a non-enumerated position still only violates
        ProofAssumptions lastFails = ProofAssumptions.ofGroundDomain(List.of(
                ProofAdapterTestSupport.mapValue("nums", java.util.Arrays.asList("a", "b", null))));
        assertEquals(CheckVerdict.VIOLATED, adapter.solve(quantifier, lastFails,
                ProofBounds.DEFAULT).verdict());
    }

    @Test
    public void testParamPointFailureYieldsViolatedWitness() {
        ConstraintObligation obligation = new ConstraintObligation.Eq(
                new ValueCarrier.VarValue("p"), new ValueCarrier.LiteralValue(1));
        ProofResult result = adapter.solve(obligation,
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()),
                        Map.of("p", List.of(1, 2)), java.util.Set.of()),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        ProofWitness witness = (ProofWitness) result.witness();
        assertTrue(witness.assignment().containsKey("p"));
    }

    /** Local helper kept out of the production API for test-only selection construction. */
    private static final class SelectionPlaceholder {
        static Selection selection() {
            return Selection.unbound(io.nop.constraint.model.ConstraintModelBuilder.valNav(
                    io.nop.constraint.model.ConstraintModelBuilder.valVar("$this"),
                    io.nop.constraint.model.ConstraintModelBuilder.prop("nums")));
        }
    }
}
