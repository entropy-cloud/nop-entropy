/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * WI1: typed default values are rendered through the dialect literal methods, while the
 * legacy raw-SQL string keeps its v1 semantics (validated, passed through unchanged).
 */
class TestDdlSyntaxDefaultValue {

    private static IDialect dialect;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
        dialect = DialectManager.instance().getDialect("h2");
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @Test
    void testTypedLiteralsUseDialectMethods() {
        assertEquals(dialect.getStringLiteral("abc"),
            DdlSyntax.renderDefaultValue(null, "abc", null, null, null, null, dialect, "t", "c"));
        assertEquals(dialect.getValueLiteral(42),
            DdlSyntax.renderDefaultValue(null, null, 42, null, null, null, dialect, "t", "c"));
        assertEquals(dialect.getBooleanValueLiteral(true),
            DdlSyntax.renderDefaultValue(null, null, null, true, null, null, dialect, "t", "c"));
        assertEquals(dialect.getDateLiteral(LocalDate.of(2020, 1, 2)),
            DdlSyntax.renderDefaultValue(null, null, null, null, LocalDate.of(2020, 1, 2), null, dialect, "t", "c"));
        assertEquals(dialect.getDateTimeLiteral(LocalDateTime.of(2020, 1, 2, 3, 4, 5)),
            DdlSyntax.renderDefaultValue(null, null, null, null, null,
                LocalDateTime.of(2020, 1, 2, 3, 4, 5), dialect, "t", "c"));
        assertNull(DdlSyntax.renderDefaultValue(null, null, null, null, null, null, dialect, "t", "c"));
    }

    @Test
    void testLegacyRawSqlIsValidatedAndPassedThrough() {
        assertEquals("'x'",
            DdlSyntax.renderDefaultValue("'x'", null, null, null, null, null, dialect, "t", "c"));

        NopException e = assertThrows(NopException.class,
            () -> DdlSyntax.renderDefaultValue("1; drop table t", null, null, null, null, null, dialect, "t", "c"));
        assertEquals(ERR_DB_MIGRATION_INVALID_DEFAULT_VALUE.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testColumnAndAlterColumnDelegateToTheSameRenderer() {
        ColumnDefinition column = new ColumnDefinition();
        column.setName("c");
        column.setDefaultNumeric(5);
        assertEquals(dialect.getValueLiteral(5), DdlSyntax.renderDefaultValue(column, dialect, "t"));

        AlterColumnChange alter = new AlterColumnChange();
        alter.setId("a1");
        alter.setTableName("t");
        alter.setColumnName("c");
        alter.setNewDefaultString("x");
        assertEquals(dialect.getStringLiteral("x"), DdlSyntax.renderNewDefaultValue(alter, dialect));
    }
}
