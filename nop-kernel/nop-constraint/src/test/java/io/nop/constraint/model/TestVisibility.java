/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Visibility tests: canonical types expose no public constructor and no public static factory, and
 * {@link ConstraintModelBuilder} has no method returning the canonical {@link ConstraintModel}.
 */
public class TestVisibility {

    private static void assertNoPublicConstructor(Class<?> type) {
        for (java.lang.reflect.Constructor<?> ctor : type.getDeclaredConstructors()) {
            assertFalse(Modifier.isPublic(ctor.getModifiers()),
                    type.getName() + " must not have a public constructor: " + ctor);
        }
        // public constructors visible to callers outside the package
        assertEquals(0, type.getConstructors().length,
                type.getName() + " must not expose any constructor outside its package");
    }

    private static void assertNoPublicStaticFactory(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            boolean selfFactory = method.getReturnType() == type
                    || (method.getReturnType().getEnclosingClass() == type && method.getReturnType().isMemberClass()
                    && method.getName().equals("of"));
            if (Modifier.isStatic(method.getModifiers()) && Modifier.isPublic(method.getModifiers())) {
                assertFalse(selfFactory,
                        type.getName() + " must not have a public static factory: " + method);
            }
        }
    }

    @Test
    public void testCanonicalPlanHasNoPublicConstructorOrFactory() {
        assertNoPublicConstructor(ConstraintModel.class);
        assertNoPublicStaticFactory(ConstraintModel.class);
    }

    @Test
    public void testResultAndDiagnosticHaveNoPublicConstructorOrFactory() {
        assertNoPublicConstructor(ConstraintResult.class);
        assertNoPublicStaticFactory(ConstraintResult.class);
        assertNoPublicConstructor(ConstraintDiagnostic.class);
        assertNoPublicStaticFactory(ConstraintDiagnostic.class);
    }

    @Test
    public void testRuleVariantsHaveNoPublicConstructorOrFactory() {
        assertNoPublicConstructor(ConstraintRule.Check.class);
        assertNoPublicStaticFactory(ConstraintRule.Check.class);
        assertNoPublicConstructor(ConstraintRule.ForEach.class);
        assertNoPublicStaticFactory(ConstraintRule.ForEach.class);
        assertNoPublicConstructor(ConstraintRule.Cases.GuardedRule.class);
        assertNoPublicStaticFactory(ConstraintRule.Cases.GuardedRule.class);
    }

    @Test
    public void testExpressionVariantsHaveNoPublicConstructorOrFactory() {
        assertNoPublicConstructor(BoolExpr.Literal.class);
        assertNoPublicStaticFactory(BoolExpr.Literal.class);
        assertNoPublicConstructor(BoolExpr.OpaqueExpr.class);
        assertNoPublicStaticFactory(BoolExpr.OpaqueExpr.class);
        assertNoPublicConstructor(ValueExpr.FactCall.class);
        assertNoPublicStaticFactory(ValueExpr.FactCall.class);
        assertNoPublicConstructor(PathSegment.Property.class);
        assertNoPublicStaticFactory(PathSegment.Property.class);
        assertNoPublicConstructor(ConstraintSubjectRef.Path.class);
        assertNoPublicStaticFactory(ConstraintSubjectRef.Path.class);
    }

    @Test
    public void testPlanLevelTypesHaveNoPublicConstructorOrFactory() {
        assertNoPublicConstructor(ConstraintSet.class);
        assertNoPublicStaticFactory(ConstraintSet.class);
        assertNoPublicConstructor(ConstraintSubject.class);
        assertNoPublicStaticFactory(ConstraintSubject.class);
        assertNoPublicConstructor(ConstraintQuantifier.class);
        assertNoPublicStaticFactory(ConstraintQuantifier.class);
        assertNoPublicConstructor(ConstraintFactDecl.class);
        assertNoPublicStaticFactory(ConstraintFactDecl.class);
        assertNoPublicConstructor(ConstraintDerivedProperty.class);
        assertNoPublicStaticFactory(ConstraintDerivedProperty.class);
        assertNoPublicConstructor(UniqueSpec.class);
        assertNoPublicStaticFactory(UniqueSpec.class);
        assertNoPublicConstructor(SortedSpec.class);
        assertNoPublicStaticFactory(SortedSpec.class);
        for (Class<?> spec : Arrays.asList(CollectionCheckSpec.Size.class, CollectionCheckSpec.Unique.class,
                CollectionCheckSpec.Sorted.class)) {
            assertNoPublicConstructor(spec);
            assertNoPublicStaticFactory(spec);
        }
    }

    @Test
    public void testBuilderNeverReturnsCanonicalModel() {
        for (Method method : ConstraintModelBuilder.class.getMethods()) {
            assertFalse(method.getReturnType() == ConstraintModel.class,
                    "ConstraintModelBuilder must not produce a canonical ConstraintModel: " + method);
        }
        // the only draft-producing build entry is public
        assertTrue(Arrays.stream(ConstraintModelBuilder.class.getMethods())
                .anyMatch(m -> m.getReturnType() == ConstraintModelDraft.class && m.getName().equals("build")));
    }
}
