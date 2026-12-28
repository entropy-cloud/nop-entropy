/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Row-level four-value combination table tests for obligation trees, mirroring the engine's
 * {@code TestCombinationTable} style: AllOf/AnyOf/ExactlyOne rows (including NOT_APPLICABLE not
 * being counted and SATISFIED+UNKNOWN being UNKNOWN), Not, When, Cases, the sound short-circuit
 * rules, the ForEach vs Quantifier onMissing difference, and the common-witness seam.
 */
public class TestObligationCombination {

    private static final PointwiseResult SAT = PointwiseResult.Satisfied.INSTANCE;
    private static final PointwiseResult VIOLATED = PointwiseResult.Violated.INSTANCE;
    private static final PointwiseResult UNKNOWN = PointwiseResult.Unknown.INSTANCE;
    private static final PointwiseResult NA = PointwiseResult.NotApplicable.INSTANCE;
    private static final PointwiseResult UNPROVABLE =
            new PointwiseResult.UnprovablePoint(UnprovableReason.UNSUPPORTED_EXPR);

    /**
     * A seam that can produce a common witness (stands in for the WI7 witness builder).
     */
    private static final WitnessProvider AVAILABLE = branches -> new Object();

    // ----- AllOf -----

    @Test
    public void testAllOfSatisfied() {
        assertEquals(SAT, ObligationCombinator.combineAllOf(List.of(SAT, SAT)));
    }

    @Test
    public void testAllOfViolatedWins() {
        assertEquals(VIOLATED, ObligationCombinator.combineAllOf(List.of(SAT, VIOLATED)));
    }

    @Test
    public void testAllOfViolatedWinsOverUnknown() {
        assertEquals(VIOLATED, ObligationCombinator.combineAllOf(List.of(UNKNOWN, VIOLATED)));
    }

    @Test
    public void testAllOfUnknown() {
        assertEquals(UNKNOWN, ObligationCombinator.combineAllOf(List.of(SAT, UNKNOWN)));
    }

    @Test
    public void testAllOfUnprovableIsUnknownNotFalse() {
        // UNPROVABLE must not be treated as true/false
        assertEquals(UNKNOWN, ObligationCombinator.combineAllOf(List.of(SAT, UNPROVABLE)));
    }

    @Test
    public void testAllOfAllNotApplicable() {
        assertEquals(NA, ObligationCombinator.combineAllOf(List.of(NA, NA)));
    }

    @Test
    public void testAllOfNotApplicableNotCountedAgainstSatisfied() {
        assertEquals(SAT, ObligationCombinator.combineAllOf(List.of(SAT, NA)));
    }

    @Test
    public void testAllOfEmptyIsSatisfied() {
        assertEquals(SAT, ObligationCombinator.combineAllOf(List.of()));
    }

    // ----- AnyOf -----

    @Test
    public void testAnyOfSatisfiedShortCircuit() {
        assertEquals(SAT, ObligationCombinator.combineAnyOf(List.of(VIOLATED, SAT), WitnessProvider.NONE));
    }

    @Test
    public void testAnyOfUnknownDoesNotHideSatisfied() {
        assertEquals(SAT, ObligationCombinator.combineAnyOf(List.of(UNKNOWN, SAT), WitnessProvider.NONE));
    }

    @Test
    public void testAnyOfUnknown() {
        assertEquals(UNKNOWN, ObligationCombinator.combineAnyOf(List.of(VIOLATED, UNKNOWN),
                WitnessProvider.NONE));
    }

    @Test
    public void testAnyOfAllNotApplicable() {
        assertEquals(NA, ObligationCombinator.combineAnyOf(List.of(NA, NA), WitnessProvider.NONE));
    }

    @Test
    public void testAnyOfViolatedWithoutCommonWitnessIsUnprovable() {
        PointwiseResult result = ObligationCombinator.combineAnyOf(List.of(VIOLATED, VIOLATED),
                WitnessProvider.NONE);
        assertTrue(result instanceof PointwiseResult.UnprovablePoint, () -> String.valueOf(result));
        assertEquals(UnprovableReason.COMMON_WITNESS_UNAVAILABLE,
                ((PointwiseResult.UnprovablePoint) result).reason());
    }

    @Test
    public void testAnyOfViolatedWithCommonWitnessIsViolated() {
        assertTrue(ObligationCombinator.combineAnyOf(List.of(VIOLATED, VIOLATED), AVAILABLE)
                instanceof PointwiseResult.Violated);
    }

    @Test
    public void testAnyOfEmptyIsViolatedViaSeam() {
        assertEquals(new PointwiseResult.UnprovablePoint(UnprovableReason.COMMON_WITNESS_UNAVAILABLE),
                ObligationCombinator.combineAnyOf(List.of(), WitnessProvider.NONE));
    }

    // ----- ExactlyOne -----

    @Test
    public void testExactlyOneSatisfied() {
        assertEquals(SAT, ObligationCombinator.combineExactlyOne(List.of(VIOLATED, SAT, VIOLATED),
                WitnessProvider.NONE));
    }

    @Test
    public void testExactlyOneSatisfiedPlusUnknownIsUnknown() {
        assertEquals(UNKNOWN, ObligationCombinator.combineExactlyOne(List.of(SAT, UNKNOWN),
                WitnessProvider.NONE));
    }

    @Test
    public void testExactlyOneMoreThanOneSatisfiedIsViolated() {
        // short-circuit row: >= 2 PROVED -> VIOLATED, via the common-witness seam
        assertTrue(ObligationCombinator.combineExactlyOne(List.of(SAT, SAT), AVAILABLE)
                instanceof PointwiseResult.Violated);
        assertEquals(new PointwiseResult.UnprovablePoint(UnprovableReason.COMMON_WITNESS_UNAVAILABLE),
                ObligationCombinator.combineExactlyOne(List.of(SAT, SAT), WitnessProvider.NONE));
    }

    @Test
    public void testExactlyOneZeroSatisfiedViaSeam() {
        assertEquals(new PointwiseResult.UnprovablePoint(UnprovableReason.COMMON_WITNESS_UNAVAILABLE),
                ObligationCombinator.combineExactlyOne(List.of(VIOLATED, VIOLATED),
                        WitnessProvider.NONE));
        assertTrue(ObligationCombinator.combineExactlyOne(List.of(VIOLATED, VIOLATED), AVAILABLE)
                instanceof PointwiseResult.Violated);
    }

    @Test
    public void testExactlyOneZeroWithUnknownIsUnknown() {
        assertEquals(UNKNOWN, ObligationCombinator.combineExactlyOne(List.of(VIOLATED, UNKNOWN),
                WitnessProvider.NONE));
    }

    @Test
    public void testExactlyOneAllNotApplicable() {
        assertEquals(NA, ObligationCombinator.combineExactlyOne(List.of(NA, NA), WitnessProvider.NONE));
    }

    // ----- Not -----

    @Test
    public void testNotFlipsTruthAndPassesThroughUnknownAndNA() {
        assertEquals(VIOLATED, ObligationCombinator.combineNot(SAT));
        assertEquals(SAT, ObligationCombinator.combineNot(VIOLATED));
        assertEquals(UNKNOWN, ObligationCombinator.combineNot(UNKNOWN));
        assertEquals(NA, ObligationCombinator.combineNot(NA));
    }

    @Test
    public void testNotOfUnprovableStaysUnprovable() {
        assertEquals(UNPROVABLE, ObligationCombinator.combineNot(UNPROVABLE));
    }

    // ----- When -----

    @Test
    public void testWhenGuardViolatedIsNotApplicable() {
        assertEquals(NA, ObligationCombinator.combineWhen(VIOLATED, SAT));
    }

    @Test
    public void testWhenGuardUnknownIsUnknown() {
        assertEquals(UNKNOWN, ObligationCombinator.combineWhen(UNKNOWN, SAT));
        assertEquals(UNKNOWN, ObligationCombinator.combineWhen(UNPROVABLE, SAT));
    }

    @Test
    public void testWhenGuardSatisfiedRunsBody() {
        assertEquals(VIOLATED, ObligationCombinator.combineWhen(SAT, VIOLATED));
        assertEquals(SAT, ObligationCombinator.combineWhen(SAT, SAT));
    }

    // ----- Cases -----

    @Test
    public void testCasesMoreThanOneTrueGuardIsViolated() {
        assertEquals(VIOLATED, ObligationCombinator.combineCases(List.of(SAT, SAT, VIOLATED), SAT, SAT));
    }

    @Test
    public void testCasesUnknownGuardIsUnknown() {
        assertEquals(UNKNOWN, ObligationCombinator.combineCases(List.of(VIOLATED, UNKNOWN), null, SAT));
    }

    @Test
    public void testCasesExactlyOneTrueRunsBranch() {
        assertEquals(VIOLATED, ObligationCombinator.combineCases(List.of(VIOLATED, SAT), VIOLATED, SAT));
    }

    @Test
    public void testCasesZeroTrueWithElseRunsElse() {
        assertEquals(SAT, ObligationCombinator.combineCases(List.of(VIOLATED, VIOLATED), null, SAT));
    }

    @Test
    public void testCasesZeroTrueWithoutElseIsViolated() {
        assertEquals(VIOLATED, ObligationCombinator.combineCases(List.of(VIOLATED, VIOLATED), null, null));
    }

    // ----- ForEach / RuleForAll onMissing -----

    private static Selection selection(SelectionStatus status) {
        return Selection.of(io.nop.constraint.model.ConstraintModelBuilder.listLiteral(
                io.nop.constraint.model.ConstraintModelBuilder.lit(1)), status, List.of());
    }

    @Test
    public void testRuleForAllMissingOrNullIsNotApplicable() {
        assertEquals(NA, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.MISSING),
                List.of(VIOLATED)));
        assertEquals(NA, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.NULL),
                List.of(UNKNOWN)));
    }

    @Test
    public void testRuleForAllEmptyIsSatisfied() {
        assertEquals(SAT, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.EMPTY),
                List.of()));
    }

    @Test
    public void testRuleForAllElementRowsMirrorAllOf() {
        assertEquals(VIOLATED, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.NON_EMPTY),
                List.of(SAT, VIOLATED)));
        assertEquals(UNKNOWN, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.NON_EMPTY),
                List.of(SAT, UNKNOWN)));
        assertEquals(NA, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.NON_EMPTY),
                List.of(NA, NA)));
        assertEquals(SAT, ObligationCombinator.combineRuleForAll(selection(SelectionStatus.NON_EMPTY),
                List.of(SAT, NA)));
    }

    // ----- Quantifier onMissing -----

    @Test
    public void testQuantifierMissingOrNullIsUnprovablePath() {
        // RuleForAll is NOT_APPLICABLE while quantifiers are UNPROVABLE(MISSING_DOMAIN) — the
        // ForEach vs ConstraintQuantifier difference carried by the constructor
        PointwiseResult result = ObligationCombinator.combineQuantifier(
                selection(SelectionStatus.MISSING),
                ObligationCombinator.QuantifierPosition.FOR_ALL, WitnessProvider.NONE, List.of());
        assertTrue(result instanceof PointwiseResult.UnprovablePoint, () -> String.valueOf(result));
        assertEquals(UnprovableReason.MISSING_DOMAIN,
                ((PointwiseResult.UnprovablePoint) result).reason());
        assertEquals(
                new PointwiseResult.UnprovablePoint(UnprovableReason.MISSING_DOMAIN),
                ObligationCombinator.combineQuantifier(selection(SelectionStatus.NULL),
                        ObligationCombinator.QuantifierPosition.EXISTS, WitnessProvider.NONE,
                        List.of()));
    }

    @Test
    public void testQuantifierEmptyDomainVacuousPerKind() {
        Selection empty = selection(SelectionStatus.EMPTY);
        assertEquals(SAT, ObligationCombinator.combineQuantifier(empty,
                ObligationCombinator.QuantifierPosition.FOR_ALL, WitnessProvider.NONE, List.of()));
        assertEquals(VIOLATED, ObligationCombinator.combineQuantifier(empty,
                ObligationCombinator.QuantifierPosition.EXISTS, WitnessProvider.NONE, List.of()));
        assertEquals(SAT, ObligationCombinator.combineQuantifier(empty,
                ObligationCombinator.QuantifierPosition.NONE, WitnessProvider.NONE, List.of()));
    }

    @Test
    public void testQuantifierNonEmptyPerKind() {
        Selection nonEmpty = selection(SelectionStatus.NON_EMPTY);
        assertEquals(SAT, ObligationCombinator.combineQuantifier(nonEmpty,
                ObligationCombinator.QuantifierPosition.FOR_ALL, WitnessProvider.NONE,
                List.of(SAT, NA)));
        assertEquals(SAT, ObligationCombinator.combineQuantifier(nonEmpty,
                ObligationCombinator.QuantifierPosition.EXISTS, WitnessProvider.NONE,
                List.of(VIOLATED, SAT)));
        assertEquals(VIOLATED, ObligationCombinator.combineQuantifier(nonEmpty,
                ObligationCombinator.QuantifierPosition.NONE, WitnessProvider.NONE,
                List.of(VIOLATED, SAT)));
        assertEquals(SAT, ObligationCombinator.combineQuantifier(nonEmpty,
                ObligationCombinator.QuantifierPosition.NONE, WitnessProvider.NONE,
                List.of(VIOLATED, VIOLATED)));
    }

    // ----- pointwise value hygiene -----

    @Test
    public void testUnprovablePointIsNeverATruthValue() {
        // UNPROVABLE is its own value: distinct from satisfied, violated, unknown and NA
        assertTrue(!(UNPROVABLE instanceof PointwiseResult.Satisfied));
        assertTrue(!(UNPROVABLE instanceof PointwiseResult.Violated));
        assertTrue(!(UNPROVABLE instanceof PointwiseResult.Unknown));
        assertTrue(!(UNPROVABLE instanceof PointwiseResult.NotApplicable));
        // and it is never silently turned into a truth value by the combinator's Not row
        assertEquals(UNPROVABLE, ObligationCombinator.combineNot(UNPROVABLE));
    }
}
