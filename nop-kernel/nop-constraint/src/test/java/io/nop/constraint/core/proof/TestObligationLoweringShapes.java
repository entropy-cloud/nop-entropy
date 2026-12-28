/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.KeyEquivalence;
import io.nop.constraint.model.KeyMissingPolicy;
import io.nop.constraint.model.QuantifierKind;
import io.nop.constraint.model.SortComparator;
import io.nop.constraint.model.SortDirection;
import io.nop.constraint.model.SortNullPolicy;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.aggregateCompare;
import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.collectionCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.distinctCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.factCall;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.listLiteral;
import static io.nop.constraint.model.ConstraintModelBuilder.opaqueBool;
import static io.nop.constraint.model.ConstraintModelBuilder.opaqueValue;
import static io.nop.constraint.model.ConstraintModelBuilder.quantifier;
import static io.nop.constraint.model.ConstraintModelBuilder.ref;
import static io.nop.constraint.model.ConstraintModelBuilder.sizeSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.sortedCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.sortedSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lowering shape tests: ForEach lowers to RuleForAll, quantifiers to QuantifierForAll/Exists,
 * CollectionCheck emits exactly one atom carrying the full spec fields, Ref inlines the set body
 * from the same compiled model, FactCall/FactBool lower to Fact, OpaqueExpr lowers to
 * UNSUPPORTED_EXPR, Derived lowers to Derived; plus the v1 required-constructor reachability list
 * and the direct-construction verification of the capability-surface atoms.
 */
public class TestObligationLoweringShapes {

    private static final ConstraintModel MODEL = ProofTestSupport.model();
    private static final ConstraintObligationLowerer LOWERER = new ConstraintObligationLowerer(MODEL);

    private static ConstraintObligation single(LoweringResult result) {
        assertTrue(result instanceof LoweringResult.Obligations, () -> String.valueOf(result));
        List<ConstraintObligation> obligations = ((LoweringResult.Obligations) result).obligations();
        assertEquals(1, obligations.size(), () -> String.valueOf(result));
        return obligations.get(0);
    }

    // ----- ForEach / Quantifier constructors -----

    @Test
    public void testForEachLowersToRuleForAllWithSelectionAndVars() {
        ConstraintRule forEach = forEach(listLiteral(lit(1)), "e", "i", check(boolLit(true)));
        ConstraintObligation obligation = single(LOWERER.lower(forEach));
        assertSame(ConstraintObligation.RuleForAll.class, obligation.getClass());
        ConstraintObligation.RuleForAll all = (ConstraintObligation.RuleForAll) obligation;
        assertEquals("e", all.elementVar());
        assertEquals("i", all.indexVar());
        // the selection is unbound at lowering time: status is bound at proof time
        assertNull(all.selection().status());
        assertNotNull(all.selection().collection());
        assertSame(ConstraintObligation.Invariant.class, all.body().getClass());
    }

    @Test
    public void testQuantifierKindSelectsConstructor() {
        ValueExpr domain = listLiteral(lit(1));
        BoolExpr body = boolLit(true);
        assertSame(ConstraintObligation.QuantifierForAll.class,
                single(LOWERER.lower(quantifier(QuantifierKind.ALL, domain, "e", TypeRef.of("String"), body)))
                        .getClass());
        assertSame(ConstraintObligation.QuantifierExists.class,
                single(LOWERER.lower(quantifier(QuantifierKind.ANY, domain, "e", TypeRef.of("String"), body)))
                        .getClass());
        ConstraintObligation none = single(
                LOWERER.lower(quantifier(QuantifierKind.NONE, domain, "e", TypeRef.of("String"), body)));
        assertSame(ConstraintObligation.QuantifierExists.class, none.getClass());
        // NONE lowers to the existential over the NEGATED body
        assertSame(ConstraintObligation.Not.class,
                ((ConstraintObligation.QuantifierExists) none).body().getClass());
    }

    // ----- CollectionCheck emits exactly one atom with the full spec fields -----

    @Test
    public void testSizeCheckEmitsSingleSizeAtomWithBounds() {
        ConstraintObligation obligation = single(LOWERER.lower(collectionCheck(sizeSpec(1, 5))));
        assertSame(ConstraintObligation.Size.class, obligation.getClass());
        ConstraintObligation.Size size = (ConstraintObligation.Size) obligation;
        assertEquals(1, size.minSize());
        assertEquals(5, size.maxSize());
        // the collection is the current focus (the canonical node carries no collection expr)
        assertEquals("$this", size.collection());
    }

    @Test
    public void testUniqueCheckEmitsSingleUniqueAtomWithSpecFields() {
        var check = collectionCheck(uniqueCheck(uniqueSpec(valNav(valVar("e"), prop("sku")), true,
                KeyMissingPolicy.VIOLATION, KeyEquivalence.CASE_INSENSITIVE)));
        ConstraintObligation obligation = single(LOWERER.lower(check));
        assertSame(ConstraintObligation.Unique.class, obligation.getClass());
        ConstraintObligation.Unique unique = (ConstraintObligation.Unique) obligation;
        assertTrue(unique.ignoreNull());
        assertEquals(KeyMissingPolicy.VIOLATION, unique.keyMissing());
        assertEquals(KeyEquivalence.CASE_INSENSITIVE, unique.equivalence());
        assertNotNull(unique.key());
    }

    @Test
    public void testSortedCheckEmitsSingleSortedAtomWithSpecFields() {
        var check = collectionCheck(sortedCheck(sortedSpec(SortComparator.CASE_INSENSITIVE,
                SortDirection.DESC, SortNullPolicy.UNPROVABLE)));
        ConstraintObligation obligation = single(LOWERER.lower(check));
        assertSame(ConstraintObligation.Sorted.class, obligation.getClass());
        ConstraintObligation.Sorted sorted = (ConstraintObligation.Sorted) obligation;
        assertEquals(SortComparator.CASE_INSENSITIVE, sorted.comparator());
        assertEquals(SortDirection.DESC, sorted.direction());
        assertEquals(SortNullPolicy.UNPROVABLE, sorted.nullPolicy());
    }

    @Test
    public void testDistinctCheckEmitsSingleDistinctAtom() {
        ConstraintObligation obligation = single(LOWERER.lower(collectionCheck(distinctCheck())));
        assertSame(ConstraintObligation.Distinct.class, obligation.getClass());
        // no composite CollectionCheck shell is emitted for the canonical rule
        assertTrue(!(obligation instanceof ConstraintObligation.CollectionCheck));
    }

    // ----- Ref inlines the set body -----

    @Test
    public void testRefInlinesSetBodyFromSameCompiledModel() {
        ConstraintObligation obligation = single(LOWERER.lower(ref("s", Map.of())));
        assertSame(ConstraintObligation.And.class, obligation.getClass());
        List<ConstraintObligation> parts = ((ConstraintObligation.And) obligation).parts();
        assertEquals(1, parts.size());
        // the set body check(compare(EQ, 1, 1)) inlines to the Eq atom (NOT a Ref node)
        assertSame(ConstraintObligation.Eq.class, parts.get(0).getClass());
    }

    @Test
    public void testRefLoweringIsIdempotentAcrossInstances() {
        assertEquals(single(LOWERER.lower(ref("s", Map.of()))),
                single(new ConstraintObligationLowerer(MODEL).lower(ref("s", Map.of()))));
    }

    // ----- Fact / Derived / OpaqueExpr -----

    @Test
    public void testFactCallAndFactBoolLowerToFact() {
        ConstraintObligation.Fact fact = (ConstraintObligation.Fact) single(
                LOWERER.lower(factCall("f", List.of(lit(1)), TypeRef.DYNAMIC)));
        assertEquals("f", fact.name());
        assertEquals(1, fact.args().size());
        assertSame(ConstraintObligation.Fact.class,
                single(LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.factBool("f", List.of())))
                        .getClass());
    }

    @Test
    public void testOpaqueExprIsUnprovableUnsupportedExprForBoolAndValue() {
        for (Object node : List.of(opaqueBool("$x + $y", TypeRef.DYNAMIC),
                opaqueValue("$x + $y", TypeRef.DYNAMIC))) {
            LoweringResult result = node instanceof BoolExpr ? LOWERER.lower((BoolExpr) node)
                    : LOWERER.lower((ValueExpr) node);
            assertTrue(result instanceof LoweringResult.Unprovable, () -> String.valueOf(result));
            assertEquals(UnprovableReason.UNSUPPORTED_EXPR, ((LoweringResult.Unprovable) result).reason());
            assertSame(node, ((LoweringResult.Unprovable) result).node());
        }
    }

    @Test
    public void testDerivedLowersToDerivedAtom() {
        assertSame(ConstraintObligation.Derived.class, single(LOWERER.lower(derived("total"))).getClass());
    }

    // ----- v1 required constructor reachability (16 canonical-emittable) -----

    /**
     * The canonical-emittable constructors of the v1 required coverage list must each be reachable
     * through at least one lowering path.
     */
    @Test
    public void testRequiredConstructorsAreReachableThroughLowering() {
        assertReachable(ConstraintObligation.Present.class,
                LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.isPresent(valVar("$this"),
                        io.nop.constraint.model.PresencePolicy.NOT_NULL)));
        assertReachable(ConstraintObligation.NotNull.class,
                LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.isNull(valVar("$this"))));
        assertReachable(ConstraintObligation.TypeOf.class,
                LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.typeOf(valVar("$this"),
                        TypeRef.of("String"))));
        assertReachable(ConstraintObligation.Size.class, LOWERER.lower(collectionCheck(sizeSpec(1, null))));
        assertReachable(ConstraintObligation.Unique.class, LOWERER.lower(collectionCheck(
                uniqueCheck(uniqueSpec(valVar("e"), false, KeyMissingPolicy.IGNORE,
                        KeyEquivalence.VALUE)))));
        assertReachable(ConstraintObligation.Sorted.class, LOWERER.lower(collectionCheck(
                sortedCheck(sortedSpec(SortComparator.NATURAL, SortDirection.ASC, SortNullPolicy.IGNORE)))));
        assertReachable(ConstraintObligation.RuleForAll.class,
                LOWERER.lower(forEach(listLiteral(lit(1)), "e", null, check(boolLit(true)))));
        assertReachable(ConstraintObligation.QuantifierForAll.class,
                LOWERER.lower(quantifier(QuantifierKind.ALL, listLiteral(lit(1)), "e", TypeRef.of("String"),
                        boolLit(true))));
        assertReachable(ConstraintObligation.QuantifierExists.class,
                LOWERER.lower(quantifier(QuantifierKind.ANY, listLiteral(lit(1)), "e", TypeRef.of("String"),
                        boolLit(true))));
        assertReachable(ConstraintObligation.ArithEq.class,
                LOWERER.lower(compare(io.nop.constraint.model.CompareOp.EQ,
                        io.nop.constraint.model.ConstraintModelBuilder.arith(
                                io.nop.constraint.model.ArithOp.ADD, lit(1), lit(2)), lit(3))));
        assertReachable(ConstraintObligation.Invariant.class, LOWERER.lower(check(boolLit(true))));
        assertReachable(ConstraintObligation.Select.class,
                LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.select(listLiteral(lit(1)),
                        "e", valVar("e"), null)));
        assertReachable(ConstraintObligation.Count.class,
                LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.aggregate(AggregateKind.COUNT,
                        listLiteral(lit(1)))));
        assertReachable(ConstraintObligation.Fact.class,
                LOWERER.lower(factCall("f", List.of(), TypeRef.DYNAMIC)));
        assertReachable(ConstraintObligation.Focus.class,
                LOWERER.lower(io.nop.constraint.model.ConstraintModelBuilder.focus(valVar("$this"),
                        check(boolLit(true)))));
        assertReachable(ConstraintObligation.Derived.class, LOWERER.lower(derived("total")));
    }

    private static void assertReachable(Class<? extends ConstraintObligation> expected,
                                        LoweringResult result) {
        assertTrue(result instanceof LoweringResult.Obligations, () -> String.valueOf(result));
        for (ConstraintObligation obligation : ((LoweringResult.Obligations) result).obligations())
            if (containsKind(obligation, expected))
                return;
        throw new AssertionError("required constructor not reachable: " + expected.getName()
                + " in " + result);
    }

    /**
     * Walks the composite obligation tree looking for a constructor of the given kind.
     */
    private static boolean containsKind(ConstraintObligation obligation,
                                        Class<? extends ConstraintObligation> expected) {
        if (obligation.getClass() == expected)
            return true;
        List<ConstraintObligation> children = new java.util.ArrayList<>();
        if (obligation instanceof ConstraintObligation.And and)
            children.addAll(and.parts());
        else if (obligation instanceof ConstraintObligation.Or or)
            children.addAll(or.parts());
        else if (obligation instanceof ConstraintObligation.ExactlyOne exactlyOne)
            children.addAll(exactlyOne.parts());
        else if (obligation instanceof ConstraintObligation.Not not)
            children.add(not.part());
        else if (obligation instanceof ConstraintObligation.When when) {
            children.add(when.guard());
            children.add(when.body());
        } else if (obligation instanceof ConstraintObligation.Cases cases) {
            for (ConstraintObligation.Cases.GuardedObligation branch : cases.branches()) {
                children.add(branch.guard());
                children.add(branch.body());
            }
            if (cases.elseBody() != null)
                children.add(cases.elseBody());
        } else if (obligation instanceof ConstraintObligation.RuleForAll all)
            children.add(all.body());
        else if (obligation instanceof ConstraintObligation.QuantifierForAll all)
            children.add(all.body());
        else if (obligation instanceof ConstraintObligation.QuantifierExists exists)
            children.add(exists.body());
        else if (obligation instanceof ConstraintObligation.Focus focus)
            children.add(focus.body());
        else if (obligation instanceof ConstraintObligation.Let let)
            children.add(let.body());
        for (ConstraintObligation child : children)
            if (containsKind(child, expected))
                return true;
        return false;
    }

    // ----- capability-surface atoms: direct construction verification -----

    /**
     * {@code In} is directly reachable through the canonical {@code Compare(EQ, x, ListLiteral)}
     * lowering; {@code Range}, {@code Regex}, {@code Transition} and {@code DynamicForAll} have
     * NO canonical emission path today (the canonical CompareOp set is comparison-only; there is
     * no transition / dynamic-schema authoring surface). They are registry-defined proof-IR
     * capability surface for external proof engines, verified here by direct construction: real,
     * immutable, field-exact types &mdash; not hollow placeholders.
     */
    @Test
    public void testInIsReachableThroughListLiteralComparison() {
        ConstraintObligation obligation = single(LOWERER.lower(compare(
                io.nop.constraint.model.CompareOp.EQ, valVar("$this"),
                listLiteral(lit("a"), lit("b")))));
        assertSame(ConstraintObligation.In.class, obligation.getClass());
        ConstraintObligation.In in = (ConstraintObligation.In) obligation;
        assertEquals(2, in.values().size());
    }

    @Test
    public void testCapabilitySurfaceAtomsAreRealImmutableTypes() {
        ValueCarrier path = new ValueCarrier.PathValue("$this");
        ValueCarrier bound = new ValueCarrier.LiteralValue(1);

        ConstraintObligation.Range range = new ConstraintObligation.Range("$this", bound, null);
        assertEquals("$this", range.path());
        assertSame(bound, range.min());
        assertNull(range.max());
        // value equality of an identically built atom
        assertEquals(range, new ConstraintObligation.Range("$this", bound, null));

        ConstraintObligation.Regex regex = new ConstraintObligation.Regex("$this", "[a-z]+");
        assertEquals("[a-z]+", regex.pattern());

        ConstraintObligation.Transition transition = new ConstraintObligation.Transition(
                path, new ValueCarrier.VarValue("$next"), boolLit(true));
        assertSame(path, transition.prev());

        ConstraintObligation.DynamicForAll dynamic = new ConstraintObligation.DynamicForAll(
                "schema.Order", "order.lines", List.of("id"), true, List.of("trim"), "UNPROVABLE",
                "VIOLATION");
        assertEquals(List.of("id"), dynamic.keyFields());
        assertTrue(dynamic.requiredFlag());
        assertEquals("UNPROVABLE", dynamic.onMissing());
        assertEquals("VIOLATION", dynamic.onMalformed());

        // required scalar fields are guarded: empty bodies are rejected
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConstraintObligation.Regex("$this", ""));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConstraintObligation.DynamicForAll("s", "d", List.of(), true, List.of(), "",
                        "VIOLATION"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConstraintObligation.Range("$this", null, null));
    }

    @Test
    public void testAggregateCompareEqEmbedsAggregateAtom() {
        ConstraintObligation.Eq eq = (ConstraintObligation.Eq) single(LOWERER.lower(
                aggregateCompare(AggregateKind.MAX, listLiteral(lit(1)),
                        io.nop.constraint.model.CompareOp.EQ, lit(9))));
        ValueCarrier.ObligationValue left = (ValueCarrier.ObligationValue) eq.left();
        assertSame(ConstraintObligation.Max.class, left.obligation().getClass());
    }

    // ----- compiled-model integration -----

    @Test
    public void testLowererConsumesCompilerProducedModel() {
        // the lowerer is constructed against a model produced by the compiler and lowers its
        // canonical root rule (integration seam of the Closure Gate)
        ConstraintSet set = MODEL.constraintSets().get(0);
        assertEquals("s", set.id());
        ConstraintObligation obligation = single(LOWERER.lower(MODEL.rootRule()));
        assertSame(ConstraintObligation.Invariant.class, obligation.getClass());
    }
}
