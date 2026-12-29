/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 recording contract: every solve populates assumptions, bounds, engine and engineVersion on
 * the ProofResult &mdash; for PROVED, VIOLATED and UNPROVABLE alike.
 */
public class TestProofResultRecording {

    private final ReferenceProofAdapter adapter = new ReferenceProofAdapter();

    private void assertRecorded(ProofResult result, ProofAssumptions assumptions,
                                ProofBounds bounds) {
        assertEquals(ProofResult.DEFAULT_ENGINE, result.engine());
        assertEquals(ProofResult.DEFAULT_ENGINE_VERSION, result.engineVersion());
        assertEquals(assumptions.toRecord(), result.assumptions());
        assertEquals(bounds.toRecord(), result.bounds());
        assertFalse(result.assumptions().isEmpty());
        assertFalse(result.bounds().isEmpty());
    }

    @Test
    public void testProvedResultRecordsContext() {
        ProofAssumptions assumptions = new ProofAssumptions(
                List.of(ProofAdapterTestSupport.mapValue("x", 1)),
                Map.of("p", List.of(1)), Set.of("f"));
        ProofBounds bounds = ProofBounds.of(50, 0);
        ProofResult result = adapter.solve(new ConstraintObligation.Invariant(
                io.nop.constraint.model.ConstraintModelBuilder.boolLit(true)),
                assumptions, bounds);
        assertEquals(CheckVerdict.PROVED, result.verdict());
        assertRecorded(result, assumptions, bounds);
    }

    @Test
    public void testViolatedResultRecordsContext() {
        ProofAssumptions assumptions = ProofAssumptions.ofGroundDomain(List.of(
                ProofAdapterTestSupport.mapValue()));
        ProofBounds bounds = ProofBounds.of(10, 0);
        ProofResult result = adapter.solve(new ConstraintObligation.NotNull("missing"),
                assumptions, bounds);
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
        assertRecorded(result, assumptions, bounds);
    }

    @Test
    public void testUnprovableResultRecordsContextAndReason() {
        ProofAssumptions assumptions = ProofAssumptions.empty();
        ProofResult result = adapter.solve(new ConstraintObligation.NotNull("x"),
                assumptions, ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertRecorded(result, assumptions, ProofBounds.DEFAULT);
        assertTrue(result.reason() != null);
    }

    @Test
    public void testAssumptionRangeRestrictionsAreRecorded() {
        ProofAssumptions assumptions = new ProofAssumptions(
                List.of(ProofAdapterTestSupport.mapValue()),
                Map.of("p", List.of(1, 2, 3)), Set.of());
        ProofResult result = adapter.solve(new ConstraintObligation.Invariant(
                io.nop.constraint.model.ConstraintModelBuilder.boolLit(true)), assumptions,
                ProofBounds.DEFAULT);
        Map<String, Object> recorded = result.assumptions();
        @SuppressWarnings("unchecked")
        Map<String, Object> paramDomains = (Map<String, Object>) recorded.get("paramDomains");
        assertEquals(3, paramDomains.get("p"));
        assertEquals(1, recorded.get("groundDomainSize"));
    }
}
