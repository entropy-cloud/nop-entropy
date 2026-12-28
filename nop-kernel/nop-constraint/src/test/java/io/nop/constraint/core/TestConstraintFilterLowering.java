/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.constraint.core;

import io.nop.api.core.beans.TreeBean;
import io.nop.constraint.model.BoolExpr;
import io.nop.constraint.model.CompareOp;
import io.nop.constraint.model.ConstraintModelBuilder;
import io.nop.constraint.model.PresencePolicy;
import io.nop.constraint.model.SourceRef;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the structured filter-bean → canonical BoolExpr lowering (roadmap WI2): supported ops,
 * lowering shapes, the expr escape hatch and the loud rejection of unknown ops.
 */
public class TestConstraintFilterLowering {

    private final ConstraintFilterLowerer.SourceCtx ctx = new ConstraintFilterLowerer.SourceCtx() {
        @Override
        public SourceRef source() {
            return SourceRef.NONE;
        }

        @Override
        public String path() {
            return "test";
        }
    };

    private TreeBean filter(String type, Object... attrs) {
        TreeBean bean = new TreeBean(type);
        for (int i = 0; i + 1 < attrs.length; i += 2) {
            bean.attr(String.valueOf(attrs[i]), attrs[i + 1]);
        }
        return bean;
    }

    @Test
    public void testNullFilterLowersToNull() {
        assertEquals(null, ConstraintFilterLowerer.toBoolExpr(null, ctx));
    }

    @Test
    public void testLowerCompareOps() {
        for (String op : Arrays.asList("eq", "ne", "gt", "ge", "lt", "le")) {
            BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(filter(op, "name", "status", "value", "A"), ctx);
            assertTrue(lowered instanceof BoolExpr.Compare, op);
            assertEquals(CompareOp.valueOf(op.toUpperCase()),
                    ((BoolExpr.Compare) lowered).op());
        }
    }

    @Test
    public void testLowerNameResolvesRelativeToFocus() {
        BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(filter("eq", "name", "status", "value", "ACTIVE"), ctx);
        BoolExpr.Compare compare = (BoolExpr.Compare) lowered;
        assertEquals("Property[status]", String.valueOf(((io.nop.constraint.model.ValueExpr.Nav) compare.left()).segment()));
        assertEquals("ACTIVE", ((io.nop.constraint.model.ValueExpr.Literal) compare.right()).value());
    }

    @Test
    public void testLowerValueNameToVar() {
        BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(
                filter("eq", "name", "status", "valueName", "expected"), ctx);
        assertTrue(((BoolExpr.Compare) lowered).right() instanceof io.nop.constraint.model.ValueExpr.Var);
    }

    @Test
    public void testLowerAndOrNot() {
        TreeBean and = filter("and");
        TreeBean or = filter("or");
        TreeBean not = filter("not");
        not.setChildren(List.of(filter("notNull", "name", "c")));
        or.setChildren(List.of(filter("isNull", "name", "b"), not));
        and.setChildren(List.of(filter("eq", "name", "a", "value", "1"), or));
        BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(and, ctx);
        assertTrue(lowered instanceof BoolExpr.And);
    }

    @Test
    public void testLowerBetween() {
        BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(
                filter("between", "name", "age", "min", "1", "max", "9"), ctx);
        assertTrue(lowered instanceof BoolExpr.And);
        List<BoolExpr> terms = ((BoolExpr.And) lowered).terms();
        assertEquals(CompareOp.GE, ((BoolExpr.Compare) terms.get(0)).op());
        assertEquals(CompareOp.LE, ((BoolExpr.Compare) terms.get(1)).op());
    }

    @Test
    public void testLowerInAndNotIn() {
        BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(
                filter("in", "name", "status", "value", "A"), ctx);
        assertTrue(lowered instanceof BoolExpr.Or);
        BoolExpr notIn = ConstraintFilterLowerer.toBoolExpr(
                filter("notIn", "name", "status", "value", "A"), ctx);
        assertTrue(notIn instanceof BoolExpr.Not);
    }

    @Test
    public void testLowerPresenceOps() {
        assertTrue(ConstraintFilterLowerer.toBoolExpr(filter("isNull", "name", "a"), ctx)
                instanceof BoolExpr.IsNull);
        assertTrue(ConstraintFilterLowerer.toBoolExpr(filter("notNull", "name", "a"), ctx)
                instanceof BoolExpr.Not);
        BoolExpr notEmpty = ConstraintFilterLowerer.toBoolExpr(filter("notEmpty", "name", "a"), ctx);
        assertTrue(notEmpty instanceof BoolExpr.IsPresent);
        assertEquals(PresencePolicy.NOT_EMPTY, ((BoolExpr.IsPresent) notEmpty).policy());
        BoolExpr notBlank = ConstraintFilterLowerer.toBoolExpr(filter("notBlank", "name", "a"), ctx);
        assertEquals(PresencePolicy.NOT_BLANK, ((BoolExpr.IsPresent) notBlank).policy());
        assertTrue(ConstraintFilterLowerer.toBoolExpr(filter("isTrue", "name", "a"), ctx)
                instanceof BoolExpr.Compare);
    }

    @Test
    public void testExprEscapeHatchLowersToOpaque() {
        BoolExpr lowered = ConstraintFilterLowerer.toBoolExpr(filter("expr", "value", "sku.trim() != ''"), ctx);
        assertTrue(lowered instanceof BoolExpr.OpaqueExpr);
        assertEquals("sku.trim() != ''", ((BoolExpr.OpaqueExpr) lowered).source());
    }

    @Test
    public void testUnknownOpIsRejectedLoudly() {
        ConstraintCompileException ex = assertThrows(ConstraintCompileException.class,
                () -> ConstraintFilterLowerer.toBoolExpr(filter("sql", "name", "a"), ctx));
        assertEquals(ConstraintCompileError.FILTER_ILLEGAL, ex.getError().getCode());
    }

    @Test
    public void testCompareOpWithoutValueIsRejected() {
        ConstraintCompileException ex = assertThrows(ConstraintCompileException.class,
                () -> ConstraintFilterLowerer.toBoolExpr(filter("eq", "name", "a"), ctx));
        assertEquals(ConstraintCompileError.FILTER_ILLEGAL, ex.getError().getCode());
    }

    @Test
    public void testSupportedOpsDocumentation() {
        assertEquals(21, ConstraintFilterLowerer.supportedOps().size());
        assertTrue(ConstraintModelBuilder.lit("x") instanceof io.nop.constraint.model.ValueExpr.Literal);
    }
}
