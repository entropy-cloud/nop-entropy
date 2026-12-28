/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import io.nop.api.core.exceptions.NopException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Immutability tests: a frozen {@link ConstraintModelDraft} rejects every mutation with
 * {@link NopException}, and canonical types defensively copy their collection/map fields so callers
 * cannot change them after construction.
 */
public class TestImmutability {

    @Test
    public void testFrozenDraftRejectsAllMutations() {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType("Order");
        draft.setSchema("nop/meta/Order.xmeta");
        draft.setSource(SourceRef.NONE);
        draft.putParam("k", 1);
        draft.addFactDeclaration(ConstraintFactDecl.of("isBlack", List.of("Order"), TypeRef.of("Boolean"), false));
        draft.addDerivedProperty(ConstraintDerivedProperty.of("total", TypeRef.of("Order"),
                TypeRef.of("Decimal"), null, List.of(), false));
        draft.addConstraintSet(ConstraintSet.of("set1", TypeRef.of("Order"), Map.of(),
                List.of()));
        draft.setRootRule(ConstraintRule.Check.of(BoolExpr.Literal.of(true)));

        draft.freeze(true);
        assertTrue(draft.isFrozen());

        assertThrows(NopException.class, () -> draft.setTargetType("Other"));
        assertThrows(NopException.class, () -> draft.setSchema("other"));
        assertThrows(NopException.class, () -> draft.setSource(SourceRef.NONE));
        assertThrows(NopException.class, () -> draft.putParam("k2", 2));
        assertThrows(NopException.class, () -> draft.addFactDeclaration(ConstraintFactDecl.of("f",
                List.of(), TypeRef.of("Boolean"), false)));
        assertThrows(NopException.class, () -> draft.addDerivedProperty(ConstraintDerivedProperty.of("d",
                TypeRef.of("Order"), TypeRef.of("String"), null, List.of(), false)));
        assertThrows(NopException.class, () -> draft.addConstraintSet(ConstraintSet.of("set2",
                TypeRef.of("Order"), Map.of(), List.of())));
        assertThrows(NopException.class, () -> draft.setRootRule(ConstraintRule.Check.of(BoolExpr.Literal.of(false))));

        // frozen draft still exposes its content
        assertEquals("Order", draft.getTargetType());
        assertEquals(1, draft.getFactDeclarations().size());
    }

    @Test
    public void testUnfrozenDraftAcceptsMutations() {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        assertFalse(draft.isFrozen());
        draft.setTargetType("Order");
        draft.freeze(false);
        draft.setTargetType("Customer");
        assertEquals("Customer", draft.getTargetType());
    }

    @Test
    public void testDraftGettersReturnUnmodifiableSnapshots() {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.putParam("k", 1);
        Map<String, Object> params = draft.getParams();
        assertThrows(UnsupportedOperationException.class, () -> params.put("k2", 2));
        List<ConstraintSet> sets = draft.getConstraintSets();
        assertThrows(UnsupportedOperationException.class, () -> sets.add(ConstraintSet.of("s",
                TypeRef.of("Order"), Map.of(), List.of())));

        // mutating the snapshot copy does not affect the draft
        Map<String, Object> second = new HashMap<>(draft.getParams());
        second.put("k2", 2);
        assertEquals(Map.of("k", 1), draft.getParams());
    }

    @Test
    public void testCanonicalTypesDefensivelyCopyCollections() {
        List<ConstraintRule> mutableRules = new ArrayList<>();
        mutableRules.add(ConstraintRule.Check.of(BoolExpr.Literal.of(true)));
        ConstraintSet set = ConstraintSet.of("set1", TypeRef.of("Order"), new HashMap<>(), mutableRules);

        mutableRules.add(ConstraintRule.Check.of(BoolExpr.Literal.of(false)));
        assertEquals(1, set.rules().size());
        assertThrows(UnsupportedOperationException.class, () -> set.rules().add(mutableRules.get(0)));
        assertThrows(UnsupportedOperationException.class, () -> set.params().put("k", 1));

        Map<String, Object> params = new HashMap<>();
        params.put("a", 1);
        ConstraintModel model = ConstraintModel.of("Order", "nop/meta/Order.xmeta", params,
                new ArrayList<>(), new ArrayList<>(), List.of(set),
                ConstraintRule.Check.of(BoolExpr.Literal.of(true)), SourceRef.NONE);
        params.put("b", 2);
        assertEquals(Map.of("a", 1), model.params());
        assertThrows(UnsupportedOperationException.class, () -> model.params().put("c", 3));
        assertThrows(UnsupportedOperationException.class,
                () -> model.constraintSets().add(ConstraintSet.of("s2", TypeRef.of("Order"), Map.of(), List.of())));
    }

    @Test
    public void testDiagnosticCollectionsAreUnmodifiable() {
        List<ConstraintDiagnostic> causes = new ArrayList<>();
        ConstraintDiagnostic diagnostic = ConstraintDiagnostic.of("NOP-CHECK-1", "nop.test.msg",
                new HashMap<>(), ConstraintSeverity.ERROR, DataPath.of("items[2].sku"), SourceRef.NONE,
                "c1", "o1", causes, Disposition.EVALUATED);
        causes.add(diagnostic);
        assertEquals(0, diagnostic.causes().size());
        assertThrows(UnsupportedOperationException.class, () -> diagnostic.causes().add(diagnostic));
        assertThrows(UnsupportedOperationException.class, () -> diagnostic.params().put("k", 1));

        List<ConstraintDiagnostic> diagnostics = new ArrayList<>();
        ConstraintResult result = ConstraintResult.of(RuleResult.VIOLATED, diagnostics, "bad");
        diagnostics.add(diagnostic);
        assertEquals(0, result.diagnostics().size());
        assertTrue(!result.isValid());
    }

    @Test
    public void testBuilderSnapshotsAreIndependent() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder().targetType("Order");
        ConstraintModelDraft first = builder.build();
        builder.targetType("Customer");
        ConstraintModelDraft second = builder.build();
        assertEquals("Order", first.getTargetType());
        assertEquals("Customer", second.getTargetType());

        first.freeze(true);
        // freezing a snapshot must not freeze later snapshots of the same builder
        ConstraintModelDraft third = builder.build();
        third.setTargetType("Anything");
        assertEquals("Anything", third.getTargetType());
    }
}
