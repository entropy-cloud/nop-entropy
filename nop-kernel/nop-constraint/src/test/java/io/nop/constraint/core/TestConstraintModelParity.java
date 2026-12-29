/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.AggregateKind;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CollectionCheckSpec;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintDerivedProperty;
import io.nop.constraint.model.ConstraintModel;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.ConstraintModelDraft;
import io.nop.constraint.model.ConstraintRule;
import io.nop.constraint.model.ConstraintSet;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Builder/XML parity (roadmap WI2): the same model built via the xdsl-loader XML path and via the
 * programmatic {@link ConstraintModelBuilder} draft path must produce field-equal canonical
 * {@link ConstraintModel} plans through the same compiler validation pass.
 */
public class TestConstraintModelParity extends BaseTestCase {

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    public void testXmlAndDraftProduceFieldEqualPlans() {
        ConstraintModel fromXml = new ConstraintModelCompiler()
                .compile((ConstraintDslModel) ResourceComponentManager.instance()
                        .loadComponentModel("/nop/constraint/test/parity.constraint.xml"));
        ConstraintModel fromDraft = new ConstraintModelCompiler().compile(buildDraft());

        assertEquals(fromXml.targetType(), fromDraft.targetType());
        assertEquals(fromXml.schema(), fromDraft.schema());
        assertEquals(fromXml.params(), fromDraft.params());
        assertEquals(fromXml.factDeclarations(), fromDraft.factDeclarations());
        assertEquals(fromXml.derivedProperties(), fromDraft.derivedProperties());
        assertEquals(fromXml.constraintSets(), fromDraft.constraintSets());
        assertEquals(fromXml.rootRule(), fromDraft.rootRule());
    }

    @Test
    public void testXmlPathIsCompilerInputWired() {
        // wiring check: the XML loader result is accepted directly by the compiler
        ConstraintDslModel model = (ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/parity.constraint.xml");
        ConstraintModel canonical = new ConstraintModelCompiler().compile(model);
        assertNotNull(canonical.rootRule());
        assertTrue(canonical.source().sourcePath().endsWith("parity.constraint.xml"));
    }

    private ConstraintModelDraft buildDraft() {
        ConstraintModelBuilder builder = new ConstraintModelBuilder();
        builder.targetType("app.Order");
        builder.schema("/app/order.xmeta");
        builder.param("maxItems", null);
        builder.factDecl(ConstraintModelBuilder.factDecl("customerTier", List.of("string"),
                TypeRef.of("string"), false));

        builder.derivedProperty(derivedItemTotal());
        builder.derivedProperty(derivedDep1());

        Map<String, Object> setParams = new LinkedHashMap<>();
        setParams.put("minQty", null);
        // Authored metadata (roadmap WI13): mirrors the parity XML's check-level
        // code/message/severity plus the inherited constraint id.
        ConstraintRule setRule = ConstraintModelBuilder.whenRule(
                notNullNav("sku"),
                ConstraintModelBuilder.check(ConstraintModelBuilder.compare(CompareOp.NE,
                        navThis("sku"), ConstraintModelBuilder.lit("")),
                        "skuRequired", "app.order.item.sku.nonEmpty",
                        "app.order.item.sku.nonEmpty", io.nop.constraint.model.ConstraintSeverity.WARN));
        builder.addConstraintSet("OrderItem", TypeRef.of("app.OrderItem"), setParams, List.of(setRule));

        ConstraintRule rootRule = ConstraintModelBuilder.whenRule(
                ConstraintModelBuilder.compare(CompareOp.GT,
                        ConstraintModelBuilder.valVar("maxItems"), ConstraintModelBuilder.lit(0L)),
                ConstraintModelBuilder.allOf(Arrays.asList(
                        // inherits the enclosing constraint id per the WI13 rule-level inheritance
                        ConstraintModelBuilder.check(notNullNav("items"), "orderValid", null, null,
                                null),
                        ConstraintModelBuilder.collectionCheck(
                                ConstraintModelBuilder.sizeSpec(1, null)),
                        ConstraintModelBuilder.forEach(navThis("items"), "item", null,
                                ConstraintModelBuilder.ref("OrderItem",
                                        Map.of("minQty", ConstraintModelBuilder.lit(1L)))),
                        ConstraintModelBuilder.focus(navThis("shippingAddress"),
                                ConstraintModelBuilder.ref("OrderItem", Map.of("minQty", ConstraintModelBuilder.lit(1L)))))));
        builder.rootRule(rootRule);
        return builder.build();
    }

    private ConstraintDerivedProperty derivedItemTotal() {
        // sum(amount) filtered by status == 'ACTIVE' -> Aggregate(SUM, Select(...))
        ValueExpr select = ConstraintModelBuilder.select(navThis("amount"), "$aggItem",
                ConstraintModelBuilder.valVar("$aggItem"),
                ConstraintModelBuilder.compare(CompareOp.EQ, navThis("status"),
                        ConstraintModelBuilder.lit("ACTIVE")));
        return ConstraintModelBuilder.derivedProperty("itemTotal", TypeRef.of("app.Order"),
                TypeRef.of("decimal"), ConstraintModelBuilder.aggregate(AggregateKind.SUM, select),
                List.of("dep1"), false);
    }

    private ConstraintDerivedProperty derivedDep1() {
        return ConstraintModelBuilder.derivedProperty("dep1", TypeRef.of("app.Order"),
                TypeRef.of("decimal"), navThis("amount"), List.of(), false);
    }

    private static ValueExpr navThis(String prop) {
        return ConstraintModelBuilder.valNav(ConstraintModelBuilder.valVar("$this"),
                ConstraintModelBuilder.prop(prop));
    }

    private static BoolExpr notNullNav(String prop) {
        return ConstraintModelBuilder.not(ConstraintModelBuilder.isNull(navThis(prop)));
    }
}
