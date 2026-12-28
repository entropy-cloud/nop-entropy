/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.nop.constraint.model.ConstraintModelBuilder.aggregate;
import static io.nop.constraint.model.ConstraintModelBuilder.aggregateCompare;
import static io.nop.constraint.model.ConstraintModelBuilder.allOf;
import static io.nop.constraint.model.ConstraintModelBuilder.and;
import static io.nop.constraint.model.ConstraintModelBuilder.anyOf;
import static io.nop.constraint.model.ConstraintModelBuilder.arith;
import static io.nop.constraint.model.ConstraintModelBuilder.boolLit;
import static io.nop.constraint.model.ConstraintModelBuilder.boolNav;
import static io.nop.constraint.model.ConstraintModelBuilder.boolVar;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.collectionCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.derivedProperty;
import static io.nop.constraint.model.ConstraintModelBuilder.distinctCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.exactlyOne;
import static io.nop.constraint.model.ConstraintModelBuilder.factBool;
import static io.nop.constraint.model.ConstraintModelBuilder.factCall;
import static io.nop.constraint.model.ConstraintModelBuilder.factDecl;
import static io.nop.constraint.model.ConstraintModelBuilder.focus;
import static io.nop.constraint.model.ConstraintModelBuilder.forEach;
import static io.nop.constraint.model.ConstraintModelBuilder.guarded;
import static io.nop.constraint.model.ConstraintModelBuilder.isMissing;
import static io.nop.constraint.model.ConstraintModelBuilder.isNull;
import static io.nop.constraint.model.ConstraintModelBuilder.isPresent;
import static io.nop.constraint.model.ConstraintModelBuilder.idx;
import static io.nop.constraint.model.ConstraintModelBuilder.key;
import static io.nop.constraint.model.ConstraintModelBuilder.letRule;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.listLiteral;
import static io.nop.constraint.model.ConstraintModelBuilder.not;
import static io.nop.constraint.model.ConstraintModelBuilder.notRule;
import static io.nop.constraint.model.ConstraintModelBuilder.opaqueBool;
import static io.nop.constraint.model.ConstraintModelBuilder.opaqueValue;
import static io.nop.constraint.model.ConstraintModelBuilder.or;
import static io.nop.constraint.model.ConstraintModelBuilder.pathSubject;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.quantifier;
import static io.nop.constraint.model.ConstraintModelBuilder.ref;
import static io.nop.constraint.model.ConstraintModelBuilder.select;
import static io.nop.constraint.model.ConstraintModelBuilder.sizeSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.sortedCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.sortedSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.subject;
import static io.nop.constraint.model.ConstraintModelBuilder.typeOf;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueCheck;
import static io.nop.constraint.model.ConstraintModelBuilder.uniqueSpec;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static io.nop.constraint.model.ConstraintModelBuilder.whenRule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Programmatic model test: one {@link ConstraintModelBuilder} model that exercises every WI1 type
 * (all rule variants, all BoolExpr/ValueExpr variants, all collection check specs, subjects, fact and
 * derived property declarations), asserting the built {@link ConstraintModelDraft} contains them.
 */
public class TestConstraintModelBuilder {

    private final ValueExpr items = valNav(valVar("$this"), prop("items"));

    @Test
    public void testBuildModelCoveringAllWi1Types() {
        // ---- rule 0: Check(And(Literal, Not(Or(Compare, Var)), And(Quantifier, Nav))) ----
        BoolExpr orExpr = or(compare(CompareOp.EQ, lit(1), lit(1)), boolVar("$enabled"));
        BoolExpr quantifierExpr = quantifier(QuantifierKind.ALL, items, "it", TypeRef.of("OrderItem"),
                compare(CompareOp.GT, valNav(valVar("it"), prop("qty")), lit(0)));
        BoolExpr andExpr = and(boolLit(true), not(orExpr), and(quantifierExpr,
                boolNav(valVar("$this"), prop("flag"))));
        ConstraintRule checkRule = check(andExpr);

        // ---- rule 1: When(IsPresent(Nav Property, NOT_NULL), AnyOf(Check, Not(Check(IsNull)))) ----
        ValueExpr code = valNav(valVar("$this"), prop("code"));
        BoolExpr presence = isPresent(code, PresencePolicy.NOT_NULL);
        ConstraintRule anyOfRule = anyOf(check(boolVar("$flag")),
                notRule(check(isNull(valVar("$this")))));
        ConstraintRule whenRuleNode = whenRule(presence, anyOfRule);

        // ---- rule 2: Cases with two guarded branches and an else rule ----
        ConstraintRule.Cases.GuardedRule branch0 = guarded(isMissing(valVar("$x")), check(boolLit(false)));
        ConstraintRule.Cases.GuardedRule branch1 = guarded(compare(CompareOp.GT, lit(2), lit(1)),
                check(factBool("isBlack", List.of(valVar("$this")))));
        ConstraintRule casesRule = ConstraintModelBuilder.cases(List.of(branch0, branch1),
                check(typeOf(valVar("$this"), TypeRef.of("Order"))));

        // ---- rule 3: Let(aggregate over Select with where) + Check(AggregateCompare(ListLiteral)) ----
        ValueExpr amount = valNav(valVar("item"), prop("amount"));
        ValueExpr sumExpr = aggregate(AggregateKind.SUM, select(items, "item", amount,
                isPresent(amount, PresencePolicy.EXISTS)));
        BoolExpr aggCompare = aggregateCompare(AggregateKind.MAX, listLiteral(lit(1), lit(2)),
                CompareOp.LE, lit(10));
        ConstraintRule letRuleNode = letRule("maxAmt", sumExpr, check(aggCompare));

        // ---- rule 4: ExactlyOne with Derived/FactCall and Key-segment/OpaqueExpr compares ----
        BoolExpr derivedCompare = compare(CompareOp.EQ, derived("totalPrice"),
                factCall("regionOf", List.of(valVar("$this")), TypeRef.of("String")));
        BoolExpr keyCompare = compare(CompareOp.EQ, valNav(valVar("$map"), key(lit("k"))),
                opaqueValue("riskTag()", TypeRef.DYNAMIC));
        ConstraintRule exactlyOneRule = exactlyOne(check(derivedCompare), check(keyCompare));

        // ---- rules 5-7: Ref with args, Focus, ForEach with indexVar ----
        ConstraintRule refRule = ref("orderSet", Map.of("minQty", lit(1)));
        ConstraintRule focusRule = focus(valNav(valVar("$this"), prop("customer")),
                check(isPresent(valVar("$this"), PresencePolicy.NOT_BLANK)));
        BoolExpr forEachCheck = compare(CompareOp.NE,
                arith(ArithOp.ADD, valNav(valVar("item"), prop("a")), lit(0)),
                valNav(items, idx(lit(0))));
        ConstraintRule forEachRule = forEach(items, "item", "i", check(forEachCheck));

        // ---- rules 8-11: all four collection check kinds ----
        ConstraintRule sizeRule = collectionCheck(sizeSpec(1, 10));
        ConstraintRule uniqueRule = collectionCheck(uniqueCheck(uniqueSpec(
                valNav(valVar("item"), prop("sku")), true,
                KeyMissingPolicy.VIOLATION, KeyEquivalence.CASE_INSENSITIVE)));
        ConstraintRule sortedRule = collectionCheck(sortedCheck(sortedSpec(
                SortComparator.NATURAL, SortDirection.ASC, SortNullPolicy.UNPROVABLE)));
        ConstraintRule distinctRule = collectionCheck(distinctCheck());

        ConstraintModelBuilder builder = new ConstraintModelBuilder()
                .targetType("Order")
                .schema("nop/meta/Order.xmeta")
                .source(SourceRef.of("test-models/order.constraints.xml", 12, 3))
                .param("minQty", 1)
                .factDecl(factDecl("isBlack", List.of("Order"), TypeRef.of("Boolean"), false))
                .factDecl(factDecl("asyncScore", List.of("String"), TypeRef.of("Number"), true))
                .derivedProperty(derivedProperty("totalPrice", TypeRef.of("Order"), TypeRef.of("Decimal"),
                        arith(ArithOp.ADD, derived("goodsAmount"), derived("fee")), List.of("goodsAmount"), false))
                .derivedProperty(derivedProperty("riskTag", TypeRef.of("Order"), TypeRef.of("String"),
                        null, List.of(), true))
                .addConstraintSet("orderSet", TypeRef.of("Order"), Map.of("limit", 100),
                        List.of(check(compare(CompareOp.LE, valVar("$limit"), lit(100)))));

        ConstraintRule root = allOf(checkRule, whenRuleNode, casesRule, letRuleNode, exactlyOneRule,
                refRule, focusRule, forEachRule, sizeRule, uniqueRule, sortedRule, distinctRule);
        ConstraintModelDraft draft = builder.rootRule(root).build();

        assertPlanLevel(draft);
        assertRootRules(draft);
        assertSubjectsAndSpecsReachable();
        assertRemainingVariantsReachable();
    }

    private void assertPlanLevel(ConstraintModelDraft draft) {
        assertEquals("Order", draft.getTargetType());
        assertEquals("nop/meta/Order.xmeta", draft.getSchema());
        assertEquals(SourceRef.of("test-models/order.constraints.xml", 12, 3), draft.getSource());
        assertEquals(Map.of("minQty", 1), draft.getParams());

        assertEquals(2, draft.getFactDeclarations().size());
        ConstraintFactDecl asyncFact = draft.getFactDeclarations().get(1);
        assertEquals("asyncScore", asyncFact.name());
        assertEquals(List.of("String"), asyncFact.argTypes());
        assertTrue(asyncFact.async());

        assertEquals(2, draft.getDerivedProperties().size());
        ConstraintDerivedProperty total = draft.getDerivedProperties().get(0);
        assertEquals("totalPrice", total.name());
        assertEquals(ArithOp.ADD, ((ValueExpr.Arith) total.expr()).op());
        assertEquals(List.of("goodsAmount"), total.dependencies());
        assertNull(draft.getDerivedProperties().get(1).expr());
        assertTrue(draft.getDerivedProperties().get(1).opaque());

        assertEquals(1, draft.getConstraintSets().size());
        ConstraintSet set = draft.getConstraintSets().get(0);
        assertEquals("orderSet", set.id());
        assertEquals(TypeRef.of("Order"), set.subjectType());
        assertEquals(Map.of("limit", 100), set.params());
        assertEquals(1, set.rules().size());
        ConstraintRule.Check setCheck = (ConstraintRule.Check) set.rules().get(0);
        assertEquals(CompareOp.LE, ((BoolExpr.Compare) setCheck.expr()).op());
    }

    private void assertRootRules(ConstraintModelDraft draft) {
        ConstraintRule root = draft.getRootRule();
        assertTrue(root instanceof ConstraintRule.AllOf);
        List<ConstraintRule> rules = ((ConstraintRule.AllOf) root).rules();
        assertEquals(12, rules.size());

        // rule 0: Check(And(Literal, Not(Or(Compare, Var)), And(Quantifier, Nav)))
        ConstraintRule.Check checkRule = (ConstraintRule.Check) rules.get(0);
        BoolExpr.And andExpr = (BoolExpr.And) checkRule.expr();
        assertEquals(3, andExpr.terms().size());
        assertTrue(andExpr.terms().get(0) instanceof BoolExpr.Literal);
        BoolExpr.Not notExpr = (BoolExpr.Not) andExpr.terms().get(1);
        BoolExpr.Or orExpr = (BoolExpr.Or) notExpr.operand();
        assertEquals(2, orExpr.terms().size());
        assertEquals(CompareOp.EQ, ((BoolExpr.Compare) orExpr.terms().get(0)).op());
        assertTrue(orExpr.terms().get(1) instanceof BoolExpr.Var);

        BoolExpr.And quantifierAnd = (BoolExpr.And) andExpr.terms().get(2);
        BoolExpr.Quantifier quantifierNode = (BoolExpr.Quantifier) quantifierAnd.terms().get(0);
        ConstraintQuantifier quantifier = quantifierNode.quantifier();
        assertEquals(QuantifierKind.ALL, quantifier.kind());
        assertEquals("it", quantifier.elementVar());
        assertEquals(TypeRef.of("OrderItem"), quantifier.elementType());
        assertTrue(quantifier.body() instanceof BoolExpr.Compare);
        assertTrue(quantifierAnd.terms().get(1) instanceof BoolExpr.Nav);

        // rule 1: When(IsPresent(Nav Property, NOT_NULL), AnyOf(Check(Var), Not(Check(IsNull))))
        ConstraintRule.When when = (ConstraintRule.When) rules.get(1);
        BoolExpr.IsPresent presence = (BoolExpr.IsPresent) when.guard();
        assertEquals(PresencePolicy.NOT_NULL, presence.policy());
        assertEquals("code", ((PathSegment.Property) ((ValueExpr.Nav) presence.target()).segment()).name());
        List<ConstraintRule> anyOfRules = ((ConstraintRule.AnyOf) when.body()).rules();
        assertTrue(anyOfRules.get(0) instanceof ConstraintRule.Check);
        assertTrue(((ConstraintRule.Not) anyOfRules.get(1)).rule() instanceof ConstraintRule.Check);

        // rule 2: Cases with two guarded branches and an else rule (IsMissing/FactBool/TypeOf)
        ConstraintRule.Cases cases = (ConstraintRule.Cases) rules.get(2);
        assertEquals(2, cases.branches().size());
        assertTrue(cases.branches().get(0).guard() instanceof BoolExpr.IsMissing);
        assertTrue(cases.branches().get(1).body() instanceof ConstraintRule.Check);
        assertTrue(((ConstraintRule.Check) cases.branches().get(1).body()).expr() instanceof BoolExpr.FactBool);
        BoolExpr.TypeOf typeOfExpr = (BoolExpr.TypeOf) ((ConstraintRule.Check) cases.elseRule()).expr();
        assertEquals(TypeRef.of("Order"), typeOfExpr.type());

        // rule 3: Let(aggregate over Select with where) + Check(AggregateCompare over ListLiteral)
        ConstraintRule.Let let = (ConstraintRule.Let) rules.get(3);
        assertEquals("maxAmt", let.name());
        ValueExpr.Aggregate aggregate = (ValueExpr.Aggregate) let.value();
        assertEquals(AggregateKind.SUM, aggregate.kind());
        ValueExpr.Select selectExpr = (ValueExpr.Select) aggregate.collection();
        assertEquals("item", selectExpr.elementVar());
        assertNotNull(selectExpr.where());
        assertTrue(selectExpr.value() instanceof ValueExpr.Nav);
        BoolExpr.AggregateCompare aggCompare = (BoolExpr.AggregateCompare) ((ConstraintRule.Check) let.body()).expr();
        assertEquals(AggregateKind.MAX, aggCompare.kind());
        assertTrue(aggCompare.collection() instanceof ValueExpr.ListLiteral);
        assertEquals(2, ((ValueExpr.ListLiteral) aggCompare.collection()).items().size());

        // rule 4: ExactlyOne with Derived/FactCall compare and Key-segment/OpaqueExpr compare
        List<ConstraintRule> exactlyOneRules = ((ConstraintRule.ExactlyOne) rules.get(4)).rules();
        BoolExpr.Compare derivedCompare = (BoolExpr.Compare) ((ConstraintRule.Check) exactlyOneRules.get(0)).expr();
        assertTrue(derivedCompare.left() instanceof ValueExpr.Derived);
        assertTrue(derivedCompare.right() instanceof ValueExpr.FactCall);
        BoolExpr.Compare keyCompare = (BoolExpr.Compare) ((ConstraintRule.Check) exactlyOneRules.get(1)).expr();
        assertTrue(((ValueExpr.Nav) keyCompare.left()).segment() instanceof PathSegment.Key);
        assertTrue(keyCompare.right() instanceof ValueExpr.OpaqueExpr);

        // rule 5: Ref with args
        ConstraintRule.Ref refRule = (ConstraintRule.Ref) rules.get(5);
        assertEquals("orderSet", refRule.setId());
        assertEquals(Map.of("minQty", lit(1)), refRule.args());

        // rule 6: Focus
        ConstraintRule.Focus focusRule = (ConstraintRule.Focus) rules.get(6);
        assertEquals("customer",
                ((PathSegment.Property) ((ValueExpr.Nav) focusRule.target()).segment()).name());

        // rule 7: ForEach with indexVar, body uses Arith and Index path segment
        ConstraintRule.ForEach forEachRule = (ConstraintRule.ForEach) rules.get(7);
        assertEquals("item", forEachRule.elementVar());
        assertEquals("i", forEachRule.indexVar());
        BoolExpr.Compare bodyCompare = (BoolExpr.Compare) ((ConstraintRule.Check) forEachRule.body()).expr();
        assertEquals(CompareOp.NE, bodyCompare.op());
        assertEquals(ArithOp.ADD, ((ValueExpr.Arith) bodyCompare.left()).op());
        assertTrue(((ValueExpr.Nav) bodyCompare.right()).segment() instanceof PathSegment.Index);

        // rules 8-11: all four collection check kinds
        CollectionCheckSpec.Size size = (CollectionCheckSpec.Size) ((ConstraintRule.CollectionCheck) rules.get(8)).spec();
        assertEquals(1, size.minSize());
        assertEquals(10, size.maxSize());
        CollectionCheckSpec.Unique unique = (CollectionCheckSpec.Unique) ((ConstraintRule.CollectionCheck) rules.get(9)).spec();
        assertEquals(KeyMissingPolicy.VIOLATION, unique.spec().keyMissing());
        assertEquals(KeyEquivalence.CASE_INSENSITIVE, unique.spec().equivalence());
        assertTrue(unique.spec().ignoreNull());
        CollectionCheckSpec.Sorted sorted = (CollectionCheckSpec.Sorted) ((ConstraintRule.CollectionCheck) rules.get(10)).spec();
        assertEquals(SortDirection.ASC, sorted.spec().direction());
        assertEquals(SortNullPolicy.UNPROVABLE, sorted.spec().nullPolicy());
        assertEquals(SortComparator.NATURAL, sorted.spec().comparator());
        assertSame(CollectionCheckSpec.Distinct.INSTANCE,
                ((ConstraintRule.CollectionCheck) rules.get(11)).spec());
    }

    private void assertSubjectsAndSpecsReachable() {
        ConstraintSubject rootSubject = subject(ConstraintSubjectRef.ROOT, TypeRef.of("Order"),
                SubjectCardinality.SINGLE);
        assertSame(ConstraintSubjectRef.ROOT, rootSubject.ref());

        ConstraintSubject currentSubject = subject(ConstraintSubjectRef.CURRENT, TypeRef.DYNAMIC,
                SubjectCardinality.COLLECTION);
        assertEquals(TypeRef.DYNAMIC, currentSubject.declaredType());
        assertTrue(TypeRef.DYNAMIC.dynamic());

        ConstraintSubject pathSubject = subject(pathSubject(items), TypeRef.of("OrderItem"),
                SubjectCardinality.SINGLE);
        assertTrue(pathSubject.ref() instanceof ConstraintSubjectRef.Path);
    }

    private void assertRemainingVariantsReachable() {
        // remaining BoolExpr variant not carried by the root model: the boolean OpaqueExpr node
        assertTrue(opaqueBool("legacy()", TypeRef.DYNAMIC) instanceof BoolExpr.OpaqueExpr);
        // Size spec without maxSize is valid
        assertNull(ConstraintModelBuilder.sizeSpec(1, null).maxSize());
    }
}
