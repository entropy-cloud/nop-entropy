package io.nop.stream.sql.compile;

import io.nop.orm.eql.ast.SqlExpr;
import io.nop.stream.sql.parse.EqlExprSupport;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 regression pin (nop-stream-core-part3-04): {@link SqlScalarXplPrinter} used to
 * name bound temps with a private counter but emit {@code let} declarations with the
 * list index, so reusing one printer for a second print + drain round produced XPL
 * that referenced undeclared {@code __eN} locals. The printer now stores (name, code)
 * pairs so every drain round is self-consistent.
 */
public class TestSqlScalarXplPrinterReuse {

    private static final String EXPR = "flag = true and amount / 0 > 1";

    private static SqlScalarXplPrinter newPrinter() {
        return new SqlScalarXplPrinter(col -> "event['" + col.getName() + "']", agg -> null);
    }

    private static Object eval(String body, Map<String, Object> record) {
        io.nop.xlang.api.XLangCompileTool tool = io.nop.xlang.api.XLang.newCompileTool()
                .allowUnregisteredScopeVar(true);
        io.nop.core.lang.eval.IEvalAction action = tool.compileSimpleExpr(null, body);
        return action.invoke(io.nop.core.lang.eval.EvalExprProvider.newEvalScope()
                .newChildScope(java.util.Collections.singletonMap("event", record)));
    }

    /** Every referenced __eN in a drained body must be declared by a let. */
    private static void assertAllTempsDeclared(String body) {
        Pattern declared = Pattern.compile("let (__e\\d+) =");
        Pattern referenced = Pattern.compile("\\b(__e\\d+)\\b");
        java.util.Set<String> declaredNames = new java.util.HashSet<>();
        Matcher dm = declared.matcher(body);
        while (dm.find()) {
            declaredNames.add(dm.group(1));
        }
        Matcher rm = referenced.matcher(body);
        java.util.Set<String> undeclared = new java.util.LinkedHashSet<>();
        while (rm.find()) {
            if (!declaredNames.contains(rm.group(1))) {
                undeclared.add(rm.group(1));
            }
        }
        assertTrue(undeclared.isEmpty(),
                "drained body references undeclared temps " + undeclared + " in: " + body);
    }

    @Test
    void printerReuseEmitsConsistentBindingsEachRound() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.FALSE);
        rec.put("amount", 1);

        SqlScalarXplPrinter printer = newPrinter();

        SqlExpr ast = EqlExprSupport.parseExpr(EXPR);

        String body1 = printer.print(ast) + printer.drainBindings();
        assertAllTempsDeclared(body1);
        Object r1 = eval(body1, rec);

        // Second round on the SAME printer instance (pre-fix: temps were named with
        // the stale counter but emitted with fresh list indices -> undeclared locals).
        String body2 = printer.print(ast) + printer.drainBindings();
        assertAllTempsDeclared(body2);
        Object r2 = eval(body2, rec);

        assertEquals(r1, r2, "printer reuse must produce equivalent bodies");
        assertEquals(Boolean.FALSE, r2, "3VL AND must stay short-circuit false");
    }
}
