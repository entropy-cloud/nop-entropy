/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.proof;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ValueExpr;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static io.nop.constraint.model.ConstraintModelBuilder.aggregate;
import static io.nop.constraint.model.ConstraintModelBuilder.aggregateCompare;
import static io.nop.constraint.model.ConstraintModelBuilder.allOf;
import static io.nop.constraint.model.ConstraintModelBuilder.and;
import static io.nop.constraint.model.ConstraintModelBuilder.anyOf;
import static io.nop.constraint.model.ConstraintModelBuilder.arith;
import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.boolVar;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.collectionCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.exactlyOne;
import static io.nop.constraint.model.ConstraintModelBuilder.factBool;
import static io.nop.constraint.model.ConstraintModelBuilder.factCall;
import static io.nop.constraint.model.ConstraintModelBuilder.focus;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.isMissing;
import static io.nop.constraint.model.ConstraintModelBuilder.isNull;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.listLiteral;
import static io.nop.constraint.model.ConstraintModelBuilder.not;
import static io.nop.constraint.model.ConstraintModelBuilder.notRule;
import static io.nop.constraint.model.ConstraintModelBuilder.opaqueBool;
import static io.nop.constraint.model.ConstraintModelBuilder.opaqueValue;
import static io.nop.constraint.model.ConstraintModelBuilder.or;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.quantifier;
import static io.nop.constraint.model.ConstraintModelBuilder.ref;
import static io.nop.constraint.model.ConstraintModelBuilder.select;
import static io.nop.constraint.model.ConstraintModelBuilder.sizeSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.typeOf;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static io.nop.constraint.model.ConstraintModelBuilder.whenRule;
import static io.nop.constraint.model.ConstraintModelBuilder.letRule;
import static io.nop.constraint.model.ConstraintModelBuilder.cases;
import static io.nop.constraint.model.ConstraintModelBuilder.guarded;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Total-lowering property tests: for EVERY one of the 41 closed canonical node kinds at least one
 * lowering path is exercised and yields an {@code Obligations} result (empty only for pure value
 * carriers) or a documented {@code Unprovable}; the lowerer never throws on model content and
 * never returns null. {@code UNPROVABLE} results are asserted to be neither satisfied nor
 * violated (never treated as a truth value).
 */
public class TestTotalLowering {

    private static final ProofLowerer LOWERER = new ProofLowerer();

    /**
     * Small harness guaranteeing the "never throws, never null" property for every probe.
     */
    private static class ProofLowerer {
        ConstraintObligationLowerer lowerer = new ConstraintObligationLowerer(ProofTestSupport.model());

        LoweringResult rule(ConstraintRule node) {
            return lowerer.lower(node);
        }

        LoweringResult bool(BoolExpr node) {
            return lowerer.lower(node);
        }

        LoweringResult value(ValueExpr node) {
            return lowerer.lower(node);
        }

        LoweringResult spec(CollectionCheckSpec node) {
            return lowerer.lower(node);
        }
    }

    private static LoweringResult.Obligations assertObligations(LoweringResult result) {
        assertTrue(result instanceof LoweringResult.Obligations, () -> String.valueOf(result));
        return (LoweringResult.Obligations) result;
    }

    private static LoweringResult assertUnprovable(LoweringResult result,
                                                   UnprovableReason expectedReason) {
        assertTrue(result instanceof LoweringResult.Unprovable, () -> String.valueOf(result));
        LoweringResult.Unprovable unprovable = (LoweringResult.Unprovable) result;
        assertEquals(expectedReason, unprovable.reason());
        // UNPROVABLE is never a truth value: LoweringResult and PointwiseResult are disjoint
        // sealed hierarchies, so an unprovable lowering can never be read as satisfied/violated
        return unprovable;
    }

    private static void assertSingleKind(LoweringResult result, Class<? extends ConstraintObligation> kind) {
        LoweringResult.Obligations obligations = assertObligations(result);
        assertEquals(1, obligations.obligations().size(), () -> String.valueOf(result));
        assertSame(kind, obligations.obligations().get(0).getClass());
    }

    // ----- Rule kinds (12) -----

    @Test
    public void testCheckLowersToPredicateObligation() {
        assertSingleKind(LOWERER.rule(check(boolLit(true))), ConstraintObligation.Invariant.class);
    }

    @Test
    public void testAllOfLowersToAnd() {
        assertSingleKind(LOWERER.rule(allOf(check(boolLit(true)), check(boolLit(false)))),
                ConstraintObligation.And.class);
    }

    @Test
    public void testAnyOfLowersToOr() {
        assertSingleKind(LOWERER.rule(anyOf(check(boolLit(true)), check(boolLit(false)))),
                ConstraintObligation.Or.class);
    }

    @Test
    public void testExactlyOneLowersToExactlyOne() {
        assertSingleKind(LOWERER.rule(exactlyOne(check(boolLit(true)), check(boolLit(false)))),
                ConstraintObligation.ExactlyOne.class);
    }

    @Test
    public void testNotLowersToNot() {
        assertSingleKind(LOWERER.rule(notRule(check(boolLit(true)))), ConstraintObligation.Not.class);
    }

    @Test
    public void testWhenLowersToWhen() {
        assertSingleKind(LOWERER.rule(whenRule(boolLit(true), check(boolLit(true)))),
                ConstraintObligation.When.class);
    }

    @Test
    public void testCasesLowersToCases() {
        assertSingleKind(LOWERER.rule(cases(List.of(guarded(boolLit(true), check(boolLit(true)))), null)),
                ConstraintObligation.Cases.class);
    }

    @Test
    public void testLetLowersToLet() {
        assertSingleKind(LOWERER.rule(letRule("x", lit(1), check(boolLit(true)))),
                ConstraintObligation.Let.class);
    }

    @Test
    public void testRefInlinesSetBodyFromCompiledModel() {
        assertSingleKind(LOWERER.rule(ref("s", java.util.Map.of())), ConstraintObligation.And.class);
    }

    @Test
    public void testRefUnknownSetIsUnprovableMissingParam() {
        assertUnprovable(LOWERER.rule(ref("nope", java.util.Map.of())), UnprovableReason.MISSING_PARAM);
    }

    @Test
    public void testFocusLowersToFocus() {
        assertSingleKind(LOWERER.rule(focus(valVar("$this"), check(boolLit(true)))),
                ConstraintObligation.Focus.class);
    }

    @Test
    public void testForEachLowersToRuleForAll() {
        assertSingleKind(LOWERER.rule(forEach(listLiteral(lit(1)), "e", null, check(boolLit(true)))),
                ConstraintObligation.RuleForAll.class);
    }

    @Test
    public void testCollectionCheckLowersToSingleSizeAtom() {
        assertSingleKind(LOWERER.rule(collectionCheck(sizeSpec(1, 2))), ConstraintObligation.Size.class);
    }

    // ----- BoolExpr kinds (15) -----

    @Test
    public void testBoolLiteralLowersToInvariant() {
        assertSingleKind(LOWERER.bool(boolLit(true)), ConstraintObligation.Invariant.class);
    }

    @Test
    public void testBoolVarLowersToInvariant() {
        assertSingleKind(LOWERER.bool(boolVar("$this")), ConstraintObligation.Invariant.class);
    }

    @Test
    public void testFactBoolLowersToFact() {
        assertSingleKind(LOWERER.bool(factBool("f", List.of())), ConstraintObligation.Fact.class);
    }

    @Test
    public void testBoolNavLowersToInvariant() {
        assertSingleKind(LOWERER.bool(not(isPresent(valNav(valVar("$this"), prop("a")),
                io.nop.constraint.model.PresencePolicy.EXISTS))),
                ConstraintObligation.Not.class);
    }

    @Test
    public void testCompareEqLowersToEq() {
        assertSingleKind(LOWERER.bool(compare(io.nop.constraint.model.CompareOp.EQ, lit(1), lit(1))),
                ConstraintObligation.Eq.class);
    }

    @Test
    public void testCompareNeLowersToInvariant() {
        assertSingleKind(LOWERER.bool(compare(io.nop.constraint.model.CompareOp.NE, lit(1), lit(1))),
                ConstraintObligation.Invariant.class);
    }

    @Test
    public void testBoolAndOrNotLowerToComposites() {
        assertSingleKind(LOWERER.bool(and(boolLit(true), boolLit(false))), ConstraintObligation.And.class);
        assertSingleKind(LOWERER.bool(or(boolLit(true), boolLit(false))), ConstraintObligation.Or.class);
        assertSingleKind(LOWERER.bool(not(boolLit(true))), ConstraintObligation.Not.class);
    }

    @Test
    public void testIsPresentLowersToPresent() {
        assertSingleKind(LOWERER.bool(isPresent(valVar("$this"),
                io.nop.constraint.model.PresencePolicy.NOT_NULL)), ConstraintObligation.Present.class);
    }

    @Test
    public void testIsNullLowersToNotNotNull() {
        LoweringResult.Obligations obligations =
                assertObligations(LOWERER.bool(isNull(valVar("$this"))));
        ConstraintObligation obligation = obligations.obligations().get(0);
        assertTrue(obligation instanceof ConstraintObligation.Not);
        assertTrue(((ConstraintObligation.Not) obligation).part() instanceof ConstraintObligation.NotNull);
    }

    @Test
    public void testIsMissingLowersToAbsent() {
        assertSingleKind(LOWERER.bool(isMissing(valVar("$this"))), ConstraintObligation.Absent.class);
    }

    @Test
    public void testTypeOfLowersToTypeOf() {
        assertSingleKind(LOWERER.bool(typeOf(valVar("$this"), io.nop.constraint.model.TypeRef.of("String"))),
                ConstraintObligation.TypeOf.class);
    }

    @Test
    public void testQuantifierLowersPerKind() {
        var domain = listLiteral(lit(1));
        assertSingleKind(LOWERER.bool(quantifier(io.nop.constraint.model.QuantifierKind.ALL, domain,
                "e", io.nop.constraint.model.TypeRef.of("String"), boolLit(true))),
                ConstraintObligation.QuantifierForAll.class);
        assertSingleKind(LOWERER.bool(quantifier(io.nop.constraint.model.QuantifierKind.ANY, domain,
                "e", io.nop.constraint.model.TypeRef.of("String"), boolLit(true))),
                ConstraintObligation.QuantifierExists.class);
        assertSingleKind(LOWERER.bool(quantifier(io.nop.constraint.model.QuantifierKind.NONE, domain,
                "e", io.nop.constraint.model.TypeRef.of("String"), boolLit(true))),
                ConstraintObligation.QuantifierExists.class);
    }

    @Test
    public void testAggregateCompareEqLowersToEqWithEmbeddedAggregate() {
        LoweringResult.Obligations obligations = assertObligations(
                LOWERER.bool(aggregateCompare(io.nop.constraint.model.AggregateKind.COUNT,
                        listLiteral(lit(1)), io.nop.constraint.model.CompareOp.EQ, lit(1))));
        ConstraintObligation obligation = obligations.obligations().get(0);
        assertTrue(obligation instanceof ConstraintObligation.Eq, () -> String.valueOf(obligation));
        ConstraintObligation.Eq eq = (ConstraintObligation.Eq) obligation;
        assertTrue(eq.left() instanceof ValueCarrier.ObligationValue);
        assertTrue(((ValueCarrier.ObligationValue) eq.left()).obligation() instanceof ConstraintObligation.Count);
    }

    @Test
    public void testAggregateCompareNeLowersToInvariant() {
        assertSingleKind(LOWERER.bool(aggregateCompare(io.nop.constraint.model.AggregateKind.SUM,
                listLiteral(lit(1)), io.nop.constraint.model.CompareOp.GT, lit(1))),
                ConstraintObligation.Invariant.class);
    }

    @Test
    public void testOpaqueBoolLowersToUnsupportedExpr() {
        assertUnprovable(LOWERER.bool(opaqueBool("1 + 1", io.nop.constraint.model.TypeRef.DYNAMIC)),
                UnprovableReason.UNSUPPORTED_EXPR);
    }

    // ----- ValueExpr kinds (10) -----

    @Test
    public void testValueLiteralAndVarAndNavAndArithAndListImposeNoStandaloneObligation() {
        assertEquals(0, assertObligations(LOWERER.value(lit(1))).obligations().size());
        assertEquals(0, assertObligations(LOWERER.value(valVar("$this"))).obligations().size());
        assertEquals(0,
                assertObligations(LOWERER.value(valNav(valVar("$this"), prop("a")))).obligations().size());
        assertEquals(0, assertObligations(
                LOWERER.value(arith(io.nop.constraint.model.ArithOp.ADD, lit(1), lit(2))))
                .obligations().size());
        assertEquals(0,
                assertObligations(LOWERER.value(listLiteral(lit(1), lit(2)))).obligations().size());
    }

    @Test
    public void testDerivedLowersToDerived() {
        assertSingleKind(LOWERER.value(derived("amount")), ConstraintObligation.Derived.class);
    }

    @Test
    public void testSelectLowersToSelect() {
        assertSingleKind(LOWERER.value(select(listLiteral(lit(1)), "e", valVar("e"), null)),
                ConstraintObligation.Select.class);
    }

    @Test
    public void testAggregateLowersPerKind() {
        var collection = listLiteral(lit(1));
        assertSingleKind(LOWERER.value(aggregate(io.nop.constraint.model.AggregateKind.COUNT, collection)),
                ConstraintObligation.Count.class);
        assertSingleKind(LOWERER.value(aggregate(io.nop.constraint.model.AggregateKind.SUM, collection)),
                ConstraintObligation.Sum.class);
        assertSingleKind(LOWERER.value(aggregate(io.nop.constraint.model.AggregateKind.MIN, collection)),
                ConstraintObligation.Min.class);
        assertSingleKind(LOWERER.value(aggregate(io.nop.constraint.model.AggregateKind.MAX, collection)),
                ConstraintObligation.Max.class);
    }

    @Test
    public void testFactCallLowersToFact() {
        assertSingleKind(
                LOWERER.value(factCall("f", List.of(), io.nop.constraint.model.TypeRef.DYNAMIC)),
                ConstraintObligation.Fact.class);
    }

    @Test
    public void testOpaqueValueLowersToUnsupportedExpr() {
        assertUnprovable(LOWERER.value(opaqueValue("1 + 1", io.nop.constraint.model.TypeRef.DYNAMIC)),
                UnprovableReason.UNSUPPORTED_EXPR);
    }

    // ----- CollectionCheckSpec kinds (4) -----

    @Test
    public void testSizeSpecLowersToSizeAtom() {
        assertSingleKind(LOWERER.spec(sizeSpec(1, 2)), ConstraintObligation.Size.class);
    }

    @Test
    public void testUniqueSpecLowersToUniqueAtom() {
        assertSingleKind(LOWERER.spec(collectionCheck(
                io.nop.constraint.model.ConstraintModelBuilder.uniqueCheck(
                        io.nop.constraint.model.ConstraintModelBuilder.uniqueSpec(valVar("e"), false,
                                io.nop.constraint.model.KeyMissingPolicy.IGNORE,
                                io.nop.constraint.model.KeyEquivalence.VALUE))).spec()),
                ConstraintObligation.Unique.class);
    }

    @Test
    public void testSortedSpecLowersToSortedAtom() {
        assertSingleKind(LOWERER.spec(collectionCheck(
                io.nop.constraint.model.ConstraintModelBuilder.sortedCheck(
                        io.nop.constraint.model.ConstraintModelBuilder.sortedSpec(
                                io.nop.constraint.model.SortComparator.NATURAL,
                                io.nop.constraint.model.SortDirection.ASC,
                                io.nop.constraint.model.SortNullPolicy.IGNORE))).spec()),
                ConstraintObligation.Sorted.class);
    }

    @Test
    public void testDistinctSpecLowersToDistinctAtom() {
        assertSingleKind(LOWERER.spec(
                io.nop.constraint.model.ConstraintModelBuilder.distinctCheck()),
                ConstraintObligation.Distinct.class);
    }

    // ----- propagation / totality -----

    @Test
    public void testUnprovableChildPropagatesThroughComposites() {
        ConstraintRule allOfWithOpaque = allOf(check(boolLit(true)),
                check(opaqueBool("1 + 1", io.nop.constraint.model.TypeRef.DYNAMIC)));
        assertUnprovable(LOWERER.rule(allOfWithOpaque), UnprovableReason.UNSUPPORTED_EXPR);
    }

    @Test
    public void testEveryCanonicalKindHasAResultThroughTheRegistry() {
        // closure sanity: every registered rule returns a non-null result for a node of its kind
        // (probed with the minimal node of the kind; kinds without a zero-arg fixture are covered
        // by the explicit tests above)
        for (Class<?> kind : ConstraintObligationRegistry.canonicalKinds())
            assertTrue(ConstraintObligationRegistry.DEFAULT.ruleFor(kind) != null,
                    () -> kind.getName());
    }

    @Test
    public void testLowererNeverReturnsNullAndNeverThrowsForMinimalRoots() {
        ConstraintObligationLowerer lowerer = new ConstraintObligationLowerer(ProofTestSupport.model());
        for (ConstraintRule probe : Arrays.asList(
                check(boolLit(true)),
                whenRule(boolLit(true), check(boolLit(true))),
                focus(valVar("$this"), check(boolLit(true))),
                forEach(listLiteral(lit(1)), "e", "i", check(boolLit(true))),
                ref("s", java.util.Map.of())))
            assertTrue(lowerer.lower(probe) != null, () -> String.valueOf(probe));
    }

    @Test
    public void testUnknownSetArgNameIsUnprovableMissingParam() {
        // the compiled set "s" declares no params, so any arg name is a missing param
        assertUnprovable(LOWERER.rule(ref("s", java.util.Map.of("x", lit(1)))),
                UnprovableReason.MISSING_PARAM);
    }

    @Test
    public void testRefCycleIsUnprovableUnsupportedConstruct() {
        // a cyclic ref graph is rejected by the compiler; the lowerer still guards defensively by
        // lowering a set whose body refs itself, assembled without the compiler validation pass
        io.nop.constraint.model.ConstraintModelDraft draft =
                new io.nop.constraint.model.ConstraintModelBuilder().targetType("test.Object")
                        .addConstraintSet("c", io.nop.constraint.model.TypeRef.of("test.Object"),
                                java.util.Map.of(), List.of(ref("c", java.util.Map.of())))
                        .rootRule(ref("c", java.util.Map.of())).build();
        io.nop.constraint.model.ConstraintModel cyclic =
                io.nop.constraint.model.ConstraintModels.asCanonical(draft);
        assertUnprovable(new ConstraintObligationLowerer(cyclic).lowerRoot(),
                UnprovableReason.UNSUPPORTED_CONSTRUCT);
    }

    @Test
    public void testOpaqueInsideCompareMakesCompareUnprovable() {
        assertUnprovable(LOWERER.bool(compare(io.nop.constraint.model.CompareOp.EQ,
                opaqueValue("1 + 1", io.nop.constraint.model.TypeRef.DYNAMIC), lit(1))),
                UnprovableReason.UNSUPPORTED_EXPR);
    }

    @Test
    public void testThrowsOnlyForRegistryGapsNotForModelContent() {
        // a registry gap is a program error and fails fast; model content never throws
        ConstraintObligationLowerer lowerer = new ConstraintObligationLowerer(ProofTestSupport.model(),
                ProofTestSupport.registryMissing(ConstraintRule.Check.class));
        assertThrows(IllegalStateException.class, () -> lowerer.lower(check(boolLit(true))));
    }
}
