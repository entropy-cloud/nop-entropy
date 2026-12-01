package io.nop.stream.sql.compile;

import io.nop.core.lang.xml.XNode;
import io.nop.stream.core.windowing.StreamEmitMode;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AR-4 regression pins (2026-12-01 audit, plan 2597 Phase 3). The adjudicated
 * P0 had three faces: (a) WHERE/HAVING with CAST/CASE/UDF generated the illegal
 * XLang {@code return import ...;} (imports landed inside the return
 * expression); (b) JOIN + WHERE used dummy scopes and rejected every column
 * reference; (c) the 3VL emitters duplicated operand text 2-4x per level —
 * exponential blow-up (15 ANDs ~ 3^14 copies, OOM).
 *
 * <p>Mutation notes: (a) reverting to `"return " + printWhere(...)` turns
 * {@link #whereWithCastCompilesToLegalXpl()} red; (b) reverting joinWhere to
 * the dummy scopes turns {@link #joinWhereResolvesColumnReferences()} red;
 * (c) removing the let-bindings turns {@link #manyAndsStayLinear()} red.
 */
class TestSqlWhereCompilationRegression {

    private static Map<String, String> schema(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    private static final Map<String, String> SRC_SCHEMA =
            schema("ts", "bigint", "item", "string", "amount", "int");
    private static final Map<String, String> JOIN_SCHEMA =
            schema("id", "bigint", "amount", "int");

    /** Compiles the SQL and returns the concatenated <filter> source bodies. */
    private static String compileFilters(String sql) {
        String xpl = StreamSqlCompiler.compile(null, sql, SRC_SCHEMA, "testSink",
                StreamEmitMode.CLOSE);
        XNode root = XNode.parse(xpl);
        StringBuilder sb = new StringBuilder();
        collectFilters(root, sb);
        return sb.toString();
    }

    private static void collectFilters(XNode node, StringBuilder sb) {
        if (node == null) {
            return;
        }
        if ("filter".equals(node.getTagName())) {
            XNode src = node.childByTag("source");
            if (src != null) {
                sb.append(src.contentText()).append('\n');
            }
        }
        for (XNode child : node.getChildren()) {
            collectFilters(child, sb);
        }
    }

    /**
     * Pin (a): the WHERE body must place imports BEFORE the return statement —
     * the generated source must never contain {@code return import}.
     */
    @Test
    void whereWithCastCompilesToLegalXpl() {
        String sql = "SELECT item, amount FROM src WHERE CAST(amount AS BIGINT) > 0";
        String source = assertDoesNotThrow(() -> compileFilters(sql),
                "WHERE with CAST must compile (pre-fix: illegal `return import ...`)");
        assertTrue(!source.isEmpty(), "a filter node must be generated");
        assertFalse(source.contains("return import"),
                "illegal `return import ...` must never be generated");
        int importIdx = source.indexOf("import ");
        int returnIdx = source.indexOf("return ");
        assertTrue(importIdx >= 0 && returnIdx > importIdx,
                "imports must precede the return statement; source:\n" + source);
    }

    /**
     * Pin (b): JOIN + WHERE with qualified column references compiles.
     */
    @Test
    void joinWhereResolvesColumnReferences() {
        String sql = "SELECT l.id FROM src l JOIN src r ON l.id = r.id WHERE l.amount > 0";
        String source = assertDoesNotThrow(() -> compileFilters(sql),
                "JOIN WHERE with column references must compile "
                        + "(pre-fix: `must be qualified` / `unknown join scope qualifier`)");
        assertTrue(source.contains("event.left") || source.contains("amount"),
                "join WHERE references must resolve to a side; source:\n" + source);
    }

    /**
     * Pin (c): generated size stays LINEAR in the conjunct count — 16 ANDs
     * produce a bounded source (pre-fix: ~3^15 expansions, OOM).
     */
    @Test
    void manyAndsStayLinear() {
        StringBuilder sb = new StringBuilder("SELECT item FROM src WHERE c1 > 0");
        for (int i = 2; i <= 16; i++) {
            sb.append(" AND amount > ").append(i);
        }
        String source = assertDoesNotThrow(() -> compileFilters(sb.toString()),
                "16-conjunct WHERE must compile without OOM");
        assertTrue(source.length() < 64_000,
                "generated source must stay linear in conjunct count, got " + source.length()
                        + " chars (pre-fix: ~3^15 expansion)");
        assertTrue(source.contains("let __e"), "operands must be let-bound once (AR-4c)");
    }
}
