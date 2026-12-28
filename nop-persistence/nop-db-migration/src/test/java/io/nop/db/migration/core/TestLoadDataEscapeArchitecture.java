/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.render.InsertDataHandler;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v3 WI1 F13: loadData has no second quote/escape path. String SQL literals are produced
 * only by the shared InsertDataHandler.escapeValue, which delegates to the dialect's
 * String literal implementation (quote doubling and backslash escaping where required).
 */
class TestLoadDataEscapeArchitecture extends AbstractMigrationTestCase {

    @Test
    void testLoadDataSourceHasNoSecondQuoteOrEscapePath() throws Exception {
        String csv = source("core/LoadDataCsvSupport.java");
        String executor = source("executor/MigrationStatementExecutor.java");
        String insertHandler = source("render/InsertDataHandler.java");

        assertTrue(csv.contains("InsertDataHandler.escapeValue"),
                "loadData values must go through the one shared escapeValue path");
        assertFalse(csv.contains("StringHelper.escapeSql"), "loadData must not call a second SQL escaper");
        assertFalse(csv.contains("getStringLiteral"), "loadData must not build its own dialect literal");
        assertFalse(csv.contains("replace(\"'\", \"''\")"), "loadData must not double quotes locally");
        assertFalse(csv.contains("replace('\\'', \"''\")"), "loadData must not double quotes locally");

        String buildInsert = methodBody(executor, "private SQL buildInsert(");
        String buildDelete = methodBody(executor, "private SQL buildDelete(");
        for (String sqlBuilder : new String[]{buildInsert, buildDelete}) {
            assertFalse(sqlBuilder.contains("replace(\"'\", \"''\")"),
                    "the loadData SQL builders must take literals already escaped by escapeValue");
            assertFalse(sqlBuilder.contains("getStringLiteral"));
            assertFalse(sqlBuilder.contains("escapeSql"));
        }

        assertTrue(insertHandler.contains("dialect.getStringLiteral(value)"),
                "the shared escapeValue must delegate strings to the dialect literal implementation");
        assertFalse(insertHandler.contains("value.replace(\"'\", \"''\")"),
                "escapeValue must not retain a manual quote-only branch");
    }

    @Test
    void testBackslashEscapingDialectGetsDialectLiteralForSecuritySentinel() {
        IDialect mysql = DialectManager.instance().getDialect("mysql");
        String sentinel = "O'Brien; \\ slash\n'); DROP TABLE ld_sentinel; -- 你好";
        String literal = InsertDataHandler.escapeValue(sentinel, null, null, null, mysql);

        assertEquals(mysql.getStringLiteral(sentinel), literal);
        assertNotEquals("'" + sentinel.replace("'", "''") + "'", literal,
                "MySQL backslash semantics require the dialect escaper, not quote doubling alone");
        assertTrue(literal.contains("''"), "MySQL quote must be doubled: " + literal);
        assertTrue(literal.contains("\\\\"), "MySQL backslash must be doubled: " + literal);
    }

    private static String source(String relative) throws Exception {
        Path path = Path.of("src/main/java/io/nop/db/migration").resolve(relative);
        assertTrue(Files.isRegularFile(path), "source is missing: " + path);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method not found: " + signature);
        int braces = 0;
        int i = source.indexOf('{', start);
        for (int p = i; p < source.length(); p++) {
            char ch = source.charAt(p);
            if (ch == '{') {
                braces++;
            } else if (ch == '}') {
                braces--;
                if (braces == 0) {
                    return source.substring(i, p + 1);
                }
            }
        }
        throw new AssertionError("unbalanced method body: " + signature);
    }
}
