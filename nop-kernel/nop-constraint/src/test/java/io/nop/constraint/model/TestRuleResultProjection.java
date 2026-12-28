/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the full four-row projection table from
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 5.1:
 * {@code RuleResult -> (EvalOutcome, Applicability)}.
 */
public class TestRuleResultProjection {

    @Test
    public void testSatisfiedProjectsToSatisfiedApplicable() {
        assertRow(RuleResult.SATISFIED, EvalOutcome.SATISFIED, ApplicabilityKind.APPLICABLE, null);
    }

    @Test
    public void testViolatedProjectsToViolatedApplicable() {
        assertRow(RuleResult.VIOLATED, EvalOutcome.VIOLATED, ApplicabilityKind.APPLICABLE, null);
    }

    @Test
    public void testUnknownProjectsToUnknownUnknownWithReason() {
        assertRow(RuleResult.UNKNOWN, EvalOutcome.UNKNOWN, ApplicabilityKind.UNKNOWN,
                "rule result is UNKNOWN");
    }

    @Test
    public void testNotApplicableProjectsToSatisfiedNotApplicableWithReason() {
        assertRow(RuleResult.NOT_APPLICABLE, EvalOutcome.SATISFIED, ApplicabilityKind.NOT_APPLICABLE,
                "rule result is NOT_APPLICABLE");
    }

    @Test
    public void testProjectionFeedsConstraintResult() {
        ConstraintResult result = ConstraintResult.of(RuleResult.NOT_APPLICABLE, List.of(), null);
        assertTrue(result.isValid());
        assertEquals(EvalOutcome.SATISFIED, result.outcome());
        assertTrue(!result.isApplicable());

        ConstraintResult unknown = ConstraintResult.of(RuleResult.UNKNOWN, List.of(), "summary");
        assertTrue(!unknown.isValid());
        assertTrue(!unknown.isApplicable());
        assertEquals("summary", unknown.summary());

        ConstraintResult violated = ConstraintResult.of(RuleResult.VIOLATED, List.of(), null);
        assertTrue(violated.isApplicable());
        assertTrue(!violated.isValid());
    }

    @Test
    public void testApplicabilityValueContract() {
        assertSame(Applicability.APPLICABLE, Applicability.APPLICABLE);
        assertNull(Applicability.APPLICABLE.reason());
        assertEquals(ApplicabilityKind.APPLICABLE, Applicability.APPLICABLE.kind());

        Applicability na = Applicability.notApplicable("guard is false");
        assertEquals(ApplicabilityKind.NOT_APPLICABLE, na.kind());
        assertEquals("guard is false", na.reason());

        Applicability unknown = Applicability.unknown("domain missing");
        assertEquals(ApplicabilityKind.UNKNOWN, unknown.kind());
        assertEquals("domain missing", unknown.reason());
    }

    private void assertRow(RuleResult ruleResult, EvalOutcome expectedOutcome,
                           ApplicabilityKind expectedKind, String expectedReason) {
        assertEquals(expectedOutcome, ruleResult.toEvalOutcome());
        Applicability applicability = ruleResult.toApplicability();
        assertEquals(expectedKind, applicability.kind());
        if (expectedReason == null)
            assertNull(applicability.reason());
        else
            assertEquals(expectedReason, applicability.reason());
    }
}
