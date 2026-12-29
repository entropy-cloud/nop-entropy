/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.conformance;

import io.nop.constraint.core.ConstraintValidationContext;
import io.nop.constraint.core.engine.ConstraintEngine;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintResult;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.EvalOutcome;
import io.nop.constraint.model.KeyEquivalence;
import io.nop.constraint.model.KeyMissingPolicy;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.constraint.model.ConstraintModelBuilder.collectionCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.sizeSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * WI11 conformance: the collection/navigation audit rows — a CollectionCheck whose focus value is
 * a {@link Map} (entry view) and one whose focus is a {@link Set} (stable iteration order). Both
 * go through the WI2 compiler and the engine exactly like the production path. ForEach-over-Map
 * and ForEach-over-Set are already pinned by TestCollections.
 */
public class TestConformanceCollections {

    private static ConstraintModel model(ConstraintRule rootRule) {
        ConstraintModelDraft draft = new ConstraintModelDraft();
        draft.setTargetType("test.Object");
        draft.setRootRule(rootRule);
        return new io.nop.constraint.core.ConstraintModelCompiler().compile(draft);
    }

    private static ConstraintResult run(ConstraintRule rootRule, Object value) {
        return ConstraintEngine.validate(value, model(rootRule),
                ConstraintValidationContext.builder().build());
    }

    private static ConstraintRule uniqueBySku() {
        return collectionCheck(uniqueCheck(uniqueSpec(
                valNav(valVar("$this"), prop("sku")), false,
                KeyMissingPolicy.VIOLATION, KeyEquivalence.VALUE)));
    }

    @Test
    public void testCollectionCheckSizeOnMapFocus() {
        // a Map focus iterates as its entry view: Size counts entries
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("a", 1);
        map.put("b", 2);
        ConstraintResult ok = run(collectionCheck(sizeSpec(2, 2)), map);
        assertEquals(EvalOutcome.SATISFIED, ok.outcome(), String.valueOf(ok.diagnostics()));

        ConstraintResult violated = run(collectionCheck(sizeSpec(3, null)), map);
        assertEquals(EvalOutcome.VIOLATED, violated.outcome());
        assertEquals("nop.constraint.size", violated.diagnostics().get(0).code());
    }

    @Test
    public void testCollectionCheckUniqueOnMapFocus() {
        // unique-key over a Map focus navigates the entry values through the entry view
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("first", Map.of("sku", "A"));
        map.put("second", Map.of("sku", "B"));
        ConstraintResult ok = run(uniqueBySku(), map);
        assertEquals(EvalOutcome.SATISFIED, ok.outcome(), String.valueOf(ok.diagnostics()));

        Map<String, Object> dup = new LinkedHashMap<>();
        dup.put("first", Map.of("sku", "A"));
        dup.put("second", Map.of("sku", "A"));
        ConstraintResult violated = run(uniqueBySku(), dup);
        assertEquals(EvalOutcome.VIOLATED, violated.outcome());
        assertEquals("nop.constraint.unique", violated.diagnostics().get(0).code());
        assertEquals("A", violated.diagnostics().get(0).params().get("key"));
    }

    @Test
    public void testCollectionCheckOnSetFocusIsStable() {
        // a Set focus iterates deterministically (LinkedHashSet here): Unique must find the
        // duplicate regardless of hash order, with stable first/duplicate indices
        Set<Object> values = new LinkedHashSet<>(Arrays.asList(
                Map.of("sku", "A", "row", 1),
                Map.of("sku", "B", "row", 1),
                Map.of("sku", "A", "row", 2),
                Map.of("sku", "A", "row", 3)));
        assertEquals(4, values.size(), "precondition: four distinct map instances");

        ConstraintResult result = run(uniqueBySku(), values);
        assertEquals(EvalOutcome.VIOLATED, result.outcome());
        assertEquals("nop.constraint.unique", result.diagnostics().get(0).code());
        assertEquals("A", result.diagnostics().get(0).params().get("key"));

        // stability: two engine runs over the same Set focus (and over an equal fresh copy)
        // must report the identical first/duplicate index pair — Set kind never leaks hash
        // iteration order into the diagnostic
        ConstraintResult second = run(uniqueBySku(), values);
        Set<Object> copy = new LinkedHashSet<>(values);
        ConstraintResult third = run(uniqueBySku(), copy);
        for (ConstraintResult rerun : List.of(second, third)) {
            assertEquals(result.diagnostics().get(0).params().get("firstIndex"),
                    rerun.diagnostics().get(0).params().get("firstIndex"),
                    "firstIndex must be stable across runs");
            assertEquals(result.diagnostics().get(0).params().get("duplicateIndex"),
                    rerun.diagnostics().get(0).params().get("duplicateIndex"),
                    "duplicateIndex must be stable across runs");
        }

        // a duplicate-free Set is satisfied, proving the violation above came from the keys
        Set<Object> clean = new LinkedHashSet<>(List.of(
                Map.of("sku", "A"), Map.of("sku", "B")));
        ConstraintResult ok = run(uniqueBySku(), clean);
        assertEquals(EvalOutcome.SATISFIED, ok.outcome(), String.valueOf(ok.diagnostics()));
    }
}
