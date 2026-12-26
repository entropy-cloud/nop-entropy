/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.parse.XNodeParser;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two-path matrix, half-commit outcomes and the capability-override wiring (WI5 Phase 4,
 * D8/D11/D12/D13/D14).
 *
 * <p>The true path runs H2 with an explicit {@code supportDdlTransaction=true} override and
 * DML changes (H2 DML is transactional); the false path runs plain H2 with DDL changes (H2 DDL
 * commits implicitly). Both paths run in this suite without {@code assumeTrue}. No production
 * dialect is claimed to support DDL transactions: the override only changes the capability
 * query of the test seam.</p>
 */
class TestMigrationDdlTransactionMatrix extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private static final String DIALECT_DIR = "/nop/dao/dialect";
    private static final String DIALECT_SUFFIX = ".dialect.xml";
    private static final String PROP = "supportDdlTransaction";

    /** Composition fragments: declaring the property would pollute every child dialect. */
    private static final Set<String> MIXIN_FRAGMENTS = Set.of("geo-support", "window-expr-support");

    /** Dialects whose DDL is implicitly committed by the database: never true. */
    private static final Set<String> IMPLICIT_COMMIT_FAMILY = new LinkedHashSet<>(Arrays.asList(
            "h2", "h2gis", "mysql", "mysql5.7", "mariadb", "oracle", "oracle-reverse"));

    /**
     * The adjudicated production evidence table (plan 2679 Phase 4, 2026-12-25): mssql passed
     * all five flip criteria on a real SQL Server 2022 container (transactional-DDL rollback
     * with both failure injections leaves zero residue; the checkpoint path keeps DIRTY/RUNNING
     * detectable and never replays blindly). postgresql failed criterion 2: the create-table
     * existence guard's error-based probe aborts a pg REQUIRES_NEW unit transaction, so no DDL
     * rollback evidence exists there yet. Implicit-commit families can never be true.
     */
    private static final Set<String> ADJUDICATED_TRUE = Set.of("mssql");

    private MigrationEngine engine;
    private MigrationLedgerStore ledger;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        ledger = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    @AfterEach
    @Override
    protected void tearDown() throws Exception {
        super.tearDown();
    }

    // ------------------------------------------------------------------
    // two-path matrix: both paths in one suite, each with its events and ledger outcome
    // ------------------------------------------------------------------

    @Test
    void testTrueAndFalsePathsRunInTheSameSuiteWithTheirOwnTransactionEvents() {
        executeSql("CREATE TABLE probe (id INT)");

        // true path: explicit capability override + DML (H2 DML is transactional)
        List<String> trueEvents = MigrationTransactionTestSupport.events();
        MigrationTransactionTestSupport.RecordingTransactionTemplate trueRecorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(transactionTemplate, trueEvents);
        MigrationContext trueContext = context(trueRecorder, true, migration("1.0.0",
                insert("t1", "probe", 1),
                sql("t2", "INSERT INTO probe_missing (id) VALUES (1)")));

        assertThrows(NopException.class, () -> engine.migrate(trueContext));

        assertTrue(trueEvents.contains("txn-begin#1:REQUIRES_NEW"),
                "the true path opens a REQUIRES_NEW unit: " + trueEvents);
        assertEquals(0, countRows("probe"), "true path: the DML of the failed unit is rolled back");
        assertEquals(LedgerStates.FAILED, history("1.0.0").getState(),
                "true path: the failure is recorded by a unit outside the rolled-back unit");
        assertEquals(0, changes("1.0.0", 1).size(), "true path: no half ledger row survives");

        // The FAILED row is a global problem of the in-lock precheck (plan F14), so the
        // second path starts from a repaired ledger: the repair command belongs to a
        // later work item, here its ledger effect is simulated.
        executeSql("UPDATE nop_db_migration_history SET state = 'PENDING' WHERE version = '1.0.0'");

        // false path: no override + DDL (H2 commits DDL implicitly)
        List<String> falseEvents = MigrationTransactionTestSupport.events();
        MigrationTransactionTestSupport.RecordingTransactionTemplate falseRecorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(transactionTemplate, falseEvents);
        MigrationContext falseContext = context(falseRecorder, false, migration("2.0.0",
                sql("f1", "CREATE TABLE false_prefix_t (id INT)"),
                sql("f2", "CREATE TABLE broken_tbl (id INT")));
        falseContext.setFailFast(false);

        assertThrows(NopException.class, () -> engine.migrate(falseContext));

        assertTrue(falseEvents.stream().noneMatch(event -> event.contains("REQUIRES_NEW")),
                "the false path registers no unit transaction: " + falseEvents);
        assertEquals(0, falseRecorder.getOpenedUnitCount());
        assertTrue(tableExists("false_prefix_t"),
                "false path: the implicitly committed DDL prefix is a detectable residue");
        NopDbMigrationHistory falseHistory = history("2.0.0");
        assertEquals(LedgerStates.DIRTY, falseHistory.getState());
        assertNotEquals(LedgerStates.SUCCEEDED, falseHistory.getState(),
                "the false path never records a partial apply as success");
        List<NopDbMigrationChange> falseChanges = changes("2.0.0", falseHistory.getAttempt());
        assertEquals(2, falseChanges.size(), "false path: intent/result rows are readable on a fresh connection");
        assertEquals(LedgerStates.SUCCEEDED, falseChanges.get(0).getState());
        assertEquals(LedgerStates.FAILED, falseChanges.get(1).getState());
    }

    // ------------------------------------------------------------------
    // H2 forced true + DDL failure: documented RUNNING, never SUCCEEDED
    // ------------------------------------------------------------------

    @Test
    void testH2ForcedTrueDdlFailureLeavesDocumentedRunningNeverSuccess() {
        MigrationContext context = context(transactionTemplate, true, migration("1.0.0",
                sql("c1", "CREATE TABLE ddl_residue_t (id INT)"),
                sql("c2", "CREATE TABLE broken_tbl (id INT")));
        context.setFailFast(false);

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN.getErrorCode(),
                error.getErrorCode(), "an H2 DDL failure under a forced true is an unknown outcome");
        assertEquals(LedgerStates.RUNNING, error.getParam(DbMigrationErrors.ARG_STATE));
        assertTrue(tableExists("ddl_residue_t"),
                "H2 commits DDL implicitly: the residue exists and is not claimed to be rolled back");
        NopDbMigrationHistory row = history("1.0.0");
        assertNotNull(row);
        assertEquals(LedgerStates.RUNNING, row.getState(),
                "the documented expected state is RUNNING, handed to the recovery flow");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState(), "a misconfigured true never fakes success");
        assertNotEquals(LedgerStates.DIRTY, row.getState(),
                "the rolled-back unit must not force DIRTY over an implicitly committed RUNNING");
    }

    // ------------------------------------------------------------------
    // capability values: explicit per the adjudicated evidence table (mssql=true, rest false)
    // ------------------------------------------------------------------

    @Test
    void testProductionDialectsDeclareTheAdjudicatedValueAndImplicitCommitFamiliesSayNotRollbackable() {
        Map<String, IResource> resources = dialectResources();
        assertEquals(16 + MIXIN_FRAGMENTS.size(), resources.size(),
                "dialect resource set changed: " + resources.keySet());

        for (Map.Entry<String, IResource> entry : resources.entrySet()) {
            String name = entry.getKey();
            XNode root = XNodeParser.instance().parseFromResource(entry.getValue());
            XNode features = root.childByTag("features");
            if (MIXIN_FRAGMENTS.contains(name)) {
                if (features != null) {
                    assertFalse(features.hasAttr(PROP),
                            name + " is a mixin fragment: declaring " + PROP
                                    + " would pollute every child dialect");
                }
                continue;
            }
            assertNotNull(features, name + " must declare <features>");
            assertTrue(features.hasAttr(PROP),
                    name + " must explicitly declare " + PROP + " (never inherit or default to true)");
            String expected = ADJUDICATED_TRUE.contains(name) ? "true" : "false";
            assertEquals(expected, features.attrText(PROP),
                    name + " must match the adjudicated evidence table: a true value requires "
                            + "real-database two-path zero-residue evidence (implicit-commit "
                            + "families can never be true)");
        }

        for (String name : IMPLICIT_COMMIT_FAMILY) {
            String text = resources.get(name).readText();
            assertTrue(text.contains("隐式提交"),
                    name + " must document that its DDL is implicitly committed");
        }
        for (String name : new String[]{"h2", "mysql", "oracle"}) {
            String text = resources.get(name).readText();
            assertTrue(text.contains("不可回滚") || text.contains("不得声称可回滚"),
                    name + " must document that DDL can not be rolled back");
        }
    }

    // ------------------------------------------------------------------
    // half-commit is never recorded as success
    // ------------------------------------------------------------------

    @Test
    void testHalfCommitLedgerResultWriteFailureLeavesRunningNeverSuccess() {
        FailingLedgerStore store = new FailingLedgerStore(jdbcTemplate, QS);
        MigrationEngine failingEngine = engineWithStore(store);

        MigrationContext context = context(migration("1.0.0",
                sql("c1", "CREATE TABLE result_tbl (id INT)"),
                sql("c2", "CREATE TABLE after_result_tbl (id INT)")));

        assertThrows(NopException.class, () -> failingEngine.migrate(context));

        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.RUNNING, row.getState(),
                "a result write failure leaves the intent row detectable");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState());
        List<NopDbMigrationChange> changeRows = changes("1.0.0", row.getAttempt());
        assertEquals(1, changeRows.size());
        assertEquals(LedgerStates.RUNNING, changeRows.get(0).getState());
        assertTrue(tableExists("result_tbl"), "the change itself executed");
        assertFalse(tableExists("after_result_tbl"), "no later change runs after a ledger write failure");
    }

    @Test
    void testHalfCommitCommitFailureRereadLeavesRunningNeverSuccess() {
        MigrationTransactionTestSupport.RecordingTransactionTemplate recorder =
                new MigrationTransactionTestSupport.RecordingTransactionTemplate(
                        transactionTemplate, MigrationTransactionTestSupport.events());
        // the commit really committed but reports a failure: the outcome is unknown
        recorder.setAfterFirstOpenedUnit(() ->
                executeSql("UPDATE nop_db_migration_history SET state = 'RUNNING' WHERE version = '1.0.0'"));

        MigrationContext context = context(recorder, true, migration("1.0.0"));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context));

        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN.getErrorCode(),
                error.getErrorCode());
        assertEquals(LedgerStates.RUNNING, error.getParam(DbMigrationErrors.ARG_STATE));
        NopDbMigrationHistory row = history("1.0.0");
        assertEquals(LedgerStates.RUNNING, row.getState(), "the reread state is left for recovery");
        assertNotEquals(LedgerStates.SUCCEEDED, row.getState(),
                "an uncertain commit is never blindly recorded as success");
    }

    // ------------------------------------------------------------------
    // the override only changes the capability query
    // ------------------------------------------------------------------

    @Test
    void testCapabilityOverrideOnlyChangesTheDdlTransactionQuery() throws Exception {
        IDialect original = DialectManager.instance().getDialect("h2");
        IDialect overridden = MigrationTransactionTestSupport.withDdlTransactionSupport(original, true);

        assertFalse(original.isSupportDdlTransaction(), "the production H2 value stays false");
        assertTrue(overridden.isSupportDdlTransaction(), "the test seam overrides only this query");
        assertEquals(original.getName(), overridden.getName());

        AtomicInteger compared = new AtomicInteger();
        for (Method method : IDialect.class.getMethods()) {
            if (method.getParameterCount() != 0 || method.getReturnType() != boolean.class
                    || !method.getName().startsWith("isSupport")
                    || "isSupportDdlTransaction".equals(method.getName())) {
                continue;
            }
            assertEquals(invokeBoolean(method, original), invokeBoolean(method, overridden),
                    method.getName() + " must not be changed by the override");
            compared.incrementAndGet();
        }
        assertTrue(compared.get() > 20,
                "the T2 comparison must actually cover the capability surface, compared=" + compared.get());
        assertTrue(overridden.isSupportTransaction(),
                "the deprecated supportTransaction flag keeps its value (BC)");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context(DbMigrationModel... migrations) {
        return context(transactionTemplate, false, migrations);
    }

    private MigrationContext context(ITransactionTemplate template, boolean ddlTransaction,
                                     DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, template,
                querySpace -> ddlTransaction
                        ? MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true)
                        : dialect));
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        // the fixture pre-creates the target table to exercise the transaction matrix
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private MigrationEngine engineWithStore(MigrationLedgerStore store) {
        return new MigrationEngine() {
            @Override
            protected MigrationHistoryManager newHistoryManager(MigrationContext migrationContext) {
                return new MigrationHistoryManager(migrationContext.getJdbcTemplate(),
                        migrationContext.getQuerySpace()) {
                    @Override
                    public MigrationLedgerStore getLedgerStore() {
                        return store;
                    }
                };
            }
        };
    }

    private static Map<String, IResource> dialectResources() {
        Collection<? extends IResource> resources = VirtualFileSystem.instance()
                .getAllResources(DIALECT_DIR, DIALECT_SUFFIX);
        assertNotNull(resources, "VFS must expose " + DIALECT_DIR + "*" + DIALECT_SUFFIX);
        Map<String, IResource> map = new TreeMap<>();
        for (IResource resource : resources) {
            String path = resource.getPath();
            String fileName = path.substring(path.lastIndexOf('/') + 1);
            map.put(fileName.substring(0, fileName.length() - DIALECT_SUFFIX.length()), resource);
        }
        return map;
    }

    private static boolean invokeBoolean(Method method, Object target) throws Exception {
        try {
            return (Boolean) method.invoke(target);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw e;
        }
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    private InsertDataChange insert(String id, String table, Number value) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(table);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(value);
        change.setColumns(new ArrayList<>(List.of(column)));
        return change;
    }

    private NopDbMigrationHistory history(String version) {
        return ledger.loadHistory(version);
    }

    private List<NopDbMigrationChange> changes(String version, int attempt) {
        return ledger.loadChanges(version, attempt);
    }

    /**
     * Ledger access that fails exactly once when the success result of a change is written,
     * leaving the intent row as the detectable half-commit.
     */
    private static final class FailingLedgerStore extends MigrationLedgerStore {
        private boolean failed;

        FailingLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        @Override
        public void finishChange(NopDbMigrationChange row, String newState, Long executionTime,
                                 String errorCode, String errorMessage) {
            if (!failed && LedgerStates.SUCCEEDED.equals(newState)) {
                failed = true;
                throw new NopException(DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED);
            }
            super.finishChange(row, newState, executionTime, errorCode, errorMessage);
        }
    }
}
