/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core.engine;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.CompareOp;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.constraint.core.engine.EngineTestSupport.assertSatisfied;
import static io.nop.constraint.core.engine.EngineTestSupport.assertUnknown;
import static io.nop.constraint.core.engine.EngineTestSupport.assertViolated;
import static io.nop.constraint.core.engine.EngineTestSupport.run;
import static io.nop.constraint.model.ConstraintModelBuilder.aggregate;
import static io.nop.constraint.model.ConstraintModelBuilder.aggregateCompare;
import static io.nop.constraint.model.ConstraintModelBuilder.check;
import static io.nop.constraint.model.ConstraintModelBuilder.compare;
import static io.nop.constraint.model.ConstraintModelBuilder.derived;
import static io.nop.constraint.model.ConstraintModelBuilder.lit;
import static io.nop.constraint.model.ConstraintModelBuilder.prop;
import static io.nop.constraint.model.ConstraintModelBuilder.select;
import static io.nop.constraint.model.ConstraintModelBuilder.valNav;
import static io.nop.constraint.model.ConstraintModelBuilder.valVar;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Select/Aggregate boundaries and derived-property resolution (declared definitions take precedence
 * over the resolver; resolver-only computed attributes remain resolvable).
 */
public class TestSelectAggregateDerived {

    private static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }

    private static io.nop.constraint.model.ValueExpr selectActiveAmounts(String domainProp) {
        // Select(items, $e, $e.amount, where $e.status == 'ACTIVE')
        return select(valNav(valVar("$this"), prop(domainProp)), "$e",
                valNav(valVar("$e"), prop("amount")),
                compare(CompareOp.EQ, valNav(valVar("$e"), prop("status")), lit("ACTIVE")));
    }

    private static io.nop.constraint.model.ConstraintModelDraft modelWithDerived(
            io.nop.constraint.model.ConstraintRule root, String name, io.nop.constraint.model.ValueExpr expr) {
        io.nop.constraint.model.ConstraintModelBuilder builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.derivedProperty(io.nop.constraint.model.ConstraintModelBuilder.derivedProperty(name,
                io.nop.constraint.model.TypeRef.DYNAMIC, io.nop.constraint.model.TypeRef.DYNAMIC, expr,
                List.of(), false));
        builder.rootRule(root);
        return builder.build();
    }

    // ----- Select / Aggregate -----

    @Test
    public void testCountFilteredSelect() {
        Map<String, Object> order = obj("items", Arrays.asList(
                obj("status", "ACTIVE", "amount", 10), obj("status", "INACTIVE", "amount", 5),
                obj("status", "ACTIVE", "amount", 7)));
        io.nop.constraint.model.ValueExpr count = aggregate(AggregateKind.COUNT, selectActiveAmounts("items"));
        assertSatisfied(run(check(compare(CompareOp.EQ, count, lit(2L))), order));
    }

    @Test
    public void testAggregateSumMinMax() {
        Map<String, Object> order = obj("items", Arrays.asList(
                obj("amount", 10), obj("amount", 20), obj("amount", 30)));
        assertSatisfied(run(check(aggregateCompare(AggregateKind.SUM,
                selectActiveAmountsUnfiltered(), CompareOp.EQ, lit(60L))), order));
        assertSatisfied(run(check(aggregateCompare(AggregateKind.MIN,
                selectActiveAmountsUnfiltered(), CompareOp.EQ, lit(10))), order));
        assertSatisfied(run(check(aggregateCompare(AggregateKind.MAX,
                selectActiveAmountsUnfiltered(), CompareOp.EQ, lit(30))), order));
    }

    /** Select(items, $e, $e.amount) without a where clause. */
    private static io.nop.constraint.model.ValueExpr selectActiveAmountsUnfiltered() {
        return select(valNav(valVar("$this"), prop("items")), "$e",
                valNav(valVar("$e"), prop("amount")), null);
    }

    @Test
    public void testAggregateIgnoresNullElements() {
        Map<String, Object> order = obj("items", Arrays.asList(
                obj("amount", 10), obj("amount", null), obj("amount", 5)));
        assertSatisfied(run(check(aggregateCompare(AggregateKind.SUM,
                selectActiveAmountsUnfiltered(), CompareOp.EQ, lit(15L))), order));
    }

    @Test
    public void testAggregateEmptyAndMissingBoundaries() {
        // empty domain: SUM=0, MIN/MAX=Missing -> comparing Missing is UNKNOWN
        Map<String, Object> empty = obj("items", List.of());
        assertSatisfied(run(check(aggregateCompare(AggregateKind.SUM,
                valNav(valVar("$this"), prop("items")), CompareOp.EQ, lit(0L))), empty));
        assertUnknown(run(check(aggregateCompare(AggregateKind.MIN,
                valNav(valVar("$this"), prop("items")), CompareOp.EQ, lit(0L))), empty));
        assertUnknown(run(check(aggregateCompare(AggregateKind.MAX,
                valNav(valVar("$this"), prop("items")), CompareOp.EQ, lit(0L))), empty));
        // Missing/Null domain -> UNKNOWN
        assertUnknown(run(check(aggregateCompare(AggregateKind.SUM,
                valNav(valVar("$this"), prop("items")), CompareOp.EQ, lit(0L))),
                new LinkedHashMap<>()));
        assertUnknown(run(check(aggregateCompare(AggregateKind.SUM,
                valNav(valVar("$this"), prop("items")), CompareOp.EQ, lit(0L))), obj("items", null)));
    }

    @Test
    public void testSelectWhereUnknownIsUnknown() {
        Map<String, Object> order = obj("items", List.of(obj("amount", 1)));
        io.nop.constraint.model.ValueExpr selectWithUnknownWhere = io.nop.constraint.model.ConstraintModelBuilder
                .select(valNav(valVar("$this"), prop("items")), "$e",
                        valNav(valVar("$e"), prop("amount")),
                        io.nop.constraint.model.ConstraintModelBuilder.factBool("u", List.of()));
        io.nop.constraint.model.ValueExpr count = aggregate(AggregateKind.COUNT, selectWithUnknownWhere);
        assertUnknown(runUnknownContext(check(compare(CompareOp.EQ, count, lit(1L))), order));
    }

    private static io.nop.constraint.model.ConstraintResult runUnknownContext(
            io.nop.constraint.model.ConstraintRule rule, Object value) {
        return io.nop.constraint.core.engine.ConstraintEngine.validate(value,
                EngineTestSupport.model(rule), EngineTestSupport.contextWithFacts(EngineTestSupport.errorFacts()));
    }

    // ----- Derived properties -----

    @Test
    public void testDeclaredDerivedPreferredOverResolver() {
        // resolver would return 999 for "total"; the declared definition wins with 42
        Map<String, Object> value = obj("amount", 42);
        io.nop.constraint.core.spi.IPropertyResolver resolver = new io.nop.constraint.core.spi.IPropertyResolver() {
            @Override
            public boolean canResolve(Object target, String name) {
                return "total".equals(name) || "amount".equals(name);
            }

            @Override
            public Object resolve(Object target, String name) {
                if ("amount".equals(name))
                    return ((Map<?, ?>) target).get("amount");
                return 999;
            }
        };
        io.nop.constraint.model.ConstraintRule root = check(compare(CompareOp.EQ, derived("total"), lit(42L)));
        io.nop.constraint.model.ConstraintResult withDeclaration = io.nop.constraint.core.engine.ConstraintEngine
                .validate(value, new io.nop.constraint.core.ConstraintModelCompiler()
                        .compile(modelWithDerived(root, "total", valNav(valVar("$this"), prop("amount")))),
                        io.nop.constraint.core.ConstraintValidationContext.builder()
                                .propertyResolver(resolver).build());
        assertSatisfied(withDeclaration);

        // without a declaration the resolver-only computed attribute is resolvable (resolver
        // answers 999 for "total")
        io.nop.constraint.model.ConstraintRule resolverRoot = check(compare(CompareOp.EQ,
                derived("total"), lit(999)));
        io.nop.constraint.model.ConstraintResult resolverOnly = io.nop.constraint.core.engine.ConstraintEngine
                .validate(value, EngineTestSupport.model(resolverRoot),
                        io.nop.constraint.core.ConstraintValidationContext.builder()
                                .propertyResolver(resolver).build());
        assertSatisfied(resolverOnly);
    }

    @Test
    public void testDerivedCycleAtRuntimeIsUnknown() {
        // build a model whose derived property references itself directly; the runtime cycle guard
        // yields UNKNOWN instead of looping
        io.nop.constraint.model.ConstraintModelBuilder builder = new io.nop.constraint.model.ConstraintModelBuilder();
        builder.targetType("test.Object");
        builder.derivedProperty(io.nop.constraint.model.ConstraintModelBuilder.derivedProperty("x",
                io.nop.constraint.model.TypeRef.DYNAMIC, io.nop.constraint.model.TypeRef.DYNAMIC,
                derived("x"), List.of(), false));
        builder.rootRule(check(compare(CompareOp.EQ, derived("x"), lit(1L))));
        io.nop.constraint.model.ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine
                .validate(obj(), new io.nop.constraint.core.ConstraintModelCompiler().compile(builder.build()),
                        EngineTestSupport.context());
        assertUnknown(result);
    }

    @Test
    public void testDerivedOnCollectionElementContext() {
        // a declared derived property evaluates against the current focus
        Map<String, Object> value = obj("items", List.of(obj("status", "ACTIVE", "amount", 3)));
        io.nop.constraint.model.ValueExpr sum = aggregate(AggregateKind.SUM, selectActiveAmounts("items"));
        io.nop.constraint.model.ConstraintRule root = check(compare(CompareOp.EQ, derived("itemTotal"), lit(3L)));
        io.nop.constraint.model.ConstraintResult result = io.nop.constraint.core.engine.ConstraintEngine
                .validate(value, new io.nop.constraint.core.ConstraintModelCompiler()
                        .compile(modelWithDerived(root, "itemTotal", sum)), EngineTestSupport.context());
        assertSatisfied(result);
    }
}
