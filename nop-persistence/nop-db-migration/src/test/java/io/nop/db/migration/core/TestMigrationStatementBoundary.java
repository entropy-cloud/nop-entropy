/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.EscapeHatchStatement;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_KEYWORD;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATEMENT_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The transaction / connection state control rejection of the shared statement boundary seam
 * (plan D13, design 04 §8.4): the rejected forms, the token-aware non-rejections, the typed
 * error parameters, the renderer seam shared by preview and execution, and the execution
 * side (a real {@code migrate} rejects the payload before any business DDL).
 */
class TestMigrationStatementBoundary extends AbstractMigrationTestCase {

    private MigrationEngine engine;
    private MigrationContext context;
    private MigrationRenderer renderer;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
    }

    // ------------------------------------------------------------------
    // rejected forms
    // ------------------------------------------------------------------

    @Test
    void testRejectedForms() {
        // first effective token, alone
        assertKeyword("COMMIT", "COMMIT");
        assertKeyword("commit", "COMMIT");
        assertKeyword("  Commit  ", "COMMIT");
        assertKeyword("ROLLBACK", "ROLLBACK");
        assertKeyword("ROLLBACK TO SAVEPOINT s", "ROLLBACK");
        assertKeyword("SAVEPOINT s", "SAVEPOINT");
        assertKeyword("RELEASE SAVEPOINT s", "RELEASE");
        assertKeyword("BEGIN", "BEGIN");
        assertKeyword("BEGIN TRANSACTION", "BEGIN");
        assertKeyword("END", "END");
        assertKeyword("END TRANSACTION", "END");
        assertKeyword("ABORT", "ABORT");
        // the specified double-token forms
        assertKeyword("START TRANSACTION", "START TRANSACTION");
        assertKeyword("start transaction", "START TRANSACTION");
        assertKeyword("SET AUTOCOMMIT = 1", "SET AUTOCOMMIT");
        assertKeyword("SeT aUtOcOmMiT", "SET AUTOCOMMIT");
        assertKeyword("SET TRANSACTION READ ONLY", "SET TRANSACTION");
        assertKeyword("SET SESSION CHARACTERISTICS AS TRANSACTION ISOLATION LEVEL SERIALIZABLE",
                "SET SESSION CHARACTERISTICS");
        assertKeyword("LOCK TABLE t IN EXCLUSIVE MODE", "LOCK TABLE");
        assertKeyword("UNLOCK TABLES", "UNLOCK TABLES");
        // comments before the first token are skipped, not scanned as text
        assertKeyword("-- a comment\nCOMMIT", "COMMIT");
        assertKeyword("/* a comment */ ROLLBACK", "ROLLBACK");
    }

    @Test
    void testNotRejectedForms() {
        // literals, quoted identifiers and comments are not tokens
        assertNoKeyword("INSERT INTO t VALUES ('COMMIT')");
        assertNoKeyword("INSERT INTO t VALUES ('it''s COMMIT')");
        assertNoKeyword("-- COMMIT\nSELECT 1");
        assertNoKeyword("/* COMMIT */ SELECT 1");
        assertNoKeyword("CREATE TABLE \"commit\" (id INT)");
        assertNoKeyword("SELECT 'END' AS x");
        // only the first effective token (plus the specified second/third) is inspected
        assertNoKeyword("CASE WHEN 1=1 THEN 1 ELSE 0 END");
        assertNoKeyword("SELECT end FROM t");
        assertNoKeyword("SELECT commit FROM t");
        assertNoKeyword("CREATE TABLE end (id INT)");
        assertNoKeyword("CREATE TABLE commit (id INT)");
        assertNoKeyword("UPDATE t SET a = 'COMMIT'");
        // ordinary SET and ordinary statements are not rejected
        assertNoKeyword("SET x = 1");
        assertNoKeyword("CREATE TABLE t (id INT)");
        assertNoKeyword("SELECT 1");
        assertNoKeyword("");
        assertNull(MigrationStatementValidator.transactionControlKeyword(null));
    }

    @Test
    void testErrorCarriesTheIdentityAndOnlyTheKeyword() {
        EscapeHatchStatement statement = EscapeHatchStatement.sql("SELECT 1;\nCOMMIT", null, true);

        NopException error = assertThrows(NopException.class,
                () -> MigrationStatementValidator.validateEscapeHatch(statement, "1.0.0", "c-1", 0));

        assertEquals(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT.getErrorCode(),
                error.getErrorCode());
        assertEquals("1.0.0", error.getParam(ARG_VERSION));
        assertEquals("c-1", error.getParam(ARG_CHANGE_ID));
        assertEquals(1, error.getParam(ARG_STATEMENT_INDEX),
                "the second split statement of the payload is the offender");
        assertEquals("COMMIT", error.getParam(ARG_KEYWORD));
        assertFalse(error.getMessage().contains("SELECT 1"),
                "the SQL text is never carried: " + error.getMessage());
    }

    // ------------------------------------------------------------------
    // the renderer seam shared by preview and execution
    // ------------------------------------------------------------------

    @Test
    void testRendererRejectsATransactionControlPayload() {
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(sqlChange("c-bad", "COMMIT", false), "1.0.0", 0));

        assertEquals(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT.getErrorCode(),
                error.getErrorCode());
        assertEquals("c-bad", error.getParam(ARG_CHANGE_ID));
        assertEquals(0, error.getParam(ARG_STATEMENT_INDEX));
    }

    @Test
    void testRendererRejectsTheSecondStatementOfAMultiStatementPayload() {
        NopException error = assertThrows(NopException.class,
                () -> renderer.render(sqlChange("c-multi", "CREATE TABLE t_x (id INT); COMMIT",
                        true), "1.0.0", 0));

        assertEquals(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT.getErrorCode(),
                error.getErrorCode());
        assertEquals(1, error.getParam(ARG_STATEMENT_INDEX));
        assertFalse(tableExists("t_x"), "the renderer rejects before anything executes");
    }

    @Test
    void testRendererAcceptanceOfOrdinaryPayloadsIsUnchanged() {
        assertEquals(1, renderer.render(sqlChange("c-ok", "SELECT 1", false), "1.0.0", 0).size());
        assertEquals(1, renderer.render(sqlChange("c-multi-ok", "SELECT 1; SELECT 2", true),
                "1.0.0", 0).size());
    }

    // ------------------------------------------------------------------
    // execution side
    // ------------------------------------------------------------------

    @Test
    void testExecutionSideRejectsAndExecutesNoBusinessDdl() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("V1.0.0__txn");
        migration.setDescription("transaction control");
        List<io.nop.db.migration.model.DbChangeModel> changeset = new ArrayList<>();
        changeset.add(sqlChange("c-txn", "CREATE TABLE t_business (id INT); COMMIT", true));
        migration.setChangeset(changeset);
        MigrationContext migrateContext = new MigrationContext();
        migrateContext.setJdbcTemplate(jdbcTemplate);
        migrateContext.setDialect(dialect);
        migrateContext.setQuerySpace("default");
        migrateContext.setInstalledBy("test-user");
        migrateContext.setMigrationPaths(new ArrayList<>());
        migrateContext.setMigrations(new ArrayList<>(List.of(migration)));
        migrateContext.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        migrateContext.setFailFast(true);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(migrateContext));

        assertEquals(ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT.getErrorCode(),
                error.getErrorCode());
        assertFalse(tableExists("t_business"),
                "the payload is rejected before the first split statement executes");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static void assertKeyword(String sql, String expected) {
        assertEquals(expected, MigrationStatementValidator.transactionControlKeyword(sql),
                "expected [" + expected + "] for: " + sql);
    }

    private static void assertNoKeyword(String sql) {
        assertNull(MigrationStatementValidator.transactionControlKeyword(sql),
                "must not be rejected: " + sql);
    }

    private static SqlChange sqlChange(String id, String body, boolean split) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setSplitStatements(split);
        return change;
    }
}
