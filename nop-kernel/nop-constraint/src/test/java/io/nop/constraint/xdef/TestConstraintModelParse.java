/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xdef;

import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.constraint.model.dsl.ConstraintRuleDsl;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI0 xdef skeleton parse tests. The chain under test is the wiring chain:
 * CoreInitialization -> RegisterModelDiscovery (constraint.register-model.xml)
 * -> ResourceComponentManager xdsl-loader -> ConstraintDslModel.
 * Field-level DSL semantics are roadmap WI2.
 */
public class TestConstraintModelParse extends BaseTestCase {

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    public void testParseMinimalConstraintModel() {
        Object model = ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/demo.constraint.xml");
        assertTrue(model instanceof ConstraintDslModel,
                () -> "loader must produce ConstraintDslModel but got " + (model == null ? "null" : model.getClass()));

        ConstraintDslModel constraintModel = (ConstraintDslModel) model;
        assertEquals("app.Order", constraintModel.getTargetType());
        assertEquals("/app/order.xmeta", constraintModel.getSchema());
        assertEquals("submit", constraintModel.getPhase());
    }

    @Test
    public void testParseConceptSampleTypedChildren() {
        ConstraintDslModel model = (ConstraintDslModel) ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/demo.constraint.xml");

        assertEquals(1, model.getParams().size());
        assertEquals("maxItems", model.getParams().get(0).getName());
        assertEquals(Boolean.TRUE, model.getParams().get(0).isRequired());

        assertEquals(1, model.getFacts().size());
        assertEquals("customerTier", model.getFacts().get(0).getName());
        assertEquals(List.of("string"), model.getFacts().get(0).getArgTypes());
        assertEquals("string", model.getFacts().get(0).getResultType());
        assertTrue(model.getFacts().get(0).isAsync());

        assertEquals(2, model.getDerivedProperties().size());
        assertEquals("itemTotal", model.getDerivedProperties().get(0).getName());
        assertEquals("decimal", model.getDerivedProperties().get(0).getResultType());
        assertEquals(List.of("activeItemTotal"), model.getDerivedProperties().get(0).getDependencies());
        assertEquals("sum", model.getDerivedProperties().get(0).getAggregate().getAggFunc());
        assertNotNull(model.getDerivedProperties().get(1).getExpr());
        assertEquals("amount", model.getDerivedProperties().get(1).getExpr().getBody());

        assertEquals(2, model.getFragments().size());
        assertEquals("OrderItem", model.getFragments().get(0).getId());
        assertEquals("app.OrderItem", model.getFragments().get(0).getSubjectType());
        assertEquals("minQty", model.getFragments().get(0).getParams().get(0).getName());

        assertEquals(1, model.getRules().size());
        ConstraintRuleDsl root = model.getRules().get(0);
        assertEquals(ConstraintRuleDsl.TYPE_CONSTRAINT, root.getType());
        assertEquals("orderValid", root.getId());
        assertEquals("app.order.invalid", root.getCode());
        assertEquals("maxItems > 0", root.getWhen().getBody());
        List<ConstraintRuleDsl> body = root.getAllOf();
        assertEquals(6, body.size());
        assertEquals(ConstraintRuleDsl.TYPE_CHECK, body.get(0).getType());
        assertEquals(ConstraintRuleDsl.TYPE_COLLECTION_CHECK, body.get(1).getType());
        assertEquals(ConstraintRuleDsl.TYPE_FOR_EACH, body.get(3).getType());
        assertEquals("items", body.get(3).getCollection());
        assertEquals("item", body.get(3).getVar());
        assertEquals(1, body.get(3).getRef().getArgs().size());
        assertEquals("minQty", body.get(3).getRef().getArgs().get(0).getName());
        assertEquals("1", body.get(3).getRef().getArgs().get(0).getBody());
        assertEquals("OrderItem", body.get(3).getRef().getSet());
        assertEquals(ConstraintRuleDsl.TYPE_FOCUS, body.get(4).getType());
        assertEquals("shippingAddress", body.get(4).getTarget());
        assertEquals("ShippingAddress", body.get(4).getRef().getSet());
        assertEquals(ConstraintRuleDsl.TYPE_COLLECTION_CHECK, body.get(2).getType());
        assertEquals("unique", body.get(2).getKind());
        assertEquals("sku", body.get(2).getKey());
        assertNotNull(body.get(2).getFilter());
        assertEquals(ConstraintRuleDsl.TYPE_CHECK, body.get(5).getType());
        assertEquals("maxItems > 0", body.get(5).getWhen().getBody());
        assertEquals("items.size() <= maxItems", body.get(5).getExpr().getBody());
    }

    @Test
    public void testMissingMandatoryAttrIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-missing-mandatory.constraint.xml"));
    }

    @Test
    public void testDuplicateFragmentIdIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-duplicate-fragment-id.constraint.xml"));
    }

    @Test
    public void testWhenAttrShorthandIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-when-attr.constraint.xml"));
    }

    @Test
    public void testExprAttrShorthandIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-expr-attr.constraint.xml"));
    }

    @Test
    public void testTwoWhenChildrenIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-two-when.constraint.xml"));
    }

    /**
     * The xdef layer cannot structurally express "exactly one of expr/filter" for two different
     * tags, so a check with both predicate children parses (xlang last-wins is not relied on: both
     * fields stay populated on the DTO) and is rejected by the compiler with
     * CONSTRAINT_CHECK_PREDICATE_COUNT (see TestConstraintModelCompilerNegative).
     */
    @Test
    public void testCheckWithTwoPredicatesParsesForCompilerRejection() throws Exception {
        Object model = ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-check-two-predicates.constraint.xml");
        assertTrue(model instanceof ConstraintDslModel);
        ConstraintRuleDsl rule = ((ConstraintDslModel) model).getRules().get(0);
        assertNotNull(rule.getCheck());
        assertNotNull(rule.getCheck().getExpr());
        assertNotNull(rule.getCheck().getFilter());
    }

    @Test
    public void testWrongRootIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/wrong-root.constraint.xml"));
    }

    @Test
    public void testConstraintXdefFilesAreRegistered() {
        // The xdef model cache must contain the registered constraint xdefs after initialization.
        for (String path : new String[]{
                "/nop/schema/constraint/constraint-model.xdef",
                "/nop/schema/constraint/constraint-set.xdef",
                "/nop/schema/constraint/constraint-rule.xdef",
                "/nop/schema/constraint/constraint-expr.xdef",
                "/nop/schema/constraint/constraint-select.xdef",
                "/nop/schema/constraint/constraint-aggregate.xdef",
                "/nop/schema/constraint/constraint-definitions.xdef",
                "/nop/schema/constraint/constraint-param.xdef",
                "/nop/schema/constraint/constraint-fact.xdef",
                "/nop/schema/constraint/constraint-derived.xdef"}) {
            Object xdef = ResourceComponentManager.instance().loadComponentModel(path);
            assertNotNull(xdef, () -> "xdef must be loadable: " + path);
        }
    }

    @Test
    public void testXdefNameBindingsMatchDesign() {
        // ai-dev/design/nop-constraint/03-dsl-and-xdef.md section 2 name table.
        assertEquals("ConstraintDslModel", xdefAttr("constraint-model.xdef", "xdef:name"));
        assertEquals("ConstraintSetDsl", xdefAttr("constraint-set.xdef", "xdef:name"));
        assertEquals("ConstraintRuleDsl", xdefAttr("constraint-rule.xdef", "xdef:name"));
        assertEquals("ConstraintExprDsl", xdefAttr("constraint-expr.xdef", "xdef:name"));
        assertEquals("ConstraintSelectDsl", xdefAttr("constraint-select.xdef", "xdef:name"));
        assertEquals("ConstraintAggregateDsl", xdefAttr("constraint-aggregate.xdef", "xdef:name"));
        assertEquals("ConstraintDefinitionsDsl", xdefAttr("constraint-definitions.xdef", "xdef:name"));
        assertEquals("ConstraintParamDsl", xdefAttr("constraint-param.xdef", "xdef:name"));
        assertEquals("ConstraintFactDsl", xdefAttr("constraint-fact.xdef", "xdef:name"));
        assertEquals("ConstraintDerivedPropertyDsl", xdefAttr("constraint-derived.xdef", "xdef:name"));
    }

    private String xdefAttr(String fileName, String attr) {
        String text = requireText("/nop/schema/constraint/" + fileName);
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile(attr + "=\"([^\"]+)\"").matcher(text);
        assertTrue(matcher.find(), () -> attr + " missing in " + fileName);
        return matcher.group(1);
    }

    private String requireText(String path) {
        io.nop.core.resource.IResource resource =
                io.nop.core.resource.VirtualFileSystem.instance().getResource(path);
        assertNotNull(resource, () -> "resource missing: " + path);
        return io.nop.core.resource.ResourceHelper.readText(resource);
    }
}
