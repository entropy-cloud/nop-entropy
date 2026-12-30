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
 *
 * <p>Assembly contract (from the printer javadocs): the drained {@code let} prologue
 * belongs BEFORE the expression it serves, and {@code compileSimpleExpr} only accepts
 * a pure expression — statement-level bindings are only legal in xpl template bodies.
 * The runnable (evaluated) round therefore uses the statement-free
 * {@link SqlScalarXplPrinter#drainBindingsInline(String)} path (the one keyBy
 * assembly points consume), while the let-prologue path is pinned textually.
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

    /**
     * Every {@code __eN} referenced by {@code expr} — or chained inside the let
     * codes themselves — must be declared by a {@code let} in the prologue.
     */
    private static void assertAllTempsDeclared(String expr, String lets) {
        Pattern declaredPattern = Pattern.compile("let (__e\\d+) =");
        Pattern refPattern = Pattern.compile("\\b(__e\\d+)\\b");
        java.util.Set<String> declaredNames = new java.util.HashSet<>();
        Matcher dm = declaredPattern.matcher(lets);
        while (dm.find()) {
            declaredNames.add(dm.group(1));
        }
        java.util.Set<String> undeclared = new java.util.LinkedHashSet<>();
        Matcher em = refPattern.matcher(expr);
        while (em.find()) {
            if (!declaredNames.contains(em.group(1))) {
                undeclared.add(em.group(1));
            }
        }
        Matcher cm = refPattern.matcher(lets);
        while (cm.find()) {
            if (!declaredNames.contains(cm.group(1))) {
                undeclared.add(cm.group(1));
            }
        }
        assertTrue(undeclared.isEmpty(),
                "drained round references undeclared temps " + undeclared
                        + "\nexpr: " + expr + "\nlets:\n" + lets);
    }

    @Test
    void printerReuseEmitsConsistentBindingsEachRound() {
        Map<String, Object> rec = new HashMap<>();
        rec.put("flag", Boolean.FALSE);
        rec.put("amount", 1);

        SqlScalarXplPrinter printer = newPrinter();
        SqlExpr ast = EqlExprSupport.parseExpr(EXPR);

        // Round 1: let-prologue assembly, checked textually (prologue order is
        // "after imports, before the return statement" in an xpl template body —
        // not compilable via compileSimpleExpr, which takes a pure expression).
        String expr1 = printer.print(ast);
        String lets1 = printer.drainBindings();
        assertAllTempsDeclared(expr1, lets1);

        // Round 2 on the SAME printer instance (pre-fix: temps were named with
        // the stale counter but emitted with fresh list indices -> undeclared
        // locals in the second round).
        String expr2 = printer.print(ast);
        String lets2 = printer.drainBindings();
        assertAllTempsDeclared(expr2, lets2);

        // Semantic rounds via the statement-free inline path (keyBy assembly):
        // must stay equivalent across reuse and keep 3VL short-circuit semantics.
        String inline1 = printer.drainBindingsInline(printer.print(ast));
        Object r1 = eval(inline1, rec);
        String inline2 = printer.drainBindingsInline(printer.print(ast));
        Object r2 = eval(inline2, rec);

        assertEquals(r1, r2, "printer reuse must produce equivalent bodies");
        assertEquals(Boolean.FALSE, r2, "3VL AND must stay short-circuit false");
    }
}
