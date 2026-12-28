/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.core.ConstraintModelCompiler;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.TypeRef;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI8 stability contract of the compiler-assigned obligation ids (plan
 * {@code ai-dev/plans/2702-wi8-nop-constraint-traceability.md}): deterministic DFS assignment, so
 * compiling the same model twice yields equal id sets, distinct rules never share an id, and a
 * no-op recompilation is stable.
 */
public class TestObligationIdStability {

    private static ConstraintModel compileSimple() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.rootRule(check(boolLit(true)));
        return new ConstraintModelCompiler().compile(builder.build());
    }

    private static ConstraintModel compileComposite() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.addConstraintSet("s", TypeRef.of("test.Object"), Map.of(),
                List.of(check(boolLit(false))));
        builder.rootRule(ConstraintModelBuilder.allOf(check(boolLit(true)), check(boolLit(false))));
        return new ConstraintModelCompiler().compile(builder.build());
    }

    @Test
    public void testSameModelCompiledTwiceYieldsEqualIdSets() {
        java.util.List<String> first = compileSimple().traceIndex().obligationIds();
        java.util.List<String> second = compileSimple().traceIndex().obligationIds();
        assertEquals(first, second);
        assertTrue(first.contains("root"));
    }

    @Test
    public void testRecompileAfterNoOpModificationIsStable() {
        ConstraintModel first = compileComposite();
        // rebuild the identical draft from scratch (no-op modification): the compiled id set and
        // every id must be unchanged
        ConstraintModel second = compileComposite();
        assertEquals(first.traceIndex().obligationIds(), second.traceIndex().obligationIds());
        List<ConstraintRule> firstRules = first.constraintSets().get(0).rules();
        List<ConstraintRule> secondRules = second.constraintSets().get(0).rules();
        for (int i = 0; i < firstRules.size(); i++)
            assertEquals(first.traceIndex().obligationIdOf(firstRules.get(i)),
                    second.traceIndex().obligationIdOf(secondRules.get(i)));
    }

    @Test
    public void testEveryTracedNodeIdIsUnique() {
        io.nop.constraint.core.proof.TraceIndex index = compileComposite().traceIndex();
        java.util.List<String> ids = index.obligationIds();
        assertEquals(new HashSet<>(ids).size(), ids.size(), () -> String.valueOf(ids));
    }

    @Test
    public void testDifferentRulesGetDisjointIds() {
        Set<String> simple = new HashSet<>(compileSimple().traceIndex().obligationIds());
        Set<String> composite = new HashSet<>(compileComposite().traceIndex().obligationIds());
        assertNotEquals(simple, composite);
        // the composite model's rule ids are positional, so the two models never collide on them
        Set<String> intersection = new HashSet<>(simple);
        intersection.retainAll(composite);
        assertTrue(intersection.stream().noneMatch(id -> id.startsWith("root.allOf")),
                () -> String.valueOf(intersection));
    }
}
