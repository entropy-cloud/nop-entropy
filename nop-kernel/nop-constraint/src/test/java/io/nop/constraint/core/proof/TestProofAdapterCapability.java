/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI7 capability decisions: {@code canSolve} answers by obligation AST shape (never by kind name
 * strings); unsupported constructors are answered {@code UNSUPPORTED_CONSTRUCT}; a top-level
 * {@code And} splits across two adapter instances (capability partitioning).
 */
public class TestProofAdapterCapability {

    private final ReferenceProofAdapter adapter = new ReferenceProofAdapter();

    @Test
    public void testSupportedConstructorSetQuery() {
        Set<Class<? extends ConstraintObligation>> supported = adapter.supportedConstructors();
        assertTrue(supported.contains(ConstraintObligation.Present.class));
        assertTrue(supported.contains(ConstraintObligation.Invariant.class));
        assertFalse(supported.contains(ConstraintObligation.Transition.class));
        assertFalse(supported.contains(ConstraintObligation.DynamicForAll.class));
    }

    @Test
    public void testCanSolveFalseForUnsupportedConstructs() {
        assertFalse(adapter.canSolve(new ConstraintObligation.Transition(
                new ValueCarrier.PathValue("state"), new ValueCarrier.VarValue("$next"),
                boolLit(true)), ProofAssumptions.empty()));
        assertFalse(adapter.canSolve(new ConstraintObligation.DynamicForAll("schema", "data",
                List.of(), false, List.of(), "MISSING", "MALFORMED"), ProofAssumptions.empty()));
        // a composite with an unsupported child is not solvable either
        assertFalse(adapter.canSolve(new ConstraintObligation.And(
                new ConstraintObligation.NotNull("name"),
                new ConstraintObligation.Transition(new ValueCarrier.PathValue("state"),
                        new ValueCarrier.VarValue("$next"), boolLit(true))),
                ProofAssumptions.empty()));
    }

    @Test
    public void testUnsupportedSolveReturnsExplicitUnprovable() {
        ProofResult result = adapter.solve(new ConstraintObligation.Transition(
                        new ValueCarrier.PathValue("state"), new ValueCarrier.VarValue("$next"),
                        boolLit(true)),
                ProofAssumptions.ofGroundDomain(List.of(ProofAdapterTestSupport.mapValue())),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.UNSUPPORTED_CONSTRUCT, result.reason());
    }

    @Test
    public void testAndSplitsAcrossTwoAdapterInstances() {
        ConstraintObligation partA = new ConstraintObligation.NotNull("name");
        ConstraintObligation partB = new ConstraintObligation.NotNull("count");
        Map<String, Object> value = ProofAdapterTestSupport.mapValue("name", "a", "count", 1);
        ReferenceProofAdapter instanceA = new ReferenceProofAdapter();
        ReferenceProofAdapter instanceB = new ReferenceProofAdapter();
        ReferenceProofAdapter split = new ReferenceProofAdapter(null, obligation -> {
            if (obligation.equals(partA))
                return instanceA;
            return instanceB;
        });
        ConstraintObligation and = new ConstraintObligation.And(partA, partB);
        assertTrue(split.canSolve(and, ProofAssumptions.empty()));
        ProofResult proved = split.solve(and,
                ProofAssumptions.ofGroundDomain(List.of(value)), ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, proved.verdict());

        // a partitioned adapter that cannot solve its part blocks the whole conjunction
        ConstraintProofAdapter refusing = new ConstraintProofAdapter() {
            @Override
            public boolean canSolve(ConstraintObligation obligation, ProofAssumptions assumptions) {
                return false;
            }

            @Override
            public ProofResult solve(ConstraintObligation obligation, ProofAssumptions assumptions,
                                     ProofBounds bounds) {
                throw new IllegalStateException("canSolve was false: solve must not be called");
            }

            @Override
            public Set<Class<? extends ConstraintObligation>> supportedConstructors() {
                return Set.of();
            }
        };
        ReferenceProofAdapter blocked = new ReferenceProofAdapter(null, obligation -> obligation
                .equals(partB) ? refusing : instanceA);
        assertFalse(blocked.canSolve(and, ProofAssumptions.empty()));
        ProofResult result = blocked.solve(and, ProofAssumptions.ofGroundDomain(List.of(value)),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.UNPROVABLE, result.verdict());
        assertEquals(UnprovableReason.UNSUPPORTED_CONSTRUCT, result.reason());
    }

    @Test
    public void testCanSolveTrueForSupportedCompositeTree() {
        BoolExpr invariant = boolLit(true);
        ConstraintObligation tree = new ConstraintObligation.And(
                new ConstraintObligation.NotNull("name"),
                new ConstraintObligation.When(new ConstraintObligation.Invariant(invariant),
                        new ConstraintObligation.NotNull("count")));
        assertTrue(adapter.canSolve(tree, ProofAssumptions.empty()));
    }

    @Test
    public void testAndPartSolvedThroughRouterYieldsViolatedWitness() {
        ConstraintObligation partA = ProofAdapterTestSupport.traced(
                new ConstraintObligation.Eq(new ValueCarrier.VarValue("p"),
                        new ValueCarrier.LiteralValue(1)), "ob-a");
        ConstraintObligation partB = new ConstraintObligation.Invariant(boolLit(true));
        ReferenceProofAdapter other = new ReferenceProofAdapter();
        ReferenceProofAdapter split = new ReferenceProofAdapter(null,
                obligation -> obligation.equals(partA) ? other : new ReferenceProofAdapter());
        ProofResult result = split.solve(new ConstraintObligation.And(partA, partB),
                new ProofAssumptions(List.of(ProofAdapterTestSupport.mapValue()),
                        Map.of("p", List.of(1, 2)), Set.of()),
                ProofBounds.DEFAULT);
        // p=2 violates part A even though the other adapter proved its own part
        assertEquals(CheckVerdict.VIOLATED, result.verdict());
    }
}
