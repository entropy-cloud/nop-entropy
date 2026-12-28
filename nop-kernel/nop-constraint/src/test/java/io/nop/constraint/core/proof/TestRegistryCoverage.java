/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ValueExpr;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registry coverage tests: the default registry key set equals the permitted subclasses of the
 * four sealed canonical AST interfaces exactly; a deliberately incomplete registry fails fast in
 * {@code requireCoverage()} and, when handed to the compiler, produces a
 * {@code CONSTRAINT_OBLIGATION_COVERAGE} compile error; a normal model compiles green with the
 * default registry.
 */
public class TestRegistryCoverage {

    private static Set<Class<?>> sealedVariants() {
        Set<Class<?>> variants = new HashSet<>();
        for (Class<?> iface : List.of(ConstraintRule.class, BoolExpr.class, ValueExpr.class,
                CollectionCheckSpec.class)) {
            Class<?>[] permitted = iface.getPermittedSubclasses();
            assertTrue(permitted != null && permitted.length > 0, iface.getName());
            variants.addAll(List.of(permitted));
        }
        return variants;
    }

    @Test
    public void testDefaultRegistryKeySetEqualsSealedAstVariants() {
        assertEquals(sealedVariants(), ConstraintObligationRegistry.DEFAULT.rules().keySet());
        assertEquals(41, ConstraintObligationRegistry.DEFAULT.rules().size());
        assertEquals(List.of(), ConstraintObligationRegistry.DEFAULT.findMissingKeys());
    }

    @Test
    public void testDefaultRegistryRuleCountMatchesCanonicalKinds() {
        assertEquals(ConstraintObligationRegistry.canonicalKinds().size(),
                ConstraintObligationRegistry.DEFAULT.rules().size());
    }

    @Test
    public void testEveryRuleIsAFunctionalInterfaceImplementation() throws Exception {
        for (var entry : ConstraintObligationRegistry.DEFAULT.rules().entrySet()) {
            assertTrue(LoweringRule.class.isAssignableFrom(entry.getValue().getClass()),
                    () -> entry.getKey().getName());
            Method lower = LoweringRule.class.getMethod("lower", Object.class, LoweringContext.class);
            assertTrue(Modifier.isPublic(lower.getModifiers()));
        }
    }

    @Test
    public void testTamperedRegistryMissingKeyFailsFastThenDefaultStillCovers() {
        Class<?> removed = ConstraintRule.Check.class;
        ConstraintObligationRegistry tampered = ProofTestSupport.registryMissing(removed);
        assertFalse(tampered.rules().containsKey(removed));
        IllegalStateException exception = assertThrows(IllegalStateException.class,
                tampered::requireCoverage);
        assertTrue(exception.getMessage().contains(removed.getName()),
                () -> exception.getMessage());
        // the module-static default registry is untouched and covers everything
        ConstraintObligationRegistry.DEFAULT.requireCoverage();
        assertTrue(ConstraintObligationRegistry.DEFAULT.ruleFor(removed) != null);
        assertSame(ConstraintObligationRegistry.DEFAULT, ConstraintObligationRegistry.DEFAULT);
        assertNotEquals(tampered.rules().size(), ConstraintObligationRegistry.DEFAULT.rules().size());
    }

    @Test
    public void testRegistryConstructorCopiesRulesDefensively() {
        var rules = new java.util.LinkedHashMap<>(ConstraintObligationRegistry.DEFAULT.rules());
        ConstraintObligationRegistry registry = new ConstraintObligationRegistry(rules);
        rules.remove(ConstraintRule.Check.class);
        assertTrue(registry.ruleFor(ConstraintRule.Check.class) != null);
    }

    @Test
    public void testModelCompilesGreenWithDefaultRegistry() {
        var builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(io.nop.constraint.model.ConstraintModelBuilder.check(
                io.nop.constraint.model.ConstraintModelBuilder.boolLit(true)));
        io.nop.constraint.model.ConstraintModel model =
                new io.nop.constraint.core.ConstraintModelCompiler().compile(builder.build());
        assertTrue(model.rootRule() != null);
    }

    @Test
    public void testForcedMissingRegistryMakesCompileFailWithCoverageCode() {
        ProofTestSupport.assertCoverageCompileError(
                ProofTestSupport.registryMissing(ConstraintRule.Check.class));
        ProofTestSupport.assertCoverageCompileError(
                ProofTestSupport.registryMissing(BoolExpr.Quantifier.class));
        ProofTestSupport.assertCoverageCompileError(
                ProofTestSupport.registryMissing(ValueExpr.FactCall.class));
    }
}
