/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.stream.sql.compile;

import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.orm.eql.ast.SqlExpr;
import io.nop.stream.sql.eval.StreamRecordEvaluator;
import io.nop.stream.sql.eval.StreamSqlExprCompiler;
import io.nop.stream.sql.parse.EqlExprSupport;
import io.nop.xlang.api.XLang;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-5 regression pin (plan 2026-12-02 Phase 4): the two SQL predicate
 * execution channels must agree on AND/OR short-circuit semantics — the eval
 * channel ({@code StreamSqlExprCompiler.compileAnd/compileOr}) short-circuits;
 * the XPL compilation channel ({@code SqlScalarXplPrinter.printAnd/printOr})
 * previously bound both operands to eager `let` statements, evaluating a right
 * operand SQL semantics skip.
 *
 * <p>The pin drives the SAME predicate through both channels. The right
 * operand {@code 1 % 0 > 0} throws ArithmeticException when evaluated (long
 * remainder by zero — a divergence signal the double-division face does not
 * provide): with {@code flag = false} BOTH channels must return FALSE without
 * touching it. Mutation note: reverting the conditional right-operand binding
 * in {@code printAnd/printOr} to an unconditional {@code bind(print(right))}
 * turns the XPL-channel pins red (unexpected ArithmeticException).
 */
class TestAr5DualChannelShortCircuit {

    private static final String PREDICATE = "flag = true and 1 % 0 > 0";
    private static final String PREDICATE_OR = "flag = true or 1 % 0 > 0";

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_IOC - 1);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    // ---------------- eval channel ----------------

    private static Object evalChannel(String expr, Map<String, Object> record) {
        StreamRecordEvaluator compiled = StreamSqlExprCompiler.compileScalar(
                EqlExprSupport.parseExpr(expr));
        return compiled.eval(record);
    }

    @Test
    void evalChannelShortCircuitsAnd() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.FALSE);
        assertEquals(Boolean.FALSE, evalChannel(PREDICATE, rec),
                "eval channel: FALSE left operand must skip the throwing right operand");
    }

    @Test
    void evalChannelShortCircuitsOr() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.TRUE);
        assertEquals(Boolean.TRUE, evalChannel(PREDICATE_OR, rec),
                "eval channel: TRUE left operand must skip the throwing right operand");
    }

    @Test
    void evalChannelEvaluatesRightWhenNotShortCircuited() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.TRUE);
        assertThrows(ArithmeticException.class, () -> evalChannel(PREDICATE, rec),
                "precondition: the right operand throws when actually evaluated");
    }

    // ---------------- XPL compilation channel ----------------

    /**
     * Prints the predicate via {@link SqlScalarXplPrinter} (the production
     * ColumnResolver shape: column → {@code event['col']}) and evaluates the
     * generated xpl text against the same record shape.
     */
    private static Object xplChannel(String expr, Map<String, Object> record) {
        SqlExpr ast = EqlExprSupport.parseExpr(expr);
        SqlScalarXplPrinter printer = new SqlScalarXplPrinter(
                col -> "event['" + col.getName() + "']", agg -> null);
        String body = printer.drainBindingsInline(printer.print(ast));
        io.nop.xlang.api.XLangCompileTool tool = XLang.newCompileTool()
                .allowUnregisteredScopeVar(true);
        io.nop.core.lang.eval.IEvalAction action = tool.compileSimpleExpr(null, body);
        return action.invoke(io.nop.core.lang.eval.EvalExprProvider.newEvalScope()
                .newChildScope(java.util.Collections.singletonMap("event", record)));
    }

    @Test
    void xplChannelShortCircuitsAnd() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.FALSE);
        assertEquals(Boolean.FALSE, xplChannel(PREDICATE, rec),
                "AR-5: XPL channel must short-circuit AND like the eval channel "
                        + "(pre-fix: eager let binding threw ArithmeticException)");
    }

    @Test
    void xplChannelShortCircuitsOr() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.TRUE);
        assertEquals(Boolean.TRUE, xplChannel(PREDICATE_OR, rec),
                "AR-5: XPL channel must short-circuit OR like the eval channel");
    }

    @Test
    void xplChannelEvaluatesRightWhenNotShortCircuited() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.TRUE);
        Exception e = assertThrows(Exception.class, () -> xplChannel(PREDICATE, rec));
        assertTrue(e.getMessage() == null || e.getMessage().contains("/") || e instanceof ArithmeticException,
                "precondition: right operand still throws when not short-circuited, got: " + e);
    }

    @Test
    void xplChannelThreeValuedNullSemanticsMatchEvalChannel() {
        // null-comparison left operand: `flag = true` → null on BOTH channels;
        // the two channels must agree on the full 3VL matrix for a
        // non-throwing right operand.
        String expr = "flag = true and amount > 0";
        for (Object flag : new Object[]{Boolean.TRUE, Boolean.FALSE, null}) {
            for (Object amount : new Object[]{1L, 0L, null}) {
                Map<String, Object> rec = new HashMap<>();
                rec.put("flag", flag);
                rec.put("amount", amount);
                Object evalResult = evalChannel(expr, rec);
                Object xplResult = xplChannel(expr, rec);
                if (evalResult == null) {
                    assertTrue(xplResult == null || Boolean.FALSE.equals(xplResult)
                                    || Boolean.TRUE.equals(xplResult),
                            "xpl must return a 3VL value");
                }
                assertEquals(normalize(evalResult), normalize(xplResult),
                        "3VL mismatch at flag=" + flag + ", amount=" + amount
                                + " (eval=" + evalResult + ", xpl=" + xplResult + ")");
            }
        }
    }

    private static Object normalize(Object v) {
        return v == null ? "null" : String.valueOf(v);
    }
}
