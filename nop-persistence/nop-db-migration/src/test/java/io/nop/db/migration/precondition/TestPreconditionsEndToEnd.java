/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.core.MigrationCommandSession;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationDiagnostic;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationFileScanner;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AndPrecondition;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbPreconditionModel;
import io.nop.db.migration.model.NotPrecondition;
import io.nop.db.migration.model.OrPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 5: the end-to-end matrix from the migration file entry to the final
 * ledger/table/result state.
 *
 * <ul>
 *   <li>the four {@code onFail} values of the same nested model;</li>
 *   <li>{@code MARK_RAN}: changeset skipped, applied projection true, second command no-op;</li>
 *   <li>unknown type: XML parse-time platform code and programmatic runtime migration code,
 *       both with zero ledger writes;</li>
 *   <li>a file-driven three-level {@code and/or/not} + {@code expect} truth table.</li>
 * </ul>
 */
class TestPreconditionsEndToEnd extends AbstractMigrationTestCase {

    private static final String MATRIX = "/nop/db-migration/preconditions-v2/onfail-matrix";
    private static final String SEQUENCE = "/nop/db-migration/preconditions-v2/e2e-sequence";
    private static final String TRUTH_TABLE = "/nop/db-migration/preconditions-v2/truth-table";
    private static final String UNKNOWN_TYPE = "/nop/db-migration/preconditions-v2/unknown-type";

    private MigrationEngine engine;

    @BeforeEach
    void setUpEngine() {
        engine = new MigrationEngine();
    }

    // ------------------------------------------------------------------
    // onFail four-value matrix over one nested model
    // ------------------------------------------------------------------

    @Test
    void testHaltCellStopsTheCommandAndStaysPendingRetryable() {
        MigrationContext context = fileContext(MATRIX + "/halt");
        context.setFailFast(false);

        NopException e = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("matrix-missing", e.getParam(ARG_PRECONDITION_ID));
        assertEquals("tableExists", e.getParam(ARG_PRECONDITION_TYPE));
        assertEquals("1.0.0", e.getParam(ARG_VERSION));
        assertFalse(tableExists("onfail_matrix_t"), "HALT never executes the changeset");

        NopDbMigrationHistory row = history("1.0.0");
        assertNotNull(row, "the PENDING seed row exists before the evaluation");
        assertEquals(LedgerStates.PENDING, row.getState(), "HALT writes no FAILED and allocates no attempt");
        assertEquals(Integer.valueOf(0), row.getAttempt());
        assertTrue(ledgerStore().loadAllChanges().isEmpty(), "no change row");

        // no terminal failure: after the condition is repaired the same row runs
        executeSql("CREATE TABLE onfail_matrix_missing_t (id INT)");
        MigrationResult retry = engine.migrate(fileContext(MATRIX + "/halt"));
        assertTrue(tableExists("onfail_matrix_t"));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(1, retry.getExecutedCount());
    }

    @Test
    void testContinueCellExecutesAndRecordsAnInfoDiagnostic() {
        MigrationResult result = engine.migrate(fileContext(MATRIX + "/continue"));

        assertTrue(tableExists("onfail_matrix_t"), "CONTINUE executes the changeset");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(1, result.getExecutedCount());

        List<MigrationDiagnostic> info = result.getDiagnostics(MigrationDiagnostic.Severity.INFO);
        assertEquals(1, info.size());
        assertEquals("matrix-missing", info.get(0).getPreconditionId());
        assertEquals("tableExists", info.get(0).getPreconditionType());
        assertEquals("1.0.0", info.get(0).getVersion());
        assertTrue(result.getDiagnostics(MigrationDiagnostic.Severity.WARN).isEmpty(),
            "CONTINUE is INFO, not WARN");
    }

    @Test
    void testWarnCellExecutesAndRecordsAWarnDiagnostic() {
        MigrationResult result = engine.migrate(fileContext(MATRIX + "/warn"));

        assertTrue(tableExists("onfail_matrix_t"), "WARN executes the changeset like CONTINUE");
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());

        List<MigrationDiagnostic> warn = result.getDiagnostics(MigrationDiagnostic.Severity.WARN);
        assertEquals(1, warn.size());
        assertEquals("matrix-missing", warn.get(0).getPreconditionId());
        assertEquals("tableExists", warn.get(0).getPreconditionType());
        assertTrue(result.getDiagnostics(MigrationDiagnostic.Severity.INFO).isEmpty(),
            "WARN and CONTINUE differ by the asserted severity, not by log text");
    }

    @Test
    void testMarkRanCellSkipsAndIsAppliedThenTheSecondCommandIsANoOp() {
        MigrationResult result = engine.migrate(fileContext(MATRIX + "/mark-ran"));

        assertFalse(tableExists("onfail_matrix_t"), "MARK_RAN never executes the changeset");
        NopDbMigrationHistory row = history("1.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.MARKED_RAN, row.getState());
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState(), "it is not a successful execution");
        assertEquals(Integer.valueOf(0), row.getAttempt(), "no APPLY attempt is allocated");
        assertTrue(ledgerStore().loadAllChanges().isEmpty(), "no change row");

        assertEquals(1, result.getRecords().size());
        assertEquals(LedgerStates.MARKED_RAN, result.getRecords().get(0).getState());
        assertEquals(0, result.getExecutedCount(), "MARKED_RAN is a skip, not an execution");

        // the applied-state projection: the predicate the future `validate` must expose (D14)
        MigrationCommandSession session = new MigrationCommandSession(
            fileContext(MATRIX + "/mark-ran"), ledgerStore());
        assertTrue(session.isApplied("1.0.0"));
        assertEquals(LedgerStates.MARKED_RAN, session.getHistoryState("1.0.0"));

        MigrationResult second = engine.migrate(fileContext(MATRIX + "/mark-ran"));
        assertTrue(second.getRecords().isEmpty(), "the second command is a no-op");
        NopDbMigrationHistory after = history("1.0.0");
        assertEquals(row.getAttempt(), after.getAttempt());
        assertEquals(row.getChecksum(), after.getChecksum());
        assertEquals(LedgerStates.MARKED_RAN, after.getState());
    }

    @Test
    void testOneMigrationSequenceCoversAllFourActionsAndThenRunsToCompletion() {
        MigrationContext context = fileContext(SEQUENCE);
        context.setFailFast(false);

        NopException e = assertThrows(NopException.class, () -> engine.migrate(context));
        assertEquals(ERR_DB_MIGRATION_PRECONDITION_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("v4-missing", e.getParam(ARG_PRECONDITION_ID),
            "the last migration HALTed the command");

        assertTrue(tableExists("seq_continue_t"), "CONTINUE executed");
        assertTrue(tableExists("seq_warn_t"), "WARN executed");
        assertFalse(tableExists("seq_mark_ran_t"), "MARK_RAN skipped");
        assertFalse(tableExists("seq_halt_t"), "HALT did not execute");

        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, history("2.0.0").getState());
        assertEquals(LedgerStates.MARKED_RAN, history("3.0.0").getState());
        assertEquals(LedgerStates.PENDING, history("4.0.0").getState());
        for (NopDbMigrationChange change : ledgerStore().loadAllChanges()) {
            assertNotEquals("3.0.0", change.getVersion(), "MARK_RAN writes no change row");
        }

        // repair the HALT condition: the PENDING row is retryable
        executeSql("CREATE TABLE seq_v4_missing_t (id INT)");
        MigrationResult second = engine.migrate(fileContext(SEQUENCE));
        assertTrue(tableExists("seq_halt_t"));
        assertEquals(LedgerStates.SUCCEEDED, history("4.0.0").getState());
        assertEquals(1, second.getExecutedCount());

        assertTrue(engine.migrate(fileContext(SEQUENCE)).getRecords().isEmpty(),
            "the third command executes nothing");
    }

    // ------------------------------------------------------------------
    // unknown type: XML parse-time platform code and runtime migration code
    // ------------------------------------------------------------------

    @Test
    void testUnknownXmlElementUsesThePlatformCodeAndWritesNothing() {
        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(fileContext(UNKNOWN_TYPE)));
        assertEquals("nop.err.xlang.xdsl.undefined-child-node", e.getErrorCode(),
            "the xdef rejects the unknown element at parse time");

        assertNull(history("1.0.0"));
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
    }

    @Test
    void testUnknownProgrammaticTypeFailsBeforeTheSeedRowWithZeroLedgerWrite() {
        DbMigrationModel migration = createTableMigration("1.0.0", "unknown_prog_t");
        UnknownPrecondition unknown = new UnknownPrecondition();
        unknown.setId("unknown-programmatic");
        migration.setPreconditions(List.of(unknown));

        NopException e = assertThrows(NopException.class,
            () -> engine.migrate(context(List.of(migration))));
        assertEquals(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE.getErrorCode(), e.getErrorCode());
        assertEquals("unknown-programmatic", e.getParam(ARG_PRECONDITION_ID));
        assertEquals("1.0.0", e.getParam(ARG_VERSION));

        assertFalse(tableExists("unknown_prog_t"));
        assertNull(history("1.0.0"), "the validation runs before the seed row");
        assertTrue(ledgerStore().loadAllChanges().isEmpty());
    }

    // ------------------------------------------------------------------
    // file-driven three-level and/or/not + expect truth table
    // ------------------------------------------------------------------

    @Test
    void testThreeLevelAndOrNotExpectTruthTableFromFile() {
        DbMigrationModel model = scan(TRUTH_TABLE).get(0);

        // the parsed tree really is three levels deep and carries an expect spelling
        AndPrecondition root = assertInstanceOf(AndPrecondition.class, model.getPreconditions().get(0));
        assertEquals("tt-l1-and", root.getId());
        OrPrecondition firstOr = assertInstanceOf(OrPrecondition.class, root.getPreconditions().get(0));
        assertEquals("tt-l2-or", firstOr.getId());
        NotPrecondition not = assertInstanceOf(NotPrecondition.class, firstOr.getPreconditions().get(0));
        assertEquals("tt-l3-not", not.getId());
        TableExistsPrecondition notExistsLeaf = assertInstanceOf(TableExistsPrecondition.class,
            not.getPreconditions().get(0));
        assertEquals(PreconditionExpect.NOT_EXISTS, notExistsLeaf.getExpect(),
            "expect=\"notExists\" is normalized on the file entry");
        OrPrecondition secondOr = assertInstanceOf(OrPrecondition.class, root.getPreconditions().get(1));
        assertInstanceOf(NotPrecondition.class, secondOr.getPreconditions().get(1));

        ProbeEngine probe = new ProbeEngine();
        for (boolean absent : new boolean[]{true, false}) {
            for (boolean present : new boolean[]{true, false}) {
                for (boolean second : new boolean[]{true, false}) {
                    for (boolean never : new boolean[]{true, false}) {
                        setTable("tt_absent_t", absent);
                        setTable("tt_present_t", present);
                        setTable("tt_second_t", second);
                        setTable("tt_never_t", never);

                        boolean expected = (absent || present) && (second || !never);
                        assertEquals(expected,
                            probe.evaluate(model, evaluationContext(model)).isSatisfied(),
                            "and(or(not(!absent), present), or(second, not(never))) with absent="
                                + absent + ", present=" + present + ", second=" + second
                                + ", never=" + never);
                    }
                }
            }
        }
    }

    @Test
    void testTruthTableControlsTheChangesetAtTheCommand() {
        // the initial combination is unsatisfied: HALT and no guarded table
        assertThrows(NopException.class, () -> engine.migrate(fileContext(TRUTH_TABLE)));
        assertFalse(tableExists("tt_guarded_t"));
        assertEquals(LedgerStates.PENDING, history("1.0.0").getState());

        // satisfy the tree: creating one table makes (absent || present) true; the
        // second or is already true because tt_never_t does not exist
        executeSql("CREATE TABLE tt_present_t (id INT)");
        MigrationResult result = engine.migrate(fileContext(TRUTH_TABLE));
        assertTrue(tableExists("tt_guarded_t"));
        assertEquals(LedgerStates.SUCCEEDED, history("1.0.0").getState());
        assertEquals(1, result.getExecutedCount());

        assertTrue(engine.migrate(fileContext(TRUTH_TABLE)).getRecords().isEmpty());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void setTable(String tableName, boolean exists) {
        if (exists) {
            executeSql("CREATE TABLE IF NOT EXISTS " + tableName + " (id INT)");
        } else {
            executeSql("DROP TABLE IF EXISTS " + tableName);
        }
    }

    private List<DbMigrationModel> scan(String location) {
        return new MigrationFileScanner().scan(location, MigrationParseMode.STRICT);
    }

    private PreconditionEvaluationContext evaluationContext(DbMigrationModel model) {
        return new PreconditionEvaluationContext(context(Collections.emptyList()), model,
            null, "PENDING", 0);
    }

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(migrations);
        return context;
    }

    private MigrationContext fileContext(String location) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(List.of(location));
        return context;
    }

    private MigrationLedgerStore ledgerStore() {
        return new MigrationHistoryManager(jdbcTemplate, "default").getLedgerStore();
    }

    private NopDbMigrationHistory history(String version) {
        return ledgerStore().loadHistory(version);
    }

    private static DbMigrationModel createTableMigration(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("create " + tableName);

        CreateTableChange change = new CreateTableChange();
        change.setId("create-" + tableName);
        change.setType("createTable");
        change.setName(tableName);

        ColumnDefinition idColumn = new ColumnDefinition();
        idColumn.setName("id");
        idColumn.setType(StdSqlType.VARCHAR);
        idColumn.setSize(36);
        idColumn.setPrimaryKey(true);
        idColumn.setNullable(false);
        change.setColumns(Collections.singletonList(idColumn));

        migration.setChangeset(Collections.singletonList(change));
        return migration;
    }

    /**
     * A precondition model that the single type table does not know: it must always be a
     * typed failure, never skipped.
     */
    static class UnknownPrecondition extends DbPreconditionModel {
        private String id;
        private String type;
        private PreconditionOnFail onFail;

        @Override
        public String getId() {
            return id;
        }

        @Override
        public void setId(String id) {
            this.id = id;
        }

        @Override
        public String getType() {
            return type;
        }

        @Override
        public void setType(String type) {
            this.type = type;
        }

        @Override
        public PreconditionOnFail getOnFail() {
            return onFail;
        }

        @Override
        public void setOnFail(PreconditionOnFail onFail) {
            this.onFail = onFail;
        }
    }

    /**
     * Engine exposing the protected evaluation entry; it keeps the real default checkers.
     */
    static final class ProbeEngine extends MigrationEngine {
        PreconditionEvaluationResult evaluate(DbMigrationModel migration,
                                              PreconditionEvaluationContext context) {
            return checkPreconditions(migration, context);
        }
    }
}
