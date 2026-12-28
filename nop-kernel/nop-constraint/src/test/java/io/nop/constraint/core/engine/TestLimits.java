/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.nop.constraint.core.engine.EngineTestSupport.assertUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.assertViolated;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static io.nop.constraint.core.engine.EngineTestSupport.violatedRule;
import static io.nop.constraint.model.ConstraintModelBuilder.allOf;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Limits: maxDepth exceeded maps to UNKNOWN, maxErrors with FAIL_FAST stops early, and the timeout
 * deadline (checked at the defined yield points) maps to UNKNOWN.
 */
public class TestLimits {

    private static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static ConstraintRule nest(int depth) {
        ConstraintRule rule = violatedRule();
        for (int i = 0; i < depth; i++)
            rule = allOf(rule);
        return rule;
    }

    @Test
    public void testMaxDepthExceededIsUnknown() {
        ConstraintRule deep = nest(64);
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .limits(ConstraintValidationContext.Limits.of(100, 8, 0)).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                EngineTestSupport.model(deep), ctx);
        assertUnknown(result);
        assertTrue(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.limit.depth")),
                () -> String.valueOf(result.diagnostics()));
    }

    @Test
    public void testShallowModelWithinDepthIsViolated() {
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .limits(ConstraintValidationContext.Limits.of(100, 64, 0)).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                EngineTestSupport.model(nest(4)), ctx);
        assertViolated(result);
    }

    @Test
    public void testMaxErrorsFailFastStopsEarly() {
        // 100 violating elements; FAIL_FAST with maxErrors=3 stops the loop after 3 violations
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 100; i++)
            items.add(obj("sku", "S" + i));
        Map<String, Object> value = obj("items", items);
        ConstraintRule rule = forEach(valNav(valVar("$this"), prop("items")), "item", null,
                check(io.nop.constraint.model.ConstraintModelBuilder.isPresent(
                        valNav(valVar("item"), prop("missing")),
                        io.nop.constraint.model.PresencePolicy.NOT_NULL)));
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .collectionStrategy(ConstraintValidationContext.CollectionStrategy.FAIL_FAST)
                .limits(ConstraintValidationContext.Limits.of(3, 64, 0)).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(value,
                EngineTestSupport.model(rule), ctx);
        assertViolated(result);
        assertEquals(3, result.diagnostics().size(),
                () -> "FAIL_FAST must stop after maxErrors diagnostics: " + result.diagnostics().size());
    }

    @Test
    public void testCollectAllGathersAllViolations() {
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 10; i++)
            items.add(obj("sku", "S" + i));
        Map<String, Object> value = obj("items", items);
        ConstraintRule rule = forEach(valNav(valVar("$this"), prop("items")), "item", null,
                check(io.nop.constraint.model.ConstraintModelBuilder.isPresent(
                        valNav(valVar("item"), prop("missing")),
                        io.nop.constraint.model.PresencePolicy.NOT_NULL)));
        ConstraintResult result = run(rule, value);
        assertViolated(result);
        assertEquals(10, result.diagnostics().size());
    }

    @Test
    public void testTimeoutIsUnknown() {
        // a long loop with a 1ms budget: some yield point observes the deadline
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 200000; i++)
            items.add(obj("n", i));
        Map<String, Object> value = obj("items", items);
        ConstraintRule rule = forEach(valNav(valVar("$this"), prop("items")), "item", null,
                check(io.nop.constraint.model.ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.GT, valNav(valVar("item"), prop("n")), lit(-1L))));
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .limits(ConstraintValidationContext.Limits.of(1000000, 64, 1)).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(value,
                EngineTestSupport.model(rule), ctx);
        assertUnknown(result);
        assertTrue(result.diagnostics().stream()
                .anyMatch(d -> d.code().equals("nop.constraint.limit.timeout")),
                () -> String.valueOf(result.diagnostics().size()));
    }

    @Test
    public void testGenerousTimeoutCompletes() {
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 100; i++)
            items.add(obj("n", i));
        Map<String, Object> value = obj("items", items);
        ConstraintRule rule = forEach(valNav(valVar("$this"), prop("items")), "item", null,
                check(io.nop.constraint.model.ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.GT, valNav(valVar("item"), prop("n")), lit(-1L))));
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .limits(ConstraintValidationContext.Limits.of(100, 64, 60000)).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(value,
                EngineTestSupport.model(rule), ctx);
        assertViolatedOrSatisfiedButNotUnknown(result);
    }

    private static void assertViolatedOrSatisfiedButNotUnknown(ConstraintResult result) {
        assertTrue(result.diagnostics().stream()
                        .noneMatch(d -> d.code().startsWith("nop.constraint.limit.")),
                () -> String.valueOf(result.diagnostics()));
        assertEquals(io.nop.constraint.model.EvalOutcome.SATISFIED, result.outcome());
    }

    @Test
    public void testMaxDepthDoesNotAffectShallowUnknown() {
        // UNKNOWN propagation works normally within limits
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .limits(ConstraintValidationContext.Limits.of(10, 64, 1000))
                .facts(EngineTestSupport.errorFacts()).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                EngineTestSupport.model(check(
                        io.nop.constraint.model.ConstraintModelBuilder.factBool("u", java.util.List.of()))),
                ctx);
        assertUnknown(result);
    }

    @Test
    public void testFailFastWithZeroViolationsIsSatisfied() {
        ConstraintValidationContext ctx = ConstraintValidationContext.builder()
                .collectionStrategy(ConstraintValidationContext.CollectionStrategy.FAIL_FAST)
                .limits(ConstraintValidationContext.Limits.of(1, 64, 0)).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(null,
                EngineTestSupport.model(allOf(
                        io.nop.constraint.model.ConstraintModelBuilder.check(io.nop.constraint.model.ConstraintModelBuilder.boolLit(true)),
                        check(io.nop.constraint.model.ConstraintModelBuilder.boolLit(true)))), ctx);
        assertEquals(io.nop.constraint.model.EvalOutcome.SATISFIED, result.outcome());
    }
}
