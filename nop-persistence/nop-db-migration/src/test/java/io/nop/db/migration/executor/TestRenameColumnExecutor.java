package io.nop.db.migration.executor;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.DaoErrors;
import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.render.DefaultChangeContracts;
import io.nop.db.migration.render.RenameColumnHandler;
import io.nop.db.migration.model.RenameColumnChange;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dialect golden tests for RenameColumnExecutor: the six allowlisted dialects
 * all produce {@code ALTER TABLE t RENAME COLUMN old TO new} (simple
 * identifiers pass through escapeSQLName unchanged); mysql5.7 / mssql /
 * unknown dialects fail closed with a structured error; rollback is the
 * reverse rename.
 */
public class TestRenameColumnExecutor {

    private static final List<String> ALLOWED = List.of(
        "mysql", "mariadb", "postgresql", "oracle", "h2", "duckdb");
    private static final List<String> REJECTED = List.of("mysql5.7", "mssql");

    @BeforeAll
    public static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    public static void destroy() {
        CoreInitialization.destroy();
    }

    private RenameColumnChange change() {
        RenameColumnChange change = new RenameColumnChange();
        change.setId("rc-1");
        change.setTableName("tbl");
        change.setColumnName("old_col");
        change.setNewColumnName("new_col");
        return change;
    }

    @Test
    void testHandlerIdentity() {
        RenameColumnHandler handler = new RenameColumnHandler();
        assertEquals("renameColumn", handler.getChangeType());
        assertEquals(RenameColumnChange.class, handler.getChangeModelClass());
        assertEquals(ChangeTypes.RENAME_COLUMN, handler.getDeclarations().getInverseChangeType(),
                "the inverse contract is the change model, not a SQL string");
    }

    @Test
    void testAllowlistedDialectsGoldenSql() {
        RenameColumnExecutor executor = new RenameColumnExecutor();
        for (String name : ALLOWED) {
            IDialect dialect = DialectManager.instance().getDialect(name);
            // WI15 Phase 3: identifiers go through dialect.normalize* (xlib single
            // dialect fact), so the golden is case-insensitive on identifier names
            String sql = executor.buildRenameColumnSql(change(), dialect);
            assertTrue(sql.toLowerCase(Locale.ROOT)
                            .replace("  ", " ").trim()
                            .equals("alter table tbl rename column old_col to new_col"),
                "unexpected SQL for dialect " + name + ": " + sql);
        }
    }

    @Test
    void testEscapedIdentifiers() {
        RenameColumnExecutor executor = new RenameColumnExecutor();
        IDialect dialect = DialectManager.instance().getDialect("h2");
        RenameColumnChange change = change();
        // reserved keyword must go through dialect.escapeSQLName
        change.setColumnName("order");
        String sql = executor.buildRenameColumnSql(change, dialect);
        assertTrue(sql.toLowerCase(Locale.ROOT).startsWith("alter table "), sql);
        assertTrue(sql.contains("rename column"), sql);
        assertTrue(sql.toLowerCase(Locale.ROOT)
                        .contains(dialect.escapeSQLName("order").toLowerCase(Locale.ROOT)), sql);
    }

    @Test
    void testMysql57FailsClosed() {
        assertUnsupported("mysql5.7");
    }

    @Test
    void testMssqlFailsClosed() {
        assertUnsupported("mssql");
    }

    @Test
    void testUnknownDialectFailsClosed() {
        assertThrows(NopException.class,
            () -> new RenameColumnExecutor().buildRenameColumnSql(change(), null));
    }

    private void assertUnsupported(String dialectName) {
        IDialect dialect = DialectManager.instance().getDialect(dialectName);
        NopException ex = assertThrows(NopException.class,
            () -> new RenameColumnExecutor().buildRenameColumnSql(change(), dialect),
            "dialect " + dialectName + " must fail closed");
        // WI16 plan 2678 D4(a): the name gate is gone; the xlib layer fails closed
        // with the typed feature error (mysql5.7 explicitly overrides, mssql hits
        // the minimal base tag)
        assertEquals(DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode(), ex.getErrorCode());
        assertEquals("renameColumn", ex.getParam("sqlText"));

        assertEquals(Reversibility.EXACT,
            DefaultChangeContracts.declarationsFor(ChangeTypes.RENAME_COLUMN).getReversibility(),
            "an exact rename declares an exact inverse");
    }

    @Test
    void testBlankFieldsAreTypedInsteadOfSilentlySkipped() {
        RenameColumnChange change = change();
        change.setTableName("");
        RenameColumnExecutor executor = new RenameColumnExecutor();
        IDialect dialect = DialectManager.instance().getDialect("h2");
        MigrationContext context = new MigrationContext();
        assertTypedRequired(() -> executor.execute(change, context, dialect));
        change.setTableName("tbl");
        change.setColumnName("");
        assertTypedRequired(() -> executor.execute(change, context, dialect));
        change.setColumnName("old_col");
        change.setNewColumnName(" ");
        assertTypedRequired(() -> executor.execute(change, context, dialect));
    }

    private static void assertTypedRequired(org.junit.jupiter.api.function.Executable executable) {
        NopException error = assertThrows(NopException.class, executable);
        assertEquals("nop.err.db-migration.change-field-required", error.getErrorCode());
    }
}
