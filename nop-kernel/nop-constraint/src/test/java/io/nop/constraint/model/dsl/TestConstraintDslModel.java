/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.model.dsl;

import io.nop.core.lang.xml.XNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Skeleton-level tests for the ConstraintDslModel authoring DTO (roadmap WI0).
 * Field-level DSL behavior is roadmap WI2.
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
    public void testToNodeWrapsChildNodes() {
        ConstraintDslModel model = new ConstraintDslModel();
        XNode param = XNode.make("param");
        param.setAttr("name", "maxItems");
        model.setParams(List.of(param));

        XNode node = model.toNode();
        XNode paramsWrapper = node.childByTag("params");
        assertNotNull(paramsWrapper, "params must be wrapped in a <params> container");
        assertEquals("maxItems", paramsWrapper.getChildren().get(0).attrText("name"));

        // No empty wrapper nodes are emitted for absent sections.
        assertTrue(node.childByTag("facts") == null);
    }

    @Test
    public void testRoundTripPreservesContent() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        XNode rule = XNode.make("constraint");
        rule.setAttr("id", "orderValid");
        model.setRules(List.of(rule));

        XNode node = model.toNode();
        ConstraintDslModel parsed = new ConstraintDslModel();
        parsed.setTargetType(node.attrText("targetType"));
        parsed.setRules(List.of(node.childByTag("rules").getChildren().get(0)));

        XNode reparsed = parsed.toNode();
        assertEquals(node.childByTag("rules").getChildren().get(0).attrText("id"),
                reparsed.childByTag("rules").getChildren().get(0).attrText("id"));
        assertEquals("app.Order", reparsed.attrText("targetType"));
    }

    @Test
    public void testCloneInstanceIsIndependent() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.setTargetType("app.Order");
        ConstraintDslModel copy = model.cloneInstance();
        assertEquals("app.Order", copy.getTargetType());

        copy.setTargetType("app.Customer");
        assertEquals("app.Order", model.getTargetType());
    }

    @Test
    public void testFreezeRejectsMutation() {
        ConstraintDslModel model = new ConstraintDslModel();
        model.freeze(true);
        assertThrows(Exception.class, () -> model.setTargetType("app.Order"));
    }
}
