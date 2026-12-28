/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.core.value.ConstraintValue;
import io.nop.constraint.core.value.ConstraintValue.Kind;
import io.nop.constraint.model.QuantifierKind;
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
import static io.nop.constraint.model.ConstraintModelBuilder.collectionCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.distinctCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.isMissing;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.quantifier;
import static io.nop.constraint.model.ConstraintModelBuilder.ref;
import static io.nop.constraint.model.ConstraintModelBuilder.sizeSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.sortedCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.sortedSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Collection semantics (design 02 section 6): the three layers (CollectionCheck, ForEach,
 * Quantifier), the empty/Missing/Null boundaries, element data paths, and Unique/Sorted/Distinct
 * violation paths and params. Collection checks and ForEach operate on the current focus, matching
 * the canonical lowering (the authored collection becomes the focus).
 */
public class TestCollections {

    /** items[0].sku=A status=ACTIVE, items[1].sku=B status=INACTIVE, items[2].sku=C status=ACTIVE */
    private static Map<String, Object> orderWithItems() {
        Map<String, Object> i0 = new LinkedHashMap<>();
        i0.put("sku", "A");
        i0.put("status", "ACTIVE");
        Map<String, Object> i1 = new LinkedHashMap<>();
        i1.put("sku", "B");
        i1.put("status", "INACTIVE");
        Map<String, Object> i2 = new LinkedHashMap<>();
        i2.put("sku", "C");
        i2.put("status", "ACTIVE");
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("items", Arrays.asList(i0, i1, i2));
        return order;
    }

    private static io.nop.constraint.model.ValueExpr itemsExpr() {
        return valNav(valVar("$this"), prop("items"));
    }

    // ----- ConstraintValue kinds / boundaries -----

    @Test
    public void testConstraintValueKindsAndBoundaries() {
        assertEquals(Kind.MISSING, ConstraintValue.missing().kind());
        assertEquals(Kind.NULL, ConstraintValue.nullValue().kind());
        ConstraintValue seq = ConstraintValue.of(List.of(), io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema.instance());
        assertEquals(Kind.SEQ, seq.kind());
        assertTrue(seq.isEmpty());
        assertEquals(0, seq.size());
        ConstraintValue blank = ConstraintValue.of("  ", io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema.instance());
        assertTrue(blank.isBlank());
        assertTrue(!blank.isEmpty());
        ConstraintValue emptyString = ConstraintValue.of("", io.nop.constraint.core.spi.plain.PlainObjectConstraintSchema.instance());
        assertTrue(emptyString.isEmpty());
        assertTrue(emptyString.isBlank()); // "" is blank: empty counts as blank
    }

    // ----- ForEach -----

    @Test
    public void testForEachEmptyIsSatisfiedMissingNullNotApplicable() {
        // empty -> SATISFIED
        assertSatisfied(run(forEach(itemsExpr(), "item", null,
                io.nop.constraint.model.ConstraintModelBuilder.allOf()), obj("items", List.of())));
        // missing -> NOT_APPLICABLE
        assertNotApplicable(run(forEach(itemsExpr(), "item", null, violatedBody()),
                new LinkedHashMap<>()));
        // null -> NOT_APPLICABLE
        assertNotApplicable(run(forEach(itemsExpr(), "item", null, violatedBody()),
                obj("items", null)));
    }

    private static io.nop.constraint.model.ConstraintRule violatedBody() {
        return io.nop.constraint.model.ConstraintModelBuilder.check(io.nop.constraint.model.ConstraintModelBuilder.boolLit(false));
    }

    @Test
    public void testForEachElementDataPathAndIndexVar() {
        io.nop.constraint.model.ConstraintRule rule = forEach(
                itemsExpr(), "item", "idx",
                io.nop.constraint.model.ConstraintModelBuilder.check(
                        isPresent(valNav(valVar("item"), prop("sku")),
                                io.nop.constraint.model.PresencePolicy.NOT_BLANK)));
        Map<String, Object> i0 = new LinkedHashMap<>();
        i0.put("sku", "A");
        Map<String, Object> i1 = new LinkedHashMap<>();
        i1.put("sku", "");
        Map<String, Object> order = new LinkedHashMap<>();
        order.put("items", Arrays.asList(i0, i1));
        io.nop.constraint.model.ConstraintResult result = run(rule, order);
        assertViolated(result);
        assertEquals(1, result.diagnostics().size(), () -> String.valueOf(result.diagnostics()));
        assertEquals("items[1].sku", result.diagnostics().get(0).dataPath().value());
        assertEquals("nop.constraint.check", result.diagnostics().get(0).code());
    }

    @Test
    public void testForEachMapIteratesByKeyWithKeyValue() {
        Map<String, Object> carrier = new LinkedHashMap<>();
        Map<String, Object> prices = new LinkedHashMap<>();
        prices.put("B", 2);
        prices.put("A", 1);
        carrier.put("prices", prices);
        io.nop.constraint.model.ConstraintRule rule = forEach(
                valNav(valVar("$this"), prop("prices")), "price", "key",
                io.nop.constraint.model.ConstraintModelBuilder.check(compare(io.nop.constraint.model.CompareOp.EQ, valVar("key"), lit("A"))));
        io.nop.constraint.model.ConstraintResult result = run(rule, carrier);
        // keys iterate in stable order: the first element (key A) passes, the second (key B) fails
        assertViolated(result);
        assertEquals("prices[B]", result.diagnostics().get(0).dataPath().value());
        assertTrue(result.diagnostics().get(0).dataPath().value().endsWith("[B]"));
    }

    @Test
    public void testForEachSetStableOrderAndRef() {
        Map<String, Object> carrier = new LinkedHashMap<>();
        carrier.put("tags", new java.util.LinkedHashSet<>(Arrays.asList("x", "y")));
        io.nop.constraint.model.ConstraintModelDraft draft = new io.nop.constraint.model.ConstraintModelDraft();
        io.nop.constraint.model.ConstraintModelBuilder builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.addConstraintSet("TagSet", io.nop.constraint.model.TypeRef.DYNAMIC, Map.of(),
                List.of(io.nop.constraint.model.ConstraintModelBuilder.check(compare(io.nop.constraint.model.CompareOp.EQ, valVar("$this"), lit("x")))));
        builder.rootRule(forEach(valNav(valVar("$this"), prop("tags")), "tag", null,
                ref("TagSet", Map.of())));
        // tags sets are unordered: element "y" violates (set iterates in stable order)
        io.nop.constraint.model.ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine
                .validate(carrier, new io.nop.constraint.core.ConstraintModelCompiler().compile(builder.build()),
                        EngineTestSupport.context());
        assertViolated(result);
        assertEquals(1, result.diagnostics().size());
    }

    // ----- Quantifier -----

    private static io.nop.constraint.model.ConstraintRule quantifierOverItems(QuantifierKind kind) {
        return io.nop.constraint.model.ConstraintModelBuilder.check(quantifier(kind,
                valNav(valVar("$this"), prop("items")), "item", io.nop.constraint.model.TypeRef.DYNAMIC,
                isPresent(valNav(valVar("item"), prop("sku")),
                        io.nop.constraint.model.PresencePolicy.NOT_BLANK)));
    }

    @Test
    public void testQuantifierBoundaries() {
        Map<String, Object> order = orderWithItems();
        // items[1].sku is present: ALL true, ANY true, NONE false
        assertSatisfied(run(quantifierOverItems(QuantifierKind.ALL), order));
        assertSatisfied(run(quantifierOverItems(QuantifierKind.ANY), order));
        assertViolated(run(quantifierOverItems(QuantifierKind.NONE), order));

        // empty: ALL([])=true, ANY([])=false, NONE([])=true
        Map<String, Object> empty = obj("items", List.of());
        assertSatisfied(run(quantifierOverItems(QuantifierKind.ALL), empty));
        assertViolated(run(quantifierOverItems(QuantifierKind.ANY), empty));
        assertSatisfied(run(quantifierOverItems(QuantifierKind.NONE), empty));

        // Missing/Null domain -> UNKNOWN (never vacuously true)
        assertUnknown(run(quantifierOverItems(QuantifierKind.ALL), new LinkedHashMap<>()));
        assertUnknown(run(quantifierOverItems(QuantifierKind.ALL), obj("items", null)));
    }

    private static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    @Test
    public void testQuantifierDetectsViolatingElement() {
        Map<String, Object> order = obj("items", Arrays.asList(
                obj("sku", "A"), obj("sku", "")));
        // ALL: one element fails NOT_BLANK
        assertViolated(run(quantifierOverItems(QuantifierKind.ALL), order));
        // ANY: one element passes
        assertSatisfied(run(quantifierOverItems(QuantifierKind.ANY), order));
        // NONE: one element passes -> violated
        assertViolated(run(quantifierOverItems(QuantifierKind.NONE), order));
    }

    // ----- CollectionCheck -----

    @Test
    public void testCollectionCheckMissingNullNotApplicableNonCollectionUnknown() {
        // missing collection -> NOT_APPLICABLE
        assertNotApplicable(run(io.nop.constraint.model.ConstraintModelBuilder.whenRule(
                io.nop.constraint.model.ConstraintModelBuilder.boolLit(false),
                collectionCheck(sizeSpec(1, null))), new LinkedHashMap<>()));
        // a null root is the value-model Null -> NOT_APPLICABLE
        assertNotApplicable(run(collectionCheck(sizeSpec(1, null)), null));
        // non-collection focus (scalar) -> UNKNOWN
        assertUnknown(run(collectionCheck(sizeSpec(1, null)), "scalar"));
    }

    @Test
    public void testCollectionCheckSize() {
        // Size([]) with min=1 is violated (only explicit Size requires elements)
        io.nop.constraint.model.ConstraintResult result = run(
                collectionCheck(sizeSpec(1, null)), List.of());
        assertViolated(result);
        assertEquals("nop.constraint.size", result.diagnostics().get(0).code());
        assertEquals(0, result.diagnostics().get(0).params().get("size"));
        assertEquals(1, result.diagnostics().get(0).params().get("minSize"));
        // the violation path is the collection path itself (the root focus here)
        assertEquals("", result.diagnostics().get(0).dataPath().value());
        // satisfied bounds
        assertSatisfied(run(collectionCheck(sizeSpec(1, 3)), orderWithItems().get("items")));
    }

    @Test
    public void testCollectionCheckUniqueIdentityAndKey() {
        // identity duplicates
        List<Object> dup = Arrays.asList(obj("sku", "A"), obj("sku", "A"));
        io.nop.constraint.model.ConstraintResult result = run(
                collectionCheck(distinctCheck()), dup);
        assertViolated(result);
        assertEquals("nop.constraint.distinct", result.diagnostics().get(0).code());
        assertEquals(0, result.diagnostics().get(0).params().get("firstIndex"));
        assertEquals(1, result.diagnostics().get(0).params().get("duplicateIndex"));
        assertEquals("", result.diagnostics().get(0).dataPath().value());

        // key duplicates with key expression relative to the element
        io.nop.constraint.model.ConstraintRule uniqueByKey = collectionCheck(uniqueCheck(
                uniqueSpec(valNav(valVar("$this"), prop("sku")), false,
                        io.nop.constraint.model.KeyMissingPolicy.VIOLATION,
                        io.nop.constraint.model.KeyEquivalence.VALUE)));
        List<Object> dupKey = Arrays.asList(obj("sku", "A"), obj("sku", "B"), obj("sku", "A"));
        io.nop.constraint.model.ConstraintResult keyResult = run(uniqueByKey, dupKey);
        assertViolated(keyResult);
        assertEquals("nop.constraint.unique", keyResult.diagnostics().get(0).code());
        assertEquals("A", keyResult.diagnostics().get(0).params().get("key"));
        assertEquals(0, keyResult.diagnostics().get(0).params().get("firstIndex"));
        assertEquals(2, keyResult.diagnostics().get(0).params().get("duplicateIndex"));
        // the violation path is the collection path itself, never an element path
    }

    @Test
    public void testCollectionCheckUniqueIgnoreNullAndCaseInsensitive() {
        io.nop.constraint.model.ConstraintRule uniqueIgnoreNull = collectionCheck(uniqueCheck(
                uniqueSpec(valNav(valVar("$this"), prop("sku")), true,
                        io.nop.constraint.model.KeyMissingPolicy.IGNORE,
                        io.nop.constraint.model.KeyEquivalence.CASE_INSENSITIVE)));
        // two null keys are ignored, A/a collapse under CASE_INSENSITIVE
        List<Object> data = Arrays.asList(obj("sku", null), obj("sku", "A"), obj("sku", null),
                obj("sku", "a"));
        io.nop.constraint.model.ConstraintResult result = run(uniqueIgnoreNull, data);
        assertViolated(result);
        assertEquals(1, ((Number) result.diagnostics().get(0).params().get("firstIndex")).intValue());
        assertEquals(3, ((Number) result.diagnostics().get(0).params().get("duplicateIndex")).intValue());
    }

    @Test
    public void testCollectionCheckUniqueKeyMissingPolicies() {
        io.nop.constraint.model.ConstraintRule uniqueKeyMissing = collectionCheck(uniqueCheck(
                uniqueSpec(valNav(valVar("$this"), prop("sku")), false,
                        io.nop.constraint.model.KeyMissingPolicy.VIOLATION,
                        io.nop.constraint.model.KeyEquivalence.VALUE)));
        List<Object> noSku = List.of(obj("status", "ACTIVE"));
        io.nop.constraint.model.ConstraintResult result = run(uniqueKeyMissing, noSku);
        assertViolated(result);
        assertEquals("nop.constraint.unique.keyMissing", result.diagnostics().get(0).code());

        io.nop.constraint.model.ConstraintRule uniqueIgnoreMissing = collectionCheck(uniqueCheck(
                uniqueSpec(valNav(valVar("$this"), prop("sku")), false,
                        io.nop.constraint.model.KeyMissingPolicy.IGNORE,
                        io.nop.constraint.model.KeyEquivalence.VALUE)));
        assertSatisfied(run(uniqueIgnoreMissing, noSku));
    }

    @Test
    public void testCollectionCheckSorted() {
        io.nop.constraint.model.ConstraintRule sortedAsc = collectionCheck(sortedCheck(
                sortedSpec(io.nop.constraint.model.SortComparator.NATURAL,
                        io.nop.constraint.model.SortDirection.ASC,
                        io.nop.constraint.model.SortNullPolicy.IGNORE)));
        assertSatisfied(run(sortedAsc, Arrays.asList(1, 2, 2, 3)));
        io.nop.constraint.model.ConstraintResult result = run(sortedAsc, Arrays.asList(1, 3, 2));
        assertViolated(result);
        assertEquals("nop.constraint.sorted", result.diagnostics().get(0).code());
        assertEquals(2, result.diagnostics().get(0).params().get("index"));
        assertEquals("", result.diagnostics().get(0).dataPath().value());
        // DESC order reversed
        assertSatisfied(run(collectionCheck(sortedCheck(
                sortedSpec(io.nop.constraint.model.SortComparator.NATURAL,
                        io.nop.constraint.model.SortDirection.DESC,
                        io.nop.constraint.model.SortNullPolicy.IGNORE))),
                Arrays.asList(3, 2, 1)));
    }

    @Test
    public void testCollectionCheckDistinctOnPlainValues() {
        assertSatisfied(run(collectionCheck(distinctCheck()), Arrays.asList("a", "b")));
        assertViolated(run(collectionCheck(distinctCheck()), Arrays.asList("a", "a")));
    }

    @Test
    public void testMissingCollectionPresenceNotRequiredByForEach() {
        // ForEach/ALL/NONE do not implicitly require elements: a Missing collection is simply NA
        io.nop.constraint.model.ConstraintRule rule = forEach(
                valNav(valVar("$this"), prop("items")), "item", null,
                io.nop.constraint.model.ConstraintModelBuilder.check(isMissing(valVar("item"))));
        assertNotApplicable(run(rule, new LinkedHashMap<>()));
    }
}
