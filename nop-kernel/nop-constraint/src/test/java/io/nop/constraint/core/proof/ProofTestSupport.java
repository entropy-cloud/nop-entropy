/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintCompileError;
import io.nop.constraint.core.ConstraintCompileException;
import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.TypeRef;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Shared compiled-model fixtures for the proof package tests: models are compiled through the WI2
 * compiler, so the lowerer consumes the same canonical plan the engine consumes.
 */
final class ProofTestSupport {

    private ProofTestSupport() {
    }

    /**
     * A minimal valid compiled model: one inlined constraint set {@code s} (its body asserts a
     * comparison) and a literal-true root check.
     */
    static ConstraintModel model() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.addConstraintSet("s", TypeRef.of("test.Object"), Map.of(),
                List.of(check(compare(io.nop.constraint.model.CompareOp.EQ, lit(1), lit(1)))));
        builder.rootRule(check(boolLit(true)));
        return new ConstraintModelCompiler().compile(builder.build());
    }

    /**
     * Builds a registry that deliberately misses one lowering rule (negative fixture).
     */
    static ConstraintObligationRegistry registryMissing(Class<?> missingKey) {
        Map<Class<?>, LoweringRule> rules = new LinkedHashMap<>(ConstraintObligationRegistry.DEFAULT.rules());
        rules.remove(missingKey);
        return new ConstraintObligationRegistry(rules);
    }

    /**
     * Asserts a compile fails with the obligation coverage error code.
     */
    static void assertCoverageCompileError(ConstraintObligationRegistry registry) {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(check(boolLit(true)));
        ConstraintCompileException exception = assertThrows(ConstraintCompileException.class,
                () -> new ConstraintModelCompiler(registry).compile(builder.build()));
        List<ConstraintCompileError> errors = exception.getErrors();
        org.junit.jupiter.api.Assertions.assertFalse(errors.isEmpty());
        org.junit.jupiter.api.Assertions.assertEquals(ConstraintCompileError.OBLIGATION_COVERAGE,
                errors.get(0).getCode());
    }
}
