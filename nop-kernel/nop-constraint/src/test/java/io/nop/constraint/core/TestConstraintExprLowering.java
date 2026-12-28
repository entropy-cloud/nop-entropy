/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.PathSegment;
import io.nop.constraint.model.TypeRef;
import io.nop.constraint.model.ValueExpr;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the conservative expr lower decision table (roadmap WI2): which xpl-fn source forms lower to
 * canonical BoolExpr/ValueExpr nodes and which fall back to runtime-only OpaqueExpr.
 */
public class TestConstraintExprLowering {

    private final ConstraintExprLowerer.Scope scope = new ConstraintExprLowerer.Scope(
            new HashSet<>(Arrays.asList("maxItems", "item", "itemTotal", "$this", "$root")),
            TypeRef.of("app.Order"));

    private static ValueExpr navThis(String prop) {
        return ConstraintModelBuilder.valNav(ConstraintModelBuilder.valVar("$this"),
                ConstraintModelBuilder.prop(prop));
    }

    // ----- lowered set -----

    @Test
    public void testLowerBooleanLiterals() {
        BoolExpr lowered = ConstraintExprLowerer.lowerBool("true", scope);
        assertNotNull(lowered);
        assertTrue(lowered instanceof BoolExpr.Literal);
        assertEquals(Boolean.TRUE, ((BoolExpr.Literal) lowered).value());
    }

    @Test
    public void testLowerComparisons() {
        BoolExpr lowered = ConstraintExprLowerer.lowerBool("sku == 'A'", scope);
        assertTrue(lowered instanceof BoolExpr.Compare);
        assertEquals(CompareOp.EQ, ((BoolExpr.Compare) lowered).op());
    }

    @Test
    public void testLowerNullComparisonToIsNull() {
        BoolExpr lowered = ConstraintExprLowerer.lowerBool("sku != null", scope);
        assertTrue(lowered instanceof BoolExpr.Not);
        assertTrue(((BoolExpr.Not) lowered).operand() instanceof BoolExpr.IsNull);
    }

    @Test
    public void testLowerBooleanAndOrNot() {
        BoolExpr lowered = ConstraintExprLowerer.lowerBool("!a && b || c", scope);
        assertTrue(lowered instanceof BoolExpr.Or);
        BoolExpr.Or or = (BoolExpr.Or) lowered;
        assertTrue(or.terms().get(0) instanceof BoolExpr.And);
        assertTrue(((BoolExpr.And) or.terms().get(0)).terms().get(0) instanceof BoolExpr.Not);
    }

    @Test
    public void testLowerParenthesizedBooleanGroup() {
        BoolExpr lowered = ConstraintExprLowerer.lowerBool("(a || b) && c", scope);
        assertTrue(lowered instanceof BoolExpr.And);
    }

    @Test
    public void testLowerDotNavigationValue() {
        ValueExpr lowered = ConstraintExprLowerer.lowerValue("item.sku", scope);
        // 'item' is a bound scope name -> Var, then nav segment
        assertTrue(lowered instanceof ValueExpr.Nav);
        assertEquals("Property[sku]", String.valueOf(((ValueExpr.Nav) lowered).segment()));
        assertTrue(((ValueExpr.Nav) lowered).target() instanceof ValueExpr.Var);
    }

    @Test
    public void testLowerFocusRelativeNavigation() {
        ValueExpr lowered = ConstraintExprLowerer.lowerValue("shippingAddress.city", scope);
        assertTrue(lowered instanceof ValueExpr.Nav);
        assertTrue(((ValueExpr.Nav) lowered).target() instanceof ValueExpr.Nav);
    }

    @Test
    public void testLowerNumberAndStringLiterals() {
        ValueExpr number = ConstraintExprLowerer.lowerValue("42", scope);
        assertTrue(number instanceof ValueExpr.Literal);
        assertEquals(42L, ((ValueExpr.Literal) number).value());
        ValueExpr text = ConstraintExprLowerer.lowerValue("'A'", scope);
        assertEquals("A", ((ValueExpr.Literal) text).value());
    }

    @Test
    public void testLowerParamIdentifierToVar() {
        ValueExpr lowered = ConstraintExprLowerer.lowerValue("maxItems", scope);
        assertTrue(lowered instanceof ValueExpr.Var);
        assertEquals("maxItems", ((ValueExpr.Var) lowered).name());
    }

    // ----- opaque set -----

    @Test
    public void testMethodCallIsOpaque() {
        assertNull(ConstraintExprLowerer.lowerBool("items.size() <= maxItems", scope));
        assertNull(ConstraintExprLowerer.lowerValue("sku.trim()", scope));
    }

    @Test
    public void testArithmeticIsOpaque() {
        assertNull(ConstraintExprLowerer.lowerValue("a + b", scope));
        assertNull(ConstraintExprLowerer.lowerValue("a * 2", scope));
    }

    @Test
    public void testTernaryAndUnparseableTextIsOpaque() {
        assertNull(ConstraintExprLowerer.lowerValue("a ? b : c", scope));
        assertNull(ConstraintExprLowerer.lowerValue("!!!", scope));
        assertNull(ConstraintExprLowerer.lowerBool("", scope));
        assertNull(ConstraintExprLowerer.lowerBool(null, scope));
    }

    @Test
    public void testNullLiteralInValuePositionIsOpaque() {
        assertNull(ConstraintExprLowerer.lowerValue("null", scope));
    }

    @Test
    public void testScalarTypeHelper() {
        assertTrue(ConstraintExprLowerer.isScalarType(TypeRef.of("string")));
        assertTrue(ConstraintExprLowerer.isScalarType(TypeRef.of("int")));
        assertTrue(ConstraintExprLowerer.isScalarType(TypeRef.DYNAMIC) == false);
    }

    @Test
    public void testTrailingGarbageIsOpaque() {
        assertNull(ConstraintExprLowerer.lowerBool("a == 1 junk", scope));
    }

    @Test
    public void testPathSegmentPropertyApi() {
        PathSegment segment = ConstraintModelBuilder.prop("sku");
        assertEquals("Property[sku]", String.valueOf(segment));
    }
}
