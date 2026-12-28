/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.TypeRef;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.constraint.core.engine.EngineTestSupport.assertNotApplicable;
import static io.nop.constraint.core.engine.EngineTestSupport.assertSatisfied;
import static io.nop.constraint.core.engine.EngineTestSupport.assertUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.assertViolated;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static io.nop.constraint.core.engine.EngineTestSupport.violatedRule;
import static io.nop.constraint.core.engine.EngineTestSupport.satisfiedRule;
import static io.nop.constraint.model.ConstraintModelBuilder.and;
import static io.nop.constraint.model.ConstraintModelBuilder.arith;
import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.focus;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.isMissing;
import static io.nop.constraint.model.ConstraintModelBuilder.isNull;
import static io.nop.constraint.model.ConstraintModelBuilder.letRule;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.not;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.ref;
import static io.nop.constraint.model.ConstraintModelBuilder.typeOf;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Navigation, presence, null/missing/blank/empty distinctions, TypeOf, comparison, arithmetic, Let
 * and Var resolution, and Focus semantics of the engine (plan WI3 Phase 1).
 */
public class TestEngineNav {

    private static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    // ----- presence policies on Missing vs Null vs blank vs empty -----

    @Test
    public void testPresencePoliciesDistinguishMissingNullBlankEmpty() {
        // data: name (null), nick ("  "), tags ([]), code ("x")
        Map<String, Object> value = obj("name", null, "nick", "  ", "tags", List.of(), "code", "x");

        // EXISTS: present even when null; missing property is absent
        assertViolated(run(check(and(
                isPresent(valNav(valVar("$this"), prop("name")), PresencePolicy.EXISTS),
                isPresent(valNav(valVar("$this"), prop("nonexistent")), PresencePolicy.EXISTS))), value));
        assertSatisfied(run(check(and(
                isPresent(valNav(valVar("$this"), prop("name")), PresencePolicy.EXISTS),
                isPresent(valNav(valVar("$this"), prop("code")), PresencePolicy.EXISTS))), value));

        // NOT_NULL: null fails, empty string passes
        assertViolated(run(check(
                isPresent(valNav(valVar("$this"), prop("name")), PresencePolicy.NOT_NULL)), value));
        assertSatisfied(run(check(
                isPresent(valNav(valVar("$this"), prop("nick")), PresencePolicy.NOT_NULL)), value));

        // NOT_BLANK: blank string fails; non-strings follow NOT_NULL
        assertViolated(run(check(
                isPresent(valNav(valVar("$this"), prop("nick")), PresencePolicy.NOT_BLANK)), value));
        assertSatisfied(run(check(
                isPresent(valNav(valVar("$this"), prop("code")), PresencePolicy.NOT_BLANK)), value));
        assertSatisfied(run(check(
                isPresent(valNav(valVar("$this"), prop("tags")), PresencePolicy.NOT_BLANK)), value));

        // NOT_EMPTY: empty string, empty collection and empty map fail; scalars follow NOT_NULL
        assertViolated(run(check(
                isPresent(valNav(valVar("$this"), prop("tags")), PresencePolicy.NOT_EMPTY)), value));
        assertViolated(run(check(
                isPresent(valNav(valVar("$this"), prop("emptyStr")), PresencePolicy.NOT_EMPTY)),
                obj("emptyStr", "")));
        assertSatisfied(run(check(
                isPresent(valNav(valVar("$this"), prop("code")), PresencePolicy.NOT_EMPTY)), value));
        assertSatisfied(run(check(
                isPresent(valNav(valVar("$this"), prop("count")), PresencePolicy.NOT_EMPTY)),
                obj("count", 3)));
    }

    @Test
    public void testMissingPropertyIsMissingNotANullValue() {
        // IsMissing(true) but IsNull(false) for an absent property
        assertSatisfied(run(check(and(
                isMissing(valNav(valVar("$this"), prop("nonexistent"))),
                not(isNull(valNav(valVar("$this"), prop("nonexistent")))))), obj()));
        // IsNull(true) and IsMissing(false) for an explicit null
        assertSatisfied(run(check(and(
                isNull(valNav(valVar("$this"), prop("name"))),
                not(isMissing(valNav(valVar("$this"), prop("name")))))), obj("name", null)));
    }

    // ----- TypeOf / Compare / Arith -----

    @Test
    public void testTypeOf() {
        Map<String, Object> value = obj("s", "text", "i", 42, "b", true, "d", null);
        assertSatisfied(run(check(and(
                typeOf(valNav(valVar("$this"), prop("s")), TypeRef.of("string")),
                typeOf(valNav(valVar("$this"), prop("i")), TypeRef.of("int")),
                typeOf(valNav(valVar("$this"), prop("b")), TypeRef.of("boolean")))), value));
        assertViolated(run(check(
                typeOf(valNav(valVar("$this"), prop("i")), TypeRef.of("string"))), value));
        assertUnknown(run(check(
                typeOf(valNav(valVar("$this"), prop("d")), TypeRef.of("string"))), value));
        assertUnknown(run(check(
                typeOf(valNav(valVar("$this"), prop("nope")), TypeRef.of("string"))), value));
    }

    @Test
    public void testCompareOps() {
        Map<String, Object> value = obj("a", 2, "b", 2.0, "c", 3);
        assertSatisfied(run(check(compare(CompareOp.EQ, valNav(valVar("$this"), prop("a")), valNav(valVar("$this"), prop("b")))), value));
        assertSatisfied(run(check(compare(CompareOp.LT, valNav(valVar("$this"), prop("a")), valNav(valVar("$this"), prop("c")))), value));
        assertViolated(run(check(compare(CompareOp.GE, valNav(valVar("$this"), prop("a")), valNav(valVar("$this"), prop("c")))), value));
        // null equality: null == null holds, null ordered comparisons are UNKNOWN
        assertSatisfied(run(check(compare(CompareOp.EQ, valNav(valVar("$this"), prop("d")), valNav(valVar("$this"), prop("name")))), obj("d", null, "name", null)));
        assertUnknown(run(check(compare(CompareOp.LT, valNav(valVar("$this"), prop("d")), valNav(valVar("$this"), prop("name")))), obj("d", null, "name", null)));
    }

    @Test
    public void testArithmetic() {
        Map<String, Object> value = obj("a", 7, "b", 2);
        assertSatisfied(run(check(compare(CompareOp.EQ, arith(io.nop.constraint.model.ArithOp.ADD,
                        valNav(valVar("$this"), prop("a")), valNav(valVar("$this"), prop("b"))), lit(9L))), value));
        assertSatisfied(run(check(compare(CompareOp.EQ, arith(io.nop.constraint.model.ArithOp.MOD,
                        valNav(valVar("$this"), prop("a")), valNav(valVar("$this"), prop("b"))), lit(1L))), value));
        // missing operand propagates UNKNOWN, never silently false
        assertUnknown(run(check(compare(CompareOp.EQ, arith(io.nop.constraint.model.ArithOp.ADD,
                        valNav(valVar("$this"), prop("nope")), lit(1L)), lit(1L))), value));
    }

    // ----- Let / Var resolution and shadowing -----

    @Test
    public void testLetBindingAndParamResolution() {
        assertSatisfied(run(letRule("limit", lit(5L), check(compare(CompareOp.EQ, valVar("limit"), lit(5L)))), null));
        // model/context params resolve after Let bindings; Let shadows outer params
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("limit", 9L);
        io.nop.constraint.core.ConstraintValidationContext ctx = io.nop.constraint.core.ConstraintValidationContext
                .builder().param("limit", 9L).build();
        io.nop.constraint.model.ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine
                .validate(null, EngineTestSupport.model(check(compare(CompareOp.EQ, valVar("limit"), lit(9L)))), ctx);
        assertSatisfied(result);
        io.nop.constraint.model.ConstraintResult shadowed = io.nop.constraint.core.engine.ConstraintEngine
                .validate(null,
                        EngineTestSupport.model(letRule("limit", lit(1L), check(compare(CompareOp.EQ, valVar("limit"), lit(1L))))), ctx);
        assertSatisfied(shadowed);
    }

    @Test
    public void testUnknownVarIsUnknownNotFalse() {
        assertUnknown(run(check(compare(CompareOp.EQ, valVar("neverBound"), lit(1L))), obj()));
    }

    // ----- Focus -----

    @Test
    public void testFocusMovesThisAndPrefixesPath() {
        Map<String, Object> value = obj("shippingAddress", obj("city", "SH"), "items", List.of());
        // Focus(target) makes $this the target; the body check on a property of $this is satisfied
        assertSatisfied(run(focus(valNav(valVar("$this"), prop("shippingAddress")), check(
                compare(CompareOp.EQ, valNav(valVar("$this"), prop("city")), lit("SH")))), value));
    }

    @Test
    public void testFocusMissingOrNullTargetIsNotApplicable() {
        assertNotApplicable(run(focus(valNav(valVar("$this"), prop("nope")), violatedRule()),
                obj()));
        assertNotApplicable(run(focus(valNav(valVar("$this"), prop("addr")), violatedRule()),
                obj("addr", null)));
    }

    @Test
    public void testFocusNonObjectTargetIsUnknown() {
        assertUnknown(run(focus(valNav(valVar("$this"), prop("count")), violatedRule()),
                obj("count", 3)));
    }

    @Test
    public void testFocusDataPathPrefix() {
        Map<String, Object> value = obj("addr", obj("city", ""));
        io.nop.constraint.model.ConstraintResult result = run(
                focus(valNav(valVar("$this"), prop("addr")), check(
                        isPresent(valNav(valVar("$this"), prop("city")), PresencePolicy.NOT_BLANK))),
                value);
        assertViolated(result);
        assertEquals("addr.city", result.diagnostics().get(0).dataPath().value());
    }

    // ----- Ref capture avoidance -----

    @Test
    public void testRefAppliesFragmentWithCallerArgs() {
        io.nop.constraint.model.ConstraintModelBuilder builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.addConstraintSet("Set1", TypeRef.DYNAMIC, Map.of("min", 1L), List.of(
                check(compare(CompareOp.EQ, valVar("min"), lit(1L)))));
        builder.rootRule(ref("Set1", Map.of("min", lit(2L))));
        io.nop.constraint.model.ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine
                .validate(null, new io.nop.constraint.core.ConstraintModelCompiler().compile(builder.build()),
                        EngineTestSupport.context());
        // the caller arg (2) replaces the declared param (1), so the fragment check is violated;
        // the fragment cannot capture caller-local variables
        assertViolated(result);
        assertEquals("nop.constraint.check", result.diagnostics().get(0).code());
    }

    @Test
    public void testRefUnknownSetIdIsUnknown() {
        assertUnknown(EngineTestSupport.runRaw(ref("NoSuchSet", Map.of()), null));
    }

    @Test
    public void testArraysAreSequencesForNavigation() {
        Map<String, Object> value = obj("arr", Arrays.asList("a", "b"));
        assertSatisfied(run(check(compare(CompareOp.EQ, valNav(valNav(valVar("$this"), prop("arr")), io.nop.constraint.model.ConstraintModelBuilder.idx(lit(1L))), lit("b"))), value));
    }
}
