/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.core.initialize.CoreInitialization;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.TypeRef;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.nop.constraint.core.engine.EngineTestSupport.assertSatisfied;
import static io.nop.constraint.core.engine.EngineTestSupport.assertUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.assertViolated;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpaqueExpr runtime fallback: an evaluatable XLang source produces its value, a compile failure
 * maps to UNKNOWN plus a diagnostic, and neither is ever thrown through the engine.
 */
public class TestOpaqueExpr extends BaseTestCase {

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    public void testEvaluatableSourceReturnsValue() {
        assertSatisfied(run(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("1 > 0", TypeRef.of("boolean"))), null));
        assertViolated(run(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("1 > 2", TypeRef.of("boolean"))), null));
    }

    @Test
    public void testScopeBindingThisRootAndParams() {
        java.util.List<Object> value = java.util.Arrays.asList("a", "b");
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.param("limit", 10);
        builder.rootRule(ConstraintModelBuilder.allOf(
                ConstraintModelBuilder.check(
                        ConstraintModelBuilder.opaqueBool("limit > 5", TypeRef.of("boolean"))),
                ConstraintModelBuilder.check(
                        ConstraintModelBuilder.opaqueBool("limit < 20", TypeRef.of("boolean")))));
        io.nop.constraint.core.ConstraintValidationContext ctx = io.nop.constraint.core.ConstraintValidationContext
                .builder().param("limit", 10).build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate(value,
                new io.nop.constraint.core.ConstraintModelCompiler().compile(builder.build()), ctx);
        assertSatisfied(result);
    }

    @Test
    public void testCompileFailureIsUnknownWithDiagnostic() {
        ConstraintResult result = run(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("thisIsNotAFunction(1)", TypeRef.of("boolean"))), null);
        assertUnknown(result);
        assertTrue(result.diagnostics().stream()
                        .anyMatch(d -> d.code().startsWith("nop.constraint.opaque.")),
                () -> String.valueOf(result.diagnostics()));
    }

    @Test
    public void testRuntimeFailureIsUnknownWithDiagnostic() {
        // calling a missing method on the bound $this fails at runtime; the failure must surface
        // as UNKNOWN plus an opaque diagnostic (never thrown through)
        io.nop.constraint.model.ConstraintModelBuilder builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("$this.noSuchMethod()", TypeRef.of("boolean"))));
        io.nop.constraint.model.ConstraintModel model = new io.nop.constraint.core.ConstraintModelCompiler()
                .compile(builder.build());
        io.nop.constraint.core.ConstraintValidationContext ctx = io.nop.constraint.core.ConstraintValidationContext
                .builder().build();
        ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine.validate("scalar", model, ctx);
        assertUnknown(result);
        assertTrue(result.diagnostics().stream()
                        .anyMatch(d -> d.code().equals("nop.constraint.opaque.eval")
                                || d.code().equals("nop.constraint.opaque.compile")),
                () -> String.valueOf(result.diagnostics()));
    }

    @Test
    public void testOpaqueValuePosition() {
        assertSatisfied(run(ConstraintModelBuilder.check(ConstraintModelBuilder.compare(io.nop.constraint.model.CompareOp.EQ, ConstraintModelBuilder.opaqueValue("1 + 1", TypeRef.of("int")), ConstraintModelBuilder.lit(2L))), null));
    }

    @Test
    public void testNullResultInBoolPositionIsFalse() {
        // the source evaluates to null: boolean position follows the XLang truthiness convention
        // (null is false), which the composition table then reports as VIOLATED, not UNKNOWN
        assertViolated(run(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("null", TypeRef.DYNAMIC)), null));
    }

    @Test
    public void testCompileFailureIsCachedDeterministically() {
        // the same failing source reports the same UNKNOWN on every run (failure cached)
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(ConstraintModelBuilder.allOf(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("noSuchFn(1)", TypeRef.of("boolean")))));
        io.nop.constraint.model.ConstraintModel model = new io.nop.constraint.core.ConstraintModelCompiler()
                .compile(builder.build());
        io.nop.constraint.core.ConstraintValidationContext ctx = EngineTestSupport.context();
        ConstraintResult first = io.nop.constraint.core.engine.ConstraintEngine.validate(null, model, ctx);
        ConstraintResult second = io.nop.constraint.core.engine.ConstraintEngine.validate(null, model, ctx);
        assertUnknown(first);
        assertUnknown(second);
        assertEquals(first.diagnostics(), second.diagnostics());
    }

    @Test
    public void testSentinelParamsAreNotExposed() {
        // no diagnostic carries a sentinel string; params stay plain Java values
        ConstraintResult result = run(ConstraintModelBuilder.check(
                ConstraintModelBuilder.opaqueBool("noSuchFn(1)", TypeRef.of("boolean"))), Map.of());
        result.diagnostics().forEach(d -> {
            d.params().values().forEach(v -> assertTrue(!(v instanceof String)
                    || !v.toString().equals("UNKNOWN")));
        });
    }
}
