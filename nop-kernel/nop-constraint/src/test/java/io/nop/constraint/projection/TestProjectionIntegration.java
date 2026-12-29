/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.projection;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.core.proof.CheckVerdict;
import io.nop.constraint.core.proof.ConstraintObligationLowerer;
import io.nop.constraint.core.proof.LoweringResult;
import io.nop.constraint.core.proof.ProofAssumptions;
import io.nop.constraint.core.proof.ProofBounds;
import io.nop.constraint.core.proof.ProofResult;
import io.nop.constraint.core.proof.ReferenceProofAdapter;
import io.nop.constraint.core.proof.UnprovableReason;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.EvalOutcome;
import io.nop.constraint.model.dsl.ProjectionDslModel;
import io.nop.constraint.model.dsl.ProjectionFieldDsl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI9 full-chain tests: projection computes the DTO value tree, the constraint model with the
 * matching target type validates the DTO through the inlined (declared-derived) plan, diagnostics
 * point at DTO fields, and the proof face proves pure field exprs while external forms are
 * {@code UNPROVABLE(UNSUPPORTED_EXPR)}.
 */
public class TestProjectionIntegration {

    private ProjectionModel projection() {
        ProjectionDslModel dsl = new ProjectionDslModel();
        dsl.setSourceType("app.Order");
        dsl.setTargetType("test.Dto");
        for (String[] field : new String[][]{{"price", "price"}, {"qty", "qty"},
                {"total", "price * qty"}, {"stamp", "Now()"}}) {
            ProjectionFieldDsl fieldDsl = new ProjectionFieldDsl();
            fieldDsl.setName(field[0]);
            fieldDsl.setExpr(field[1]);
            dsl.getFields().add(fieldDsl);
        }
        return new ProjectionModelCompiler().compile(dsl);
    }

    private ConstraintModelDraft baseDraft(ConstraintRule rootRule) {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType("test.Dto");
        draft.setRootRule(rootRule);
        return draft;
    }

    @Test
    public void testProjectionFeedsEngineValidationOfDto() {
        ProjectionModel projection = pureProjection();
        Map<String, Object> source = Map.of("price", 100, "qty", 2);

        // projection results really enter the engine: the DTO map is the validated value
        Map<String, Object> dto = new ProjectionEvaluator(projection)
                .evaluate(source, Map.of()).values();
        assertEquals(3, dto.size());

        ProjectionConstraintInliner inliner = new ProjectionConstraintInliner();
        ConstraintModel inlined = inliner.compileInlined(projection,
                baseDraft(check(compare(CompareOp.GT,
                        valNav(valVar("$this"), prop("total")), lit(0)))));

        // projection results really enter the engine: the DTO map is the validated value
        ConstraintResult result = ConstraintEngine.validate(dto, inlined,
                ConstraintValidationContext.builder().build());
        assertEquals(EvalOutcome.SATISFIED, result.outcome());
        assertTrue(result.diagnostics().isEmpty());
    }

    @Test
    public void testViolationDiagnosticPointsAtDtoField() {
        ProjectionModel projection = pureProjection();
        Map<String, Object> dto = new ProjectionEvaluator(projection)
                .evaluate(Map.of("price", -5, "qty", 2), Map.of()).values();

        ProjectionConstraintInliner inliner = new ProjectionConstraintInliner();
        ConstraintModel inlined = inliner.compileInlined(projection,
                baseDraft(check(compare(CompareOp.GT,
                        valNav(valVar("$this"), prop("total")), lit(0)))));

        ConstraintResult result = ConstraintEngine.validate(dto, inlined,
                ConstraintValidationContext.builder().build());
        assertEquals(EvalOutcome.VIOLATED, result.outcome());
        assertFalse(result.diagnostics().isEmpty());
        assertEquals("total", result.diagnostics().get(0).dataPath().value(),
                "diagnostic dataPath must point at the DTO field");
    }

    @Test
    public void testInlinerDoesNotMutateOriginalsAndRequiresMatchingTargetType() {
        ProjectionModel projection = pureProjection();
        ConstraintModelDraft base = baseDraft(check(compare(CompareOp.GT,
                valNav(valVar("$this"), prop("total")), lit(0))));
        ConstraintModel baseCompiled = new ConstraintModelCompiler().compile(base);
        assertTrue(baseCompiled.derivedProperties().isEmpty());

        ProjectionConstraintInliner inliner = new ProjectionConstraintInliner();
        ConstraintModel inlined = inliner.compileInlined(projection, base);
        // identity passthrough fields (price, qty) stay plain DTO keys; only the computed
        // field (total) is declared as a derived property
        assertEquals(1, inlined.derivedProperties().size());
        assertEquals("total", inlined.derivedProperties().get(0).name());
        // the original compiled base stays untouched
        assertTrue(baseCompiled.derivedProperties().isEmpty());
        assertNotSame(inlined, baseCompiled);

        ConstraintModelDraft mismatch = new ConstraintModelDraft();
        mismatch.setTargetType("other.Type");
        assertThrows(IllegalArgumentException.class, () -> inliner.inline(projection, mismatch));
    }

    @Test
    public void testProjectionOriginsCarryProjectionRole() {
        ProjectionModel projection = pureProjection();
        Map<String, io.nop.constraint.core.proof.Origin> origins =
                new ProjectionConstraintInliner().projectionOrigins(projection);
        assertEquals(3, origins.size());
        for (Map.Entry<String, io.nop.constraint.core.proof.Origin> entry : origins.entrySet()) {
            assertEquals(entry.getKey(), entry.getValue().nodeId(),
                    "projection origin nodeId must be the DTO field name");
            assertEquals(io.nop.constraint.core.proof.OriginRole.PROJECTION, entry.getValue().role());
        }
    }

    @Test
    public void testPureFieldExprIsProvableOnInlinedModel() {
        ProjectionModel projection = pureProjection();
        ProjectionConstraintInliner inliner = new ProjectionConstraintInliner();
        ConstraintModel inlined = inliner.compileInlined(projection,
                baseDraft(check(compare(CompareOp.EQ, derived("total"), lit(200)))));

        LoweringResult lowered = new ConstraintObligationLowerer(inlined).lowerRoot();
        LoweringResult.Obligations obligations = assertInstanceOf(LoweringResult.Obligations.class,
                lowered, "a pure declared derived property must lower to solvable obligations");
        assertEquals(1, obligations.obligations().size());

        ProofResult proof = new ReferenceProofAdapter().solve(obligations.obligations().get(0),
                ProofAssumptions.ofGroundDomain(List.of(Map.of("price", 100, "qty", 2))),
                ProofBounds.DEFAULT);
        assertEquals(CheckVerdict.PROVED, proof.verdict(),
                () -> "pure projection field expr must be provable, got " + proof.reason());
    }

    @Test
    public void testExternalFormIsUnprovableUnsupportedExpr() {
        // stamp = Now(): external/non-deterministic form, inlined as an OPAQUE derived property
        ProjectionModel projection = projection();
        ProjectionConstraintInliner inliner = new ProjectionConstraintInliner();
        ConstraintModel inlined = inliner.compileInlined(projection,
                baseDraft(check(compare(CompareOp.EQ, derived("stamp"), lit(0)))));

        assertTrue(inlined.derivedProperties().stream()
                        .anyMatch(property -> "stamp".equals(property.name()) && property.opaque()),
                "the external-form field must be inlined as an opaque derived property");

        LoweringResult lowered = new ConstraintObligationLowerer(inlined).lowerRoot();
        LoweringResult.Unprovable unprovable = assertInstanceOf(LoweringResult.Unprovable.class,
                lowered, "an opaque declared derived property must lower to UNPROVABLE");
        assertEquals(UnprovableReason.UNSUPPORTED_EXPR, unprovable.reason());
    }

    @Test
    public void testProjectionDoesNotReplaceCollectionSemantics() {
        // projection only computes the value tree; it never judges collection legality
        ProjectionDslModel dsl = new ProjectionDslModel();
        dsl.setSourceType("app.Order");
        dsl.setTargetType("test.Dto");
        ProjectionFieldDsl field = new ProjectionFieldDsl();
        field.setName("items");
        field.setExpr("items");
        dsl.getFields().add(field);
        ProjectionModel projection = new ProjectionModelCompiler().compile(dsl);

        java.util.List<String> items = java.util.List.of("a", "b", "c");
        Map<String, Object> dto = new ProjectionEvaluator(projection)
                .evaluate(Map.of("items", items), Map.of()).values();
        assertEquals(items, dto.get("items"));

        // collection legality stays engine-side: a CollectionCheck on the projected collection
        // value violates, while the projection itself computed the tree without judging it
        ConstraintModel model = new ConstraintModelCompiler().compile(baseDraft(
                ConstraintModelBuilder.collectionCheck(ConstraintModelBuilder.sizeSpec(1, 2))));
        ConstraintResult result = ConstraintEngine.validate(items, model,
                ConstraintValidationContext.builder().build());
        assertEquals(EvalOutcome.VIOLATED, result.outcome());
    }

    private ProjectionModel pureProjection() {
        ProjectionDslModel dsl = new ProjectionDslModel();
        dsl.setSourceType("app.Order");
        dsl.setTargetType("test.Dto");
        for (String[] field : new String[][]{{"price", "price"}, {"qty", "qty"},
                {"total", "price * qty"}}) {
            ProjectionFieldDsl fieldDsl = new ProjectionFieldDsl();
            fieldDsl.setName(field[0]);
            fieldDsl.setExpr(field[1]);
            dsl.getFields().add(fieldDsl);
        }
        return new ProjectionModelCompiler().compile(dsl);
    }
}
