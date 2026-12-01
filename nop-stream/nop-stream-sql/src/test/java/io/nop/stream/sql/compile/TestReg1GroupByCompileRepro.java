package io.nop.stream.sql.compile;

import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.windowing.StreamEmitMode;
import io.nop.xlang.api.XLang;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import org.opentest4j.AssertionFailedError;

/**
 * Independent re-verification of audit finding [REG-1]
 * (ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/00-fix-of-fix-regression.md):
 * the AR-4(c) let-binding rework was applied to WHERE/HAVING/JOIN/projection
 * assembly points but NOT to the GROUP BY key assembly point
 * (StreamSqlCompiler.java, GroupedAggregate keyXplExprs). A computed GROUP BY
 * key therefore prints to a bare expression that references `__eN` temps whose
 * `let` statements are never drained; IrStreamLauncher.compileKeySelector
 * compiles that text via XLang compileSimpleExpr and must fail.
 */
class TestReg1GroupByCompileRepro {

    private static final Map<String, String> ORDERS_SCHEMA = schema(
            "ts", "bigint", "item", "string", "amount", "int");

    private static Map<String, String> schema(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String compileSql(String sql) {
        return StreamSqlCompiler.compile(null, sql, ORDERS_SCHEMA, "testSink",
                StreamEmitMode.CLOSE);
    }

    private static String keyByExpr(String xpl) {
        XNode root = XNode.parse(xpl);
        XNode keyBy = findKeyBy(root);
        if (keyBy == null) {
            fail("no keyBy node generated; xpl:\n" + xpl);
        }
        return keyBy.attrText("keyExpr");
    }

    private static XNode findKeyBy(XNode node) {
        if ("keyBy".equals(node.getTagName())) {
            return node;
        }
        if (node.getChildren() == null) {
            return null;
        }
        for (XNode child : node.getChildren()) {
            XNode found = findKeyBy(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Reproduces IrStreamLauncher.compileKeySelector's compilation step. */
    private static void compileAsLauncherDoes(String keyExpr) {
        IEvalAction action = XLang.newCompileTool().allowUnregisteredScopeVar(true)
                .compileSimpleExpr(null, keyExpr);
        if (action == null) {
            fail("compileSimpleExpr returned null for: " + keyExpr);
        }
    }

    /**
     * Plain-column GROUP BY key must keep compiling (control: the defect is
     * scoped to computed keys).
     */
    @Test
    void plainColumnGroupByKeyCompiles() {
        String xpl = compileSql("SELECT item, sum(amount) AS total "
                + "FROM TUMBLE(orders.ts, INTERVAL 5 SECOND) GROUP BY item");
        String keyExpr = keyByExpr(xpl);
        assertDoesNotThrow(() -> compileAsLauncherDoes(keyExpr),
                "plain column key must compile; keyExpr: " + keyExpr);
    }

    /**
     * REG-1: computed GROUP BY key (`amount % 10`) — the generated keyExpr must
     * not reference undrained `__eN` temps, and must survive the exact
     * compileSimpleExpr path IrStreamLauncher uses at runtime.
     */
    @Test
    void computedGroupByKeyCompiles() {
        String xpl = compileSql("SELECT sum(amount) AS total "
                + "FROM TUMBLE(orders.ts, INTERVAL 5 SECOND) GROUP BY amount % 10");
        String keyExpr = keyByExpr(xpl);
        if (keyExpr.contains("__e") && !xpl.contains("let __e")) {
            // REG-1 evidence path: attempt the runtime-equivalent compilation
            // (IrStreamLauncher.java:268-269) to prove the undrained-temp text
            // is not compilable.
            try {
                IEvalAction action = XLang.newCompileTool()
                        .allowUnregisteredScopeVar(true)
                        .compileSimpleExpr(null, keyExpr);
                // EvalActionKeySelector.getKey evaluates in a child scope with only
                // `event` bound — undefined __e temps must surface here.
                Object key = action.invoke(io.nop.core.lang.eval.EvalExprProvider
                        .newEvalScope().newChildScope(
                                java.util.Collections.singletonMap("event",
                                        java.util.Collections.singletonMap("amount", 42))));
                fail("computed GROUP BY key keyExpr references __e temps without let "
                        + "bindings; keyExpr: " + keyExpr + "; evaluated key = " + key);
            } catch (AssertionFailedError e) {
                throw e;
            } catch (Exception e) {
                fail("computed GROUP BY key keyExpr references __e temps without "
                        + "drained let bindings; keyExpr: " + keyExpr
                        + "; failure: " + e);
            }
            fail("keyExpr references __e temps without let bindings; keyExpr: "
                    + keyExpr);
        }
        compileAsLauncherDoes(keyExpr);
    }
}
