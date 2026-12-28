/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Field-level tests for the typed ConstraintDslModel authoring DTO (roadmap WI2):
 * toNode round-trip, freeze and clone behavior.
 */
public class TestConstraintDslModel {

    @Test
    public void testToNodeProducesConstraintModelRoot() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        model.setSchema("/app/order.xmeta");
        model.setPhase("submit");

        XNode node = model.toNode();
        assertNotNull(node);
        assertEquals("constraintModel", node.getTagName());
        assertEquals("app.Order", node.attrText("targetType"));
        assertEquals("/app/order.xmeta", node.attrText("schema"));
        assertEquals("submit", node.attrText("phase"));
    }

    @Test
    public void testToNodeWrapsTypedChildren() {
        ConstraintDslModel model = new ConstraintDslModel();
        ConstraintParamDsl param = new ConstraintParamDsl();
        param.setName("maxItems");
        param.setType("int");
        param.setRequired(true);
        model.setParams(List.of(param));

        XNode node = model.toNode();
        XNode paramsWrapper = node.childByTag("params");
        assertNotNull(paramsWrapper, "params must be wrapped in a <params> container");
        assertEquals("maxItems", paramsWrapper.getChildren().get(0).attrText("name"));

        // No empty wrapper nodes are emitted for absent sections.
        assertFalse(node.hasChild("facts"));
    }

    @Test
    public void testRuleToNodeRoundTrip() {
        ConstraintRuleDsl rule = new ConstraintRuleDsl();
        rule.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        rule.setId("orderValid");
        rule.setCode("app.order.invalid");
        ConstraintExprDsl guard = new ConstraintExprDsl();
        guard.setBody("maxItems > 0");
        rule.setWhen(guard);

        ConstraintRuleDsl check = new ConstraintRuleDsl();
        check.setType(ConstraintRuleDsl.TYPE_CHECK);
        check.setId("itemsPresent");
        ConstraintExprDsl predicate = new ConstraintExprDsl();
        predicate.setBody("items != null");
        check.setExpr(predicate);
        rule.setAllOf(List.of(check));

        XNode node = rule.toNode();
        assertEquals("constraint", node.getTagName());
        assertEquals("orderValid", node.attrText("id"));
        XNode allOfWrapper = node.childByTag("allOf");
        assertNotNull(allOfWrapper);
        XNode checkNode = allOfWrapper.childByTag("check");
        assertNotNull(checkNode);
        assertEquals("items != null", checkNode.childByTag("expr").contentText());
        assertEquals("maxItems > 0", node.childByTag("when").contentText());

        ConstraintRuleDsl reparsed = new ConstraintRuleDsl();
        reparsed.setType(node.getTagName());
        reparsed.setId(node.attrText("id"));
        reparsed.setCode(node.attrText("code"));
        ConstraintExprDsl reparsedGuard = new ConstraintExprDsl();
        reparsedGuard.setBody(node.childByTag("when").contentText());
        reparsed.setWhen(reparsedGuard);

        XNode reparsedNode = reparsed.toNode();
        assertEquals(node.getTagName(), reparsedNode.getTagName());
        assertEquals(node.attrText("id"), reparsedNode.attrText("id"));
        assertEquals(node.childByTag("when").contentText(), reparsedNode.childByTag("when").contentText());
    }

    @Test
    public void testSetToNodeRoundTrip() {
        ConstraintSetDsl set = new ConstraintSetDsl();
        set.setId("OrderItem");
        set.setSubjectType("app.OrderItem");
        ConstraintParamDsl param = new ConstraintParamDsl();
        param.setName("minQty");
        param.setType("int");
        set.setParams(List.of(param));
        ConstraintRuleDsl rule = new ConstraintRuleDsl();
        rule.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        rule.setId("skuRequired");
        set.setRules(List.of(rule));

        XNode node = set.toNode();
        assertEquals("constraintSet", node.getTagName());
        assertEquals("app.OrderItem", node.attrText("subjectType"));
        assertEquals("minQty", node.childByTag("params").childByTag("param").attrText("name"));
        assertEquals("skuRequired", node.childByTag("rules").childByTag("constraint").attrText("id"));

        ConstraintSetDsl copy = set.cloneInstance();
        copy.getRules().get(0).setId("renamed");
        assertEquals("skuRequired", set.getRules().get(0).getId());
    }

    @Test
    public void testCloneInstanceIsDeep() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintRuleDsl rule = new ConstraintRuleDsl();
        rule.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        rule.setId("orderValid");
        model.setRules(List.of(rule));

        ConstraintDslModel copy = model.cloneInstance();
        assertEquals("app.Order", copy.getTargetType());
        copy.getRules().get(0).setId("renamed");
        assertEquals("orderValid", model.getRules().get(0).getId());

        copy.setTargetType("app.Customer");
        assertEquals("app.Order", model.getTargetType());
    }

    @Test
    public void testFreezeRejectsMutationAndCascades() {
        ConstraintDslModel model = new ConstraintDslModel();
        ConstraintRuleDsl rule = new ConstraintRuleDsl();
        rule.setType(ConstraintRuleDsl.TYPE_CONSTRAINT);
        rule.setId("orderValid");
        model.setRules(List.of(rule));
        model.freeze(true);

        assertThrows(Exception.class, () -> model.setTargetType("app.Order"));
        assertThrows(Exception.class, () -> rule.setId("renamed"));
    }

    @Test
    public void testKnownRuleTypes() {
        List<String> types = ConstraintRuleDsl.knownTypes();
        assertEquals(14, types.size());
        assertTrue(types.contains(ConstraintRuleDsl.TYPE_COLLECTION_CHECK));
    }
}
