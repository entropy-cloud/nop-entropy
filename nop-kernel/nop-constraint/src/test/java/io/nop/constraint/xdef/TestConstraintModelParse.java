/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xdef;

import io.nop.constraint.model.dsl.ConstraintDslModel;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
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
