/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.FactResult;
import io.nop.constraint.core.IFactResolver;
import io.nop.constraint.model.ApplicabilityKind;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared helpers for the engine tests: models are compiled through the WI2 compiler from builder
 * drafts (so tests exercise the same canonical plan the engine consumes in production).
 */
public class EngineTestSupport {

    private EngineTestSupport() {
    }

    /**
     * Compiles a root rule into a canonical model (no schema reference: the plain-object schema is
     * used).
     */
    public static ConstraintModel model(ConstraintRule rootRule) {
        io.nop.constraint.model.ConstraintModelDraft draft = new io.nop.constraint.model.ConstraintModelDraft();
        draft.setTargetType("test.Object");
        // the fact 'unknown' backs the UNKNOWN-result helper rules used across the suite
        for (String fact : java.util.Arrays.asList("unknown", "f", "answer", "u"))
            draft.addFactDeclaration(ConstraintModelBuilder.factDecl(fact, java.util.List.of(),
                    io.nop.constraint.model.TypeRef.DYNAMIC, false));
        draft.addFactDeclaration(ConstraintModelBuilder.factDecl("farg", java.util.List.of("string"),
                io.nop.constraint.model.TypeRef.DYNAMIC, false));
        draft.setRootRule(rootRule);
        return new io.nop.constraint.core.ConstraintModelCompiler().compile(draft);
    }

    /**
     * Assembles a canonical model without the compiler's validation pass; used for engine-only
     * semantics the authoring surface cannot express (e.g. Not of a non-pure rule).
     */
    public static ConstraintModel rawModel(ConstraintRule rootRule) {
        io.nop.constraint.model.ConstraintModelDraft draft = new io.nop.constraint.model.ConstraintModelDraft();
        draft.setTargetType("test.Object");
        draft.setRootRule(rootRule);
        return io.nop.constraint.model.ConstraintModels.asCanonical(draft);
    }

    public static ConstraintResult runRaw(ConstraintRule rootRule, Object value) {
        return io.nop.constraint.core.engine.ConstraintEngine.validate(value, rawModel(rootRule), context());
    }

    public static ConstraintValidationContext context() {
        return ConstraintValidationContext.builder().build();
    }

    public static ConstraintValidationContext context(Map<String, Object> params) {
        return ConstraintValidationContext.builder().params(params).build();
    }

    public static ConstraintResult run(ConstraintRule rootRule, Object value) {
        return io.nop.constraint.core.engine.ConstraintEngine.validate(value, model(rootRule), context());
    }

    public static ConstraintValidationContext contextWithFacts(IFactResolver facts) {
        return ConstraintValidationContext.builder().facts(facts).build();
    }

    /**
     * A rule set that is NOT_APPLICABLE: a When guard that is literally false.
     */
    public static ConstraintRule notApplicableRule() {
        return ConstraintModelBuilder.whenRule(ConstraintModelBuilder.boolLit(false),
                ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(true)));
    }

    /**
     * A rule set that is SATISFIED: a literal true check.
     */
    public static ConstraintRule satisfiedRule() {
        return ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(true));
    }

    /**
     * A rule set that is VIOLATED: a literal false check.
     */
    public static ConstraintRule violatedRule() {
        return ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(false));
    }

    /**
     * A rule that evaluates to UNKNOWN through a failed fact.
     */
    public static ConstraintRule unknownRule() {
        return ConstraintModelBuilder.check(ConstraintModelBuilder.factBool("unknown", List.of()));
    }

    public static IFactResolver errorFacts() {
        return (name, args) -> FactResult.error();
    }

    public static ConstraintValidationContext unknownContext() {
        return contextWithFacts(errorFacts());
    }

    public static ConstraintResult runUnknown(ConstraintRule rootRule) {
        return io.nop.constraint.core.engine.ConstraintEngine.validate(null, model(rootRule),
                unknownContext());
    }

    public static void assertSatisfied(ConstraintResult result) {
        assertEquals(io.nop.constraint.model.EvalOutcome.SATISFIED, result.outcome(),
                () -> "expected SATISFIED but got " + result.outcome() + " with " + result.diagnostics());
        assertEquals(ApplicabilityKind.APPLICABLE, result.applicability().kind());
        assertTrue(result.isValid());
        assertTrue(result.isApplicable());
    }

    public static void assertViolated(ConstraintResult result) {
        assertEquals(io.nop.constraint.model.EvalOutcome.VIOLATED, result.outcome(),
                () -> "expected VIOLATED but got " + result.outcome());
        assertEquals(ApplicabilityKind.APPLICABLE, result.applicability().kind());
        assertFalse(result.isValid());
        assertTrue(result.isApplicable());
    }

    public static void assertUnknown(ConstraintResult result) {
        assertEquals(io.nop.constraint.model.EvalOutcome.UNKNOWN, result.outcome(),
                () -> "expected UNKNOWN but got " + result.outcome() + " with " + result.diagnostics());
        assertEquals(ApplicabilityKind.UNKNOWN, result.applicability().kind());
        assertFalse(result.isValid());
    }

    public static void assertNotApplicable(ConstraintResult result) {
        assertEquals(io.nop.constraint.model.EvalOutcome.SATISFIED, result.outcome(),
                () -> "expected projected SATISFIED for NOT_APPLICABLE but got " + result.outcome());
        assertEquals(ApplicabilityKind.NOT_APPLICABLE, result.applicability().kind());
        assertTrue(result.isValid(), "NOT_APPLICABLE must be accepted by isValid()");
        assertFalse(result.isApplicable());
    }
}
