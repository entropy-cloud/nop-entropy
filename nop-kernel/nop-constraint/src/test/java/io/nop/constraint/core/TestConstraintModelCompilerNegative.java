/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintDerivedProperty;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.model.dsl.ConstraintDerivedPropertyDsl;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.constraint.model.dsl.ConstraintExprDsl;
import io.nop.constraint.model.dsl.ConstraintRuleDsl;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compiler semantic negative matrix (roadmap WI2 / M0 exit criteria): every listed invalid model is
 * rejected with a structured {@link ConstraintCompileError} carrying a module-local code and a
 * SourceRef. Structural-only violations that the canonical graph cannot represent (multiple
 * {@code <when>} children, {@code when=} / {@code expr=} attribute shorthands) are rejected at the
 * xdef layer and pinned by {@code TestConstraintModelParse}.
 */
public class TestConstraintModelCompilerNegative extends BaseTestCase {

    private final ConstraintModelCompiler compiler = new ConstraintModelCompiler();

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private ConstraintCompileError firstError(ConstraintModelDraft draft) {
        List<ConstraintCompileError> errors = compiler.collectErrors(draft);
        assertFalse(errors.isEmpty(), "expected at least one compile error");
        return errors.get(0);
    }

    private ConstraintCompileError firstError(ConstraintDslModel model) {
        List<ConstraintCompileError> errors = compiler.collectErrors(model);
        assertFalse(errors.isEmpty(), "expected at least one compile error");
        return errors.get(0);
    }

    private ConstraintModelDraft validDraft() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("app.Order");
        builder.schema("/app/order.xmeta");
        builder.param("maxItems", null);
        builder.factDecl(ConstraintModelBuilder.factDecl("customerTier", List.of("string"),
                TypeRef.of("string"), false));
        builder.rootRule(ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(Boolean.TRUE)));
        return builder.build();
    }

    // ----- ref resolution -----

    @Test
    public void testUnknownRefSetIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Order"), Map.of(),
                List.of(ConstraintModelBuilder.ref("Missing", Map.of()))));
        draft.setRootRule(ConstraintModelBuilder.ref("A", Map.of()));
        ConstraintCompileError error = firstError(draft);
        assertEquals(ConstraintCompileError.REF_UNKNOWN_SET, error.getCode());
        assertNotNull(error.getSource());
    }

    @Test
    public void testRefCycleIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Order"), Map.of(),
                List.of(ConstraintModelBuilder.ref("B", Map.of()))));
        draft.addConstraintSet(ConstraintModelsBridge.setOf("B", TypeRef.of("app.Order"), Map.of(),
                List.of(ConstraintModelBuilder.ref("A", Map.of()))));
        draft.setRootRule(ConstraintModelBuilder.ref("A", Map.of()));
        assertEquals(ConstraintCompileError.REF_CYCLE, firstError(draft).getCode());
    }

    @Test
    public void testRefUnknownArgIsRejected() {
        ConstraintModelDraft draft = validDraft();
        Map<String, Object> setParams = new java.util.LinkedHashMap<>();
        setParams.put("minQty", null);
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Order"),
                setParams, List.of(checkTrue())));
        draft.setRootRule(ConstraintModelBuilder.ref("A", Map.of("bogus",
                ConstraintModelBuilder.lit(1))));
        assertEquals(ConstraintCompileError.REF_UNKNOWN_ARG, firstError(draft).getCode());
    }

    @Test
    public void testRefMissingRequiredArgIsRejected() {
        ConstraintModelDraft draft = validDraft();
        Map<String, Object> setParams = new java.util.LinkedHashMap<>();
        setParams.put("minQty", null);
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Order"),
                setParams, List.of(checkTrue())));
        draft.setRootRule(ConstraintModelBuilder.ref("A", Map.of()));
        assertEquals(ConstraintCompileError.REF_MISSING_ARG, firstError(draft).getCode());
    }

    // ----- subject assignability -----

    @Test
    public void testSubjectTypeMismatchIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Customer"), Map.of(),
                List.of(checkTrue())));
        draft.setRootRule(ConstraintModelBuilder.ref("A", Map.of()));
        assertEquals(ConstraintCompileError.SUBJECT_TYPE_MISMATCH, firstError(draft).getCode());
    }

    @Test
    public void testDynamicSubjectTypeIsAllowed() {
        ConstraintModelDraft draft = validDraft();
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.DYNAMIC, Map.of(),
                List.of(checkTrue())));
        draft.setRootRule(ConstraintModelBuilder.ref("A", Map.of()));
        List<ConstraintCompileError> errors = compiler.collectErrors(draft);
        assertTrue(errors.isEmpty(), () -> "unexpected errors: " + errors);
    }

    // ----- purity -----

    @Test
    public void testNotOfWhenIsRejectedAsImpure() {
        ConstraintModelDraft draft = validDraft();
        ConstraintRule when = ConstraintModelBuilder.whenRule(ConstraintModelBuilder.boolLit(Boolean.TRUE),
                checkTrue());
        draft.setRootRule(ConstraintModelBuilder.notRule(when));
        assertEquals(ConstraintCompileError.NOT_PURITY, firstError(draft).getCode());
    }

    @Test
    public void testNotOfImpureRefIsRejected() {
        ConstraintModelDraft draft = validDraft();
        ConstraintRule when = ConstraintModelBuilder.whenRule(ConstraintModelBuilder.boolLit(Boolean.TRUE),
                checkTrue());
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Order"), Map.of(),
                List.of(when)));
        draft.setRootRule(ConstraintModelBuilder.notRule(ConstraintModelBuilder.ref("A", Map.of())));
        assertEquals(ConstraintCompileError.NOT_PURITY, firstError(draft).getCode());
    }

    @Test
    public void testNotOfPureRefAndLetIsAccepted() {
        ConstraintModelDraft draft = validDraft();
        draft.addConstraintSet(ConstraintModelsBridge.setOf("A", TypeRef.of("app.Order"), Map.of(),
                List.of(checkTrue())));
        ConstraintRule let = ConstraintModelBuilder.letRule("t",
                ConstraintModelBuilder.lit(1), checkTrue());
        draft.setRootRule(ConstraintModelBuilder.notRule(
                ConstraintModelBuilder.allOf(let,
                        ConstraintModelBuilder.notRule(ConstraintModelBuilder.ref("A", Map.of())))));
        List<ConstraintCompileError> errors = compiler.collectErrors(draft);
        assertTrue(errors.isEmpty(), () -> "unexpected errors: " + errors);
    }

    // ----- expression typing -----

    @Test
    public void testNonBooleanLiteralInBoolPositionIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setRules(List.of(ruleWithCheckExpr("123")));
        ConstraintCompileError error = firstError(model);
        assertEquals(ConstraintCompileError.EXPR_TYPE_MISMATCH, error.getCode());
        assertNotNull(error.getSource());
        assertTrue(error.getSource().line() > 0 || error.getSource() == io.nop.constraint.model.SourceRef.NONE);
    }

    @Test
    public void testOpaqueExprInBoolPositionIsAccepted() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setRules(List.of(ruleWithCheckExpr("sku.trim() != ''")));
        List<ConstraintCompileError> errors = compiler.collectErrors(model);
        assertTrue(errors.isEmpty(), () -> "unexpected errors: " + errors);
    }

    // ----- focus -----

    @Test
    public void testFocusScalarTargetIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.setRootRule(ConstraintModelBuilder.focus(ConstraintModelBuilder.lit("scalar"),
                checkTrue()));
        assertEquals(ConstraintCompileError.FOCUS_TARGET_TYPE, firstError(draft).getCode());
    }

    // ----- fact calls -----

    @Test
    public void testUnknownFactCallIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.setRootRule(ConstraintModelBuilder.check(ConstraintModelBuilder.factBool("nope", List.of())));
        assertEquals(ConstraintCompileError.FACT_UNKNOWN, firstError(draft).getCode());
    }

    @Test
    public void testFactArgMismatchIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.setRootRule(ConstraintModelBuilder.check(ConstraintModelBuilder.factBool("customerTier",
                List.of(ConstraintModelBuilder.lit(1), ConstraintModelBuilder.lit(2)))));
        assertEquals(ConstraintCompileError.FACT_ARG_MISMATCH, firstError(draft).getCode());
    }

    @Test
    public void testFactResultMismatchIsRejected() {
        ConstraintModelDraft draft = validDraft();
        ValueExpr factCall = ConstraintModelBuilder.factCall("customerTier",
                List.of(ConstraintModelBuilder.lit("x")), TypeRef.of("int"));
        draft.setRootRule(ConstraintModelBuilder.letRule("t", factCall, checkTrue()));
        assertEquals(ConstraintCompileError.FACT_RESULT_MISMATCH, firstError(draft).getCode());
    }

    // ----- derived properties -----

    @Test
    public void testDerivedCycleIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("a", TypeRef.of("app.Order"),
                TypeRef.of("decimal"), navAmount(), List.of("b"), false));
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("b", TypeRef.of("app.Order"),
                TypeRef.of("decimal"), navAmount(), List.of("a"), false));
        assertEquals(ConstraintCompileError.DERIVED_CYCLE, firstError(draft).getCode());
    }

    @Test
    public void testDerivedUnknownDependencyIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("a", TypeRef.of("app.Order"),
                TypeRef.of("decimal"), navAmount(), List.of("ghost"), false));
        assertEquals(ConstraintCompileError.DERIVED_DEPENDENCY_UNKNOWN, firstError(draft).getCode());
    }

    @Test
    public void testDerivedTypeMismatchIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("a", TypeRef.of("app.Order"),
                TypeRef.of("string"), ConstraintModelBuilder.lit(1), List.of(), false));
        assertEquals(ConstraintCompileError.DERIVED_TYPE_MISMATCH, firstError(draft).getCode());
    }

    @Test
    public void testNonOpaqueDerivedDependingOnOpaqueDerivedIsRejected() {
        ConstraintModelDraft draft = validDraft();
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("opaque1", TypeRef.of("app.Order"),
                TypeRef.of("string"), ConstraintModelBuilder.opaqueValue("sku.trim()",
                        TypeRef.of("string")), List.of(), true));
        draft.addDerivedProperty(ConstraintModelBuilder.derivedProperty("plain", TypeRef.of("app.Order"),
                TypeRef.of("string"), ConstraintModelBuilder.derived("opaque1"), List.of("opaque1"), false));
        assertEquals(ConstraintCompileError.DERIVED_OPAQUE_ILLEGAL, firstError(draft).getCode());
    }

    // ----- aggregates / collection checks (DSL path) -----

    @Test
    public void testIllegalAggFuncIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintDerivedPropertyDsl derived = new ConstraintDerivedPropertyDsl();
        derived.setName("total");
        derived.setResultType("decimal");
        io.nop.constraint.model.dsl.ConstraintAggregateDsl aggregate =
                new io.nop.constraint.model.dsl.ConstraintAggregateDsl();
        aggregate.setAggFunc("avg");
        derived.setAggregate(aggregate);
        model.setDerivedProperties(List.of(derived));
        model.setRules(List.of(ruleWithCheckExpr("items != null")));
        assertEquals(ConstraintCompileError.AGG_FUNC_ILLEGAL, firstError(model).getCode());
    }

    @Test
    public void testIllegalCollectionCheckKindIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setRules(List.of(ruleWithCollectionCheck("count")));
        assertEquals(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, firstError(model).getCode());
    }

    @Test
    public void testSizeCheckWithoutMinOrMaxIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setRules(List.of(ruleWithCollectionCheck("size")));
        assertEquals(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, firstError(model).getCode());
    }

    @Test
    public void testUniqueCheckWithoutKeyIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setRules(List.of(ruleWithCollectionCheck("unique")));
        assertEquals(ConstraintCompileError.COLLECTION_CHECK_ILLEGAL, firstError(model).getCode());
    }

    // ----- check predicate count (from XML: expr + filter both present) -----

    @Test
    public void testCheckWithTwoPredicatesIsRejected() throws Exception {
        ConstraintDslModel model = (ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-check-two-predicates.constraint.xml");
        ConstraintCompileError error = firstError(model);
        assertEquals(ConstraintCompileError.CHECK_PREDICATE_COUNT, error.getCode());
        assertFalse(error.getSource().sourcePath().isEmpty());
    }

    @Test
    public void testCheckWithoutPredicateIsRejected() {
        // a canonical check always carries a BoolExpr, so the empty-predicate case is only
        // reachable from the DSL surface:
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl check = new ConstraintRuleDsl();
        check.setType(ConstraintRuleDsl.TYPE_CHECK);
        check.setId("c1");
        model.setRules(List.of(check));
        assertEquals(ConstraintCompileError.CHECK_PREDICATE_COUNT, firstError(model).getCode());
    }

    // ----- rule body count / combinators -----

    @Test
    public void testNotWithTwoBodiesIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl not = new ConstraintRuleDsl();
        not.setType(ConstraintRuleDsl.TYPE_NOT);
        not.setCheck(ruleWithCheckExpr("a != null"));
        not.setRef(refRule("OrderItem"));
        model.setRules(List.of(not));
        assertEquals(ConstraintCompileError.RULE_BODY_COUNT, firstError(model).getCode());
    }

    @Test
    public void testEmptyCombinatorIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl allOf = new ConstraintRuleDsl();
        allOf.setType(ConstraintRuleDsl.TYPE_ALL_OF);
        ConstraintRuleDsl root = new ConstraintRuleDsl();
        root.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        root.setId("root");
        root.setAllOf(List.of(allOf));
        model.setRules(List.of(root));
        assertEquals(ConstraintCompileError.RULE_EMPTY_COMBINATOR, firstError(model).getCode());
    }

    @Test
    public void testCasesWithoutBranchesIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl cases = new ConstraintRuleDsl();
        cases.setType(ConstraintRuleDsl.TYPE_CASES);
        model.setRules(List.of(cases));
        assertEquals(ConstraintCompileError.CASES_EMPTY, firstError(model).getCode());
    }

    @Test
    public void testCaseWithoutGuardIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl caseRule = new ConstraintRuleDsl();
        caseRule.setType(ConstraintRuleDsl.TYPE_CASE);
        caseRule.setCheck(ruleWithCheckExpr("a != null"));
        ConstraintRuleDsl cases = new ConstraintRuleDsl();
        cases.setType(ConstraintRuleDsl.TYPE_CASES);
        cases.setCases(List.of(caseRule));
        ConstraintRuleDsl root = new ConstraintRuleDsl();
        root.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        root.setId("root");
        root.setCases(List.of(cases));
        model.setRules(List.of(root));
        assertEquals(ConstraintCompileError.CASE_ILLEGAL, firstError(model).getCode());
    }

    @Test
    public void testMisplacedCaseIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl root = new ConstraintRuleDsl();
        root.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        root.setId("root");
        root.setCheck(ruleWithCheckExpr("a != null"));
        root.setCase(caseRule());
        model.setRules(List.of(root));
        assertEquals(ConstraintCompileError.RULE_BODY_COUNT, firstError(model).getCode());
    }

    @Test
    public void testMultipleRootRulesIsRejected() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setRules(List.of(ruleWithCheckExpr("a != null"), ruleWithCheckExpr("b != null")));
        assertEquals(ConstraintCompileError.MODEL_ROOT_RULE, firstError(model).getCode());
    }

    @Test
    public void testCompileThrowsFailFastWithAllErrorsAttached() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl check = new ConstraintRuleDsl();
        check.setType(ConstraintRuleDsl.TYPE_CHECK);
        check.setId("c1");
        model.setRules(List.of(check));
        ConstraintCompileException ex = junit5AssertThrows(model);
        assertEquals(ConstraintCompileError.CHECK_PREDICATE_COUNT, ex.getError().getCode());
        assertFalse(ex.getErrors().isEmpty());
    }

    private ConstraintCompileException junit5AssertThrows(ConstraintDslModel model) {
        try {
            compiler.compile(model);
            throw new AssertionError("expected ConstraintCompileException");
        } catch (ConstraintCompileException e) {
            return e;
        }
    }

    // ----- helpers -----

    private ConstraintRule checkTrue() {
        return ConstraintModelBuilder.check(ConstraintModelBuilder.boolLit(Boolean.TRUE));
    }

    private static ValueExpr navAmount() {
        return ConstraintModelBuilder.valNav(ConstraintModelBuilder.valVar("$this"),
                ConstraintModelBuilder.prop("amount"));
    }

    private ConstraintRuleDsl ruleWithCheckExpr(String exprBody) {
        ConstraintRuleDsl rule = new ConstraintRuleDsl();
        rule.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        rule.setId("r1");
        if (exprBody != null) {
            ConstraintRuleDsl check = new ConstraintRuleDsl();
            check.setType(ConstraintRuleDsl.TYPE_CHECK);
            check.setId("c1");
            ConstraintExprDsl expr = new ConstraintExprDsl();
            expr.setBody(exprBody);
            check.setExpr(expr);
            rule.setCheck(check);
        }
        return rule;
    }

    private ConstraintRuleDsl ruleWithCollectionCheck(String kind) {
        ConstraintRuleDsl rule = new ConstraintRuleDsl();
        rule.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        rule.setId("r1");
        ConstraintRuleDsl check = new ConstraintRuleDsl();
        check.setType(ConstraintRuleDsl.TYPE_COLLECTION_CHECK);
        check.setKind(kind);
        check.setCollection("items");
        if ("unique".equals(kind))
            check.setIgnoreNull(false);
        rule.setCheck(check);
        return rule;
    }

    private ConstraintRuleDsl refRule(String set) {
        ConstraintRuleDsl ref = new ConstraintRuleDsl();
        ref.setType(ConstraintRuleDsl.TYPE_REF);
        ref.setSet(set);
        return ref;
    }

    private ConstraintRuleDsl caseRule() {
        ConstraintRuleDsl caseRule = new ConstraintRuleDsl();
        caseRule.setType(ConstraintRuleDsl.TYPE_CASE);
        caseRule.setWhen(newConstraintExpr("a != null"));
        caseRule.setCheck(ruleWithCheckExpr("b != null"));
        return caseRule;
    }

    private ConstraintExprDsl newConstraintExpr(String body) {
        ConstraintExprDsl expr = new ConstraintExprDsl();
        expr.setBody(body);
        return expr;
    }

    /**
     * Small facade so the test uses the same public bridge as the compiler (no direct access to
     * package-private ConstraintSet factories).
     */
    private static final class ConstraintModelsBridge {
        private ConstraintModelsBridge() {
        }

        static io.nop.constraint.model.ConstraintSet setOf(String id, TypeRef subjectType,
                                                           Map<String, Object> params,
                                                           List<ConstraintRule> rules) {
            return io.nop.constraint.model.ConstraintModels.setOf(id, subjectType, params, rules);
        }
    }
}
