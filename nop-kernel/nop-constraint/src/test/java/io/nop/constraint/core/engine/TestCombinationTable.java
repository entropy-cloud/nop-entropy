/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.FactResult;
import io.nop.constraint.core.IFactResolver;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.nop.constraint.core.engine.EngineTestSupport.assertNotApplicable;
import static io.nop.constraint.core.engine.EngineTestSupport.assertSatisfied;
import static io.nop.constraint.core.engine.EngineTestSupport.assertUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.assertViolated;
import static io.nop.constraint.core.engine.EngineTestSupport.notApplicableRule;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static io.nop.constraint.core.engine.EngineTestSupport.runUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.satisfiedRule;
import static io.nop.constraint.core.engine.EngineTestSupport.unknownRule;
import static io.nop.constraint.core.engine.EngineTestSupport.violatedRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Red-green tests for the composition table rows of design
 * {@code ai-dev/design/nop-constraint/02-model-semantics.md} section 5.2: AllOf, AnyOf, ExactlyOne
 * (including the SATISFIED+UNKNOWN combination and NOT_APPLICABLE not being counted), Not, When,
 * Cases and the {@code isValid()} projection.
 */
public class TestCombinationTable {

    // ----- AllOf -----

    @Test
    public void testAllOfViolated() {
        assertViolated(run(ConstraintModelBuilder.allOf(satisfiedRule(), violatedRule()), null));
    }

    @Test
    public void testAllOfUnknown() {
        assertUnknown(runUnknown(ConstraintModelBuilder.allOf(satisfiedRule(), unknownRule())));
    }

    @Test
    public void testAllOfViolatedWinsOverUnknown() {
        assertViolated(runUnknown(ConstraintModelBuilder.allOf(unknownRule(), violatedRule())));
    }

    @Test
    public void testAllOfAllNotApplicable() {
        assertNotApplicable(run(ConstraintModelBuilder.allOf(notApplicableRule(), notApplicableRule()),
                null));
    }

    @Test
    public void testAllOfSatisfied() {
        assertSatisfied(run(ConstraintModelBuilder.allOf(satisfiedRule(), satisfiedRule()), null));
    }

    @Test
    public void testAllOfKeepsNotApplicableWhenMixedWithSatisfied() {
        // NOT_APPLICABLE is not SATISFIED but the mixed group still evaluates as SATISFIED
        assertSatisfied(run(ConstraintModelBuilder.allOf(satisfiedRule(), notApplicableRule()), null));
    }

    // ----- AnyOf -----

    @Test
    public void testAnyOfSatisfied() {
        assertSatisfied(run(ConstraintModelBuilder.anyOf(violatedRule(), satisfiedRule()), null));
    }

    @Test
    public void testAnyOfViolated() {
        ConstraintResult result = run(ConstraintModelBuilder.anyOf(violatedRule(), violatedRule()),
                null);
        assertViolated(result);
        // the AnyOf aggregate keeps all branch causes; identical leaf checks at the same data path
        // merge by the dedup key inside the causes
        assertEquals(1, result.diagnostics().size(), () -> String.valueOf(result.diagnostics()));
        io.nop.constraint.model.ConstraintDiagnostic aggregate = result.diagnostics().get(0);
        assertEquals("nop.constraint.anyOf", aggregate.code());
        assertEquals(2, aggregate.causes().size(), "AnyOf must keep all branch causes");
    }

    @Test
    public void testAnyOfUnknown() {
        assertUnknown(runUnknown(ConstraintModelBuilder.anyOf(violatedRule(), unknownRule())));
    }

    @Test
    public void testAnyOfAllNotApplicable() {
        assertNotApplicable(run(ConstraintModelBuilder.anyOf(notApplicableRule(), notApplicableRule()),
                null));
    }

    @Test
    public void testAnyOfUnknownDoesNotHideSatisfied() {
        assertSatisfied(runUnknown(ConstraintModelBuilder.anyOf(unknownRule(), satisfiedRule())));
    }

    // ----- ExactlyOne -----

    @Test
    public void testExactlyOneSatisfied() {
        assertSatisfied(run(
                ConstraintModelBuilder.exactlyOne(violatedRule(), satisfiedRule(), violatedRule()),
                null));
    }

    @Test
    public void testExactlyOneZeroSatisfied() {
        ConstraintResult result = run(ConstraintModelBuilder.exactlyOne(violatedRule(), violatedRule()),
                null);
        assertViolated(result);
        assertEquals(1, result.diagnostics().size());
        assertEquals("zero", result.diagnostics().get(0).params().get("reason"));
    }

    @Test
    public void testExactlyOneMultipleSatisfied() {
        ConstraintResult result = run(
                ConstraintModelBuilder.exactlyOne(satisfiedRule(), satisfiedRule(), violatedRule()),
                null);
        assertViolated(result);
        assertEquals("multiple", result.diagnostics().get(0).params().get("reason"));
    }

    @Test
    public void testExactlyOneSatisfiedPlusUnknownIsUnknown() {
        assertUnknown(runUnknown(
                ConstraintModelBuilder.exactlyOne(satisfiedRule(), unknownRule(), violatedRule())));
    }

    @Test
    public void testExactlyOneZeroPlusUnknownIsUnknown() {
        assertUnknown(runUnknown(
                ConstraintModelBuilder.exactlyOne(violatedRule(), unknownRule(), violatedRule())));
    }

    @Test
    public void testExactlyOneAllNotApplicable() {
        assertNotApplicable(run(
                ConstraintModelBuilder.exactlyOne(notApplicableRule(), notApplicableRule()), null));
    }

    // ----- Not -----

    @Test
    public void testNotViolatedBecomesSatisfied() {
        assertSatisfied(run(ConstraintModelBuilder.notRule(violatedRule()), null));
    }

    @Test
    public void testNotSatisfiedBecomesViolatedWithOrigin() {
        ConstraintResult result = run(ConstraintModelBuilder.notRule(satisfiedRule()), null);
        assertViolated(result);
        assertEquals(1, result.diagnostics().size());
        assertEquals("nop.constraint.not", result.diagnostics().get(0).code());
        assertTrue(result.diagnostics().get(0).params().containsKey("origin"),
                "Not failure must carry the negated predicate origin");
    }

    @Test
    public void testNotUnknownStaysUnknown() {
        assertUnknown(runUnknown(ConstraintModelBuilder.notRule(unknownRule())));
    }

    @Test
    public void testNotNotApplicableStaysNotApplicable() {
        // Not of a non-pure rule cannot pass the compiler; the row is exercised on a raw canonical
        // model to pin the engine's four-valued table
        assertNotApplicable(EngineTestSupport.runRaw(ConstraintModelBuilder.notRule(notApplicableRule()),
                null));
    }

    // ----- When -----

    @Test
    public void testWhenGuardFalseIsNotApplicable() {
        assertNotApplicable(run(
                ConstraintModelBuilder.whenRule(ConstraintModelBuilder.boolLit(false),
                        ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(false))),
                null));
    }

    @Test
    public void testWhenGuardUnknownIsUnknown() {
        assertUnknown(runUnknown(
                ConstraintModelBuilder.whenRule(unknownRuleBool(),
                        ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(true)))));
    }

    @Test
    public void testWhenGuardTrueRunsBody() {
        assertViolated(run(
                ConstraintModelBuilder.whenRule(ConstraintModelBuilder.boolLit(true),
                        ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(false))),
                null));
    }

    private static io.nop.constraint.model.BoolExpr unknownRuleBool() {
        return ConstraintModelBuilder.factBool("unknown", List.of());
    }

    // ----- Cases -----

    @Test
    public void testCasesMultipleTrueGuardsIsViolated() {
        ConstraintResult result = run(
                ConstraintModelBuilder.cases(List.of(
                        ConstraintModelBuilder.guarded(ConstraintModelBuilder.boolLit(true),
                                satisfiedRule()),
                        ConstraintModelBuilder.guarded(ConstraintModelBuilder.boolLit(true),
                                satisfiedRule())), null), null);
        assertViolated(result);
        assertEquals(2, result.diagnostics().get(0).params().get("matched"));
    }

    @Test
    public void testCasesUnknownGuardIsUnknown() {
        assertUnknown(runUnknown(
                ConstraintModelBuilder.cases(List.of(
                        ConstraintModelBuilder.guarded(unknownRuleBool(), satisfiedRule())), null)));
    }

    @Test
    public void testCasesExactlyOneTrueRunsBranch() {
        assertViolated(run(
                ConstraintModelBuilder.cases(List.of(
                        ConstraintModelBuilder.guarded(ConstraintModelBuilder.boolLit(false),
                                satisfiedRule()),
                        ConstraintModelBuilder.guarded(ConstraintModelBuilder.boolLit(true),
                                violatedRule())), null), null));
    }

    @Test
    public void testCasesZeroTrueRunsElse() {
        assertSatisfied(run(
                ConstraintModelBuilder.cases(List.of(
                        ConstraintModelBuilder.guarded(ConstraintModelBuilder.boolLit(false),
                                violatedRule())), satisfiedRule()), null));
    }

    @Test
    public void testCasesZeroTrueWithoutElseIsViolated() {
        ConstraintResult result = run(
                ConstraintModelBuilder.cases(List.of(
                        ConstraintModelBuilder.guarded(ConstraintModelBuilder.boolLit(false),
                                satisfiedRule())), null), null);
        assertViolated(result);
        assertEquals("nop.constraint.cases", result.diagnostics().get(0).code());
    }

    // ----- isValid projection -----

    @Test
    public void testIsValidProjection() {
        // NOT_APPLICABLE -> true, UNKNOWN -> false, VIOLATED -> false
        assertTrue(run(notApplicableRule(), null).isValid());
        assertFalse(runUnknown(unknownRule()).isValid());
        assertFalse(run(violatedRule(), null).isValid());
        assertTrue(run(satisfiedRule(), null).isValid());
    }

    @Test
    public void testSyncPendingFactDoesNotBlock() {
        IFactResolver pendingResolver = (name, args) -> FactResult.pending();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                EngineTestSupport.model(unknownRule()),
                EngineTestSupport.contextWithFacts(pendingResolver));
        assertUnknown(result);
    }
}
