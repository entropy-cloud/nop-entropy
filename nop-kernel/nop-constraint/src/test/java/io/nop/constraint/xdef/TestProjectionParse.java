/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.xdef;

import io.nop.constraint.model.dsl.ProjectionDslModel;
import io.nop.constraint.model.dsl.ProjectionFieldDsl;
import io.nop.constraint.projection.ProjectionCompileError;
import io.nop.constraint.projection.ProjectionCompileException;
import io.nop.constraint.projection.ProjectionField;
import io.nop.constraint.projection.ProjectionModel;
import io.nop.constraint.projection.ProjectionModelCompiler;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.component.ResourceComponentManager;
import io.nop.core.unittest.BaseTestCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI9 projection xdef parse tests. The chain under test is the wiring chain:
 * CoreInitialization -> RegisterModelDiscovery (projection.register-model.xml)
 * -> ResourceComponentManager xdsl-loader -> ProjectionDslModel -> ProjectionModelCompiler
 * -> ProjectionModel.
 */
public class TestProjectionParse extends BaseTestCase {

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    public void testParseLegalProjectionModel() {
        Object model = ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/demo.projection.xml");
        assertTrue(model instanceof ProjectionDslModel,
                () -> "loader must produce ProjectionDslModel but got "
                        + (model == null ? "null" : model.getClass()));

        ProjectionDslModel projection = (ProjectionDslModel) model;
        assertEquals("app.Order", projection.getSourceType());
        assertEquals("app.OrderSummary", projection.getTargetType());

        assertEquals(1, projection.getParams().size());
        assertEquals("discountRate", projection.getParams().get(0).getName());
        assertEquals("decimal", projection.getParams().get(0).getType());

        assertEquals(2, projection.getFields().size());
        ProjectionFieldDsl customerName = projection.getFields().get(0);
        assertEquals("customerName", customerName.getName());
        assertEquals("customer.name", customerName.getExpr());
        ProjectionFieldDsl itemCount = projection.getFields().get(1);
        assertEquals("itemCount", itemCount.getName());
        assertEquals("items.size() * 1", itemCount.getExpr());
        assertEquals("wi9-test", itemCount.getSource());
    }

    @Test
    public void testCompileToCanonicalModel() {
        ProjectionDslModel dsl = (ProjectionDslModel) ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/demo.projection.xml");
        ProjectionModel model = new ProjectionModelCompiler().compile(dsl);
        assertEquals("app.Order", model.sourceType());
        assertEquals("app.OrderSummary", model.targetType());
        assertEquals(2, model.fields().size());

        ProjectionField customerName = model.fields().get(0);
        assertEquals("customerName", customerName.name());
        assertTrue(customerName.isPure(), "navigation field must classify as pure");
        assertTrue(customerName.exprValue().isPresent());

        // 'items.size()' is outside the conservative subset: legal authoring input, non-pure field
        ProjectionField itemCount = model.fields().get(1);
        assertFalse(itemCount.isPure(), "function-call form must classify as non-pure");
        assertTrue(itemCount.exprValue().isEmpty());
    }

    @Test
    public void testToNodeRoundTrip() {
        ProjectionDslModel dsl = (ProjectionDslModel) ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/demo.projection.xml");
        var node = dsl.toNode();
        assertEquals("projectionModel", node.getTagName());
        assertEquals("app.Order", node.getAttr("sourceType"));
        assertEquals("app.OrderSummary", node.getAttr("targetType"));

        var params = node.childByTag("params");
        assertNotNull(params);
        assertEquals(1, params.getChildren().size());
        assertEquals("param", params.getChildren().get(0).getTagName());
        assertEquals("discountRate", params.getChildren().get(0).getAttr("name"));

        var fields = node.childByTag("fields");
        assertNotNull(fields);
        assertEquals(2, fields.getChildren().size());
        assertEquals("field", fields.getChildren().get(0).getTagName());
        assertEquals("customerName", fields.getChildren().get(0).getAttr("name"));
        assertEquals("customer.name", fields.getChildren().get(0).getAttr("expr"));
        assertEquals("items.size() * 1", fields.getChildren().get(1).getAttr("expr"));
        assertEquals("wi9-test", fields.getChildren().get(1).getAttr("source"));
    }

    @Test
    public void testWrongRootIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/wrong-root.projection.xml"));
    }

    @Test
    public void testMissingExprIsRejected() {
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-missing-expr.projection.xml"));
    }

    @Test
    public void testDuplicateFieldNameIsRejectedByCompiler() {
        // the xdef layer already rejects duplicates at load time (check-unique)
        assertThrows(Exception.class, () -> ResourceComponentManager.instance()
                .loadComponentModel("/nop/constraint/test/neg-duplicate-field.projection.xml"));

        // the compiler-level check catches duplicates from programmatic authoring as well
        ProjectionDslModel dsl = new ProjectionDslModel();
        dsl.setSourceType("app.Order");
        dsl.setTargetType("app.OrderSummary");
        for (String expr : new String[]{"price * qty", "price + qty"}) {
            ProjectionFieldDsl field = new ProjectionFieldDsl();
            field.setName("total");
            field.setExpr(expr);
            dsl.getFields().add(field);
        }
        ProjectionCompileException exception = assertThrows(ProjectionCompileException.class,
                () -> new ProjectionModelCompiler().compile(dsl));
        assertEquals(ProjectionCompileError.FIELD_DUPLICATE, exception.getError().getCode());
    }

    @Test
    public void testProjectionXdefIsRegistered() {
        Object xdef = ResourceComponentManager.instance()
                .loadComponentModel("/nop/schema/projection/projection-model.xdef");
        assertNotNull(xdef, "projection-model.xdef must be loadable after initialization");
    }
}
