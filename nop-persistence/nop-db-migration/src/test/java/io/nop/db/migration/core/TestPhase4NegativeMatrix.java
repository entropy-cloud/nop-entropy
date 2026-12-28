/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.lang.sql.SQL;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.DaoErrors;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.DdlRendering;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.Reversibility;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_CAPABILITY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DIALECT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_GUARD_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVALID_EQL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 4 negative matrix (D15/F18): the four dialect rows with their fixture,
 * error code and parameters; the EQL availability negatives with zero database
 * writes; the per-guardable-type negatives; the {@code guardKind=NONE}
 * replay/reversibility declarations; and the dialect N/A list with one reason
 * per group.
 */
class TestPhase4NegativeMatrix extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String VERSION = "1.0.0";
    private static final String DIALECT_DIR = "/nop/db-migration/negative/dialect";
    private static final String EQL_DIR = "/nop/db-migration/negative/eql";

    /** The statement executor's SQL names: the only business statements of a migration. */
    private static final Set<String> BUSINESS_STATEMENT_NAMES =
            Set.of("migration-ddl", "migration-dml", "migration-sql");

    private MigrationEngine engine;
    private MigrationFileScanner scanner;
    private MigrationLedgerStore ledger;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        scanner = new MigrationFileScanner();
        ledger = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    // ------------------------------------------------------------------
    // dialect negative matrix (D15/F18)
    // ------------------------------------------------------------------

    private record DialectNegative(String fixture, String changeType, String dialectName,
                                   String capability, String changeId, String causeCode) {
    }

    static Stream<DialectNegative> dialectNegatives() {
        return Stream.of(
                new DialectNegative("rename-table-mysql.migration.xml", ChangeTypes.RENAME_TABLE,
                        "mysql", "renameTable", "neg-rename-table-mysql",
                        DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode()),
                new DialectNegative("rename-column-mssql.migration.xml", ChangeTypes.RENAME_COLUMN,
                        "mssql", "renameColumn", "neg-rename-column-mssql",
                        DaoErrors.ERR_SQL_FEATURE_NOT_SUPPORTED.getErrorCode()),
                new DialectNegative("alter-column-mysql-missing-type.migration.xml", ChangeTypes.ALTER_COLUMN,
                        "mysql", "alterColumn", "neg-alter-column-mysql",
                        DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED.getErrorCode()),
                new DialectNegative("sql-no-dialect-variant.migration.xml", ChangeTypes.SQL,
                        "oracle", "sqlDialectVariant", "neg-sql-oracle",
                        DbMigrationErrors.ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT.getErrorCode()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("dialectNegatives")
    void testDialectNegativeMatrix(DialectNegative row) {
        DbMigrationModel migration = load(DIALECT_DIR + "/" + row.fixture());
        IDialect dialect = DialectManager.instance().getDialect(row.dialectName());
        MigrationRenderer renderer = renderer(dialect);
        DbChangeModel change = migration.getChangeset().get(0);
        assertEquals(row.changeType(), change.getType(), row.fixture());

        NopException error = assertThrows(NopException.class,
                () -> renderer.render(change, migration.getVersion(), 0), row.fixture());

        assertEquals(ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), error.getErrorCode(),
                row.fixture());
        assertEquals(row.dialectName(), error.getParam(ARG_DIALECT_NAME), row.fixture());
        assertEquals(row.capability(), error.getParam(ARG_CAPABILITY), row.fixture());
        assertEquals(row.changeId(), error.getParam(ARG_CHANGE_ID), row.fixture());
        assertEquals(migration.getVersion(), error.getParam(ARG_VERSION), row.fixture());
        assertNotNull(error.getCause(), row.fixture() + ": the dedicated error is kept as the cause");
        assertEquals(row.causeCode(), ((NopException) error.getCause()).getErrorCode(), row.fixture());
    }

    // ------------------------------------------------------------------
    // EQL availability negatives: typed, zero database writes
    // ------------------------------------------------------------------

    @Test
    void testEqlBodyWithoutOrmRuntimeIsTypedRejectedWithZeroWrites() {
        executeSql("CREATE TABLE neg_eql_body_t (id INT, name VARCHAR(20))");
        executeSql("INSERT INTO neg_eql_body_t (id, name) VALUES (1, 'old')");
        DbMigrationModel migration = load(EQL_DIR + "/eql-body.migration.xml");

        NopException error = migrateFails(migration);

        // WI18 D4: without an ORM runtime the eql change is rejected at plan
        // time with the eqlCheck error code; the ledger still records the FAILED
        // attempt and nothing writes
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
        assertEquals("old", singleValue("SELECT name FROM neg_eql_body_t WHERE id = 1"),
                "a valid EQL body must not write");
    }

    @Test
    void testViewEqlBodyWithoutOrmRuntimeIsTypedRejectedWithZeroWrites() {
        DbMigrationModel migration = load(EQL_DIR + "/eql-view-body.migration.xml");

        NopException error = migrateFails(migration);

        // WI18 D4: without an ORM runtime the EQL view body is rejected at plan
        // time with the shared typed error; nothing writes
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
        assertEquals("neg-eql-view-body", error.getParam(ARG_CHANGE_ID));
        assertFalse(jdbcTemplate.existsView(QS, null, "neg_eql_view"), "no view is created");
    }

    @Test
    void testStrictEqlWhereIsTypedNotExecutableWithZeroWrites() {
        executeSql("CREATE TABLE neg_eql_where_t (id INT, name VARCHAR(20))");
        executeSql("INSERT INTO neg_eql_where_t (id, name) VALUES (1, 'old')");
        DbMigrationModel migration = load(EQL_DIR + "/eql-strict-where.migration.xml");

        NopException error = migrateFails(migration);

        // WI18 Phase 2: the strict predicate is compiled by the EQL data plane; this
        // harness has no ORM runtime, so the plan-phase rejection is the typed D4 error
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
        assertEquals("neg-eql-strict-where", error.getParam(ARG_CHANGE_ID));
        assertEquals("old", singleValue("SELECT name FROM neg_eql_where_t WHERE id = 1"),
                "a strict EQL predicate must not write");
    }

    @Test
    void testIllegalEqlFixtureIsInvalidEql() {
        NopException error = assertThrows(NopException.class,
                () -> load(EQL_DIR + "/eql-invalid.migration.xml"),
                "a select is not a legal eql change body");

        assertEquals(ERR_DB_MIGRATION_INVALID_EQL.getErrorCode(), error.getErrorCode());
        assertEquals("neg-eql-invalid", error.getParam(ARG_CHANGE_ID));
    }

    // ------------------------------------------------------------------
    // guard negatives: CONFLICT where the guard has that branch
    // ------------------------------------------------------------------

    private record GuardConflict(String type, List<String> setup, DbChangeModel change) {
    }

    static Stream<GuardConflict> conflictCases() {
        return Stream.of(
                new GuardConflict(ChangeTypes.CREATE_TABLE,
                        List.of("CREATE TABLE gc_ct (id INT)"),
                        createTable("gc-ct", "gc_ct", StdSqlType.VARCHAR)),
                new GuardConflict(ChangeTypes.ADD_COLUMN,
                        List.of("CREATE TABLE gc_ac (id INT, c1 INT)"),
                        addColumn("gc-ac", "gc_ac", "c1")),
                new GuardConflict(ChangeTypes.CREATE_INDEX,
                        List.of("CREATE TABLE gc_ci (id INT)", "CREATE INDEX idx_gc_ci ON gc_ci (id)"),
                        createIndex("gc-ci", "idx_gc_ci", "gc_ci")),
                new GuardConflict(ChangeTypes.CREATE_VIEW,
                        List.of("CREATE VIEW v_gc AS SELECT 1 AS x"),
                        createView("gc-cv", "v_gc")),
                new GuardConflict(ChangeTypes.RENAME_TABLE,
                        List.of("CREATE TABLE gc_rt_old (id INT)", "CREATE TABLE gc_rt_new (id INT)"),
                        renameTable("gc-rt", "gc_rt_old", "gc_rt_new")),
                new GuardConflict(ChangeTypes.RENAME_COLUMN,
                        List.of("CREATE TABLE gc_rc (old_col INT, new_col INT)"),
                        renameColumn("gc-rc", "gc_rc", "old_col", "new_col")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("conflictCases")
    void testConflictCapableGuardsFailTypedWithZeroBusinessDdl(GuardConflict row) {
        for (String sql : row.setup()) {
            executeSql(sql);
        }
        List<SQL> executed = new ArrayList<>();

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(recordingTemplate(executed), migration(row.change()))));

        assertEquals(ERR_DB_MIGRATION_GUARD_CONFLICT.getErrorCode(), error.getErrorCode(), row.type());
        assertEquals(row.change().getId(), error.getParam(ARG_CHANGE_ID));
        assertNotNull(error.getParam(ARG_EXPECTED), "the conflict reports what was expected");
        assertNotNull(error.getParam(ARG_ACTUAL), "the conflict reports what was found");
        NopDbMigrationHistory history = ledger.loadHistory(VERSION);
        assertEquals(LedgerStates.FAILED, history.getState());
        List<NopDbMigrationChange> changes = ledger.loadChanges(VERSION, history.getAttempt());
        assertEquals(1, changes.size());
        assertEquals(LedgerStates.FAILED, changes.get(0).getState());
        assertTrue(executed.isEmpty(),
                row.type() + ": the conflicting change executes no business statement");
    }

    // ------------------------------------------------------------------
    // guard negatives: the drop guards have no CONFLICT branch by design
    // ------------------------------------------------------------------

    private record DropGuard(String type, List<String> setup, DbChangeModel change) {
    }

    static Stream<DropGuard> dropGuardCases() {
        return Stream.of(
                new DropGuard(ChangeTypes.DROP_TABLE, List.of("CREATE TABLE dg_dt (id INT)"),
                        dropTable("dg-dt", "dg_dt")),
                new DropGuard(ChangeTypes.DROP_COLUMN, List.of("CREATE TABLE dg_dc (id INT, c1 INT)"),
                        dropColumn("dg-dc", "dg_dc", "c1")),
                new DropGuard(ChangeTypes.DROP_INDEX,
                        List.of("CREATE TABLE dg_di (id INT)", "CREATE INDEX idx_dg_di ON dg_di (id)"),
                        dropIndex("dg-di", "idx_dg_di", "dg_di")),
                new DropGuard(ChangeTypes.DROP_VIEW, List.of("CREATE VIEW v_dg AS SELECT 1 AS x"),
                        dropView("dg-dv", "v_dg")));
    }

    /**
     * design 04 §3.2 gives the drop guards only UNSATISFIED (object present) and
     * SATISFIED (already gone): there is no CONFLICT branch to fake.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("dropGuardCases")
    void testDropGuardsHaveNoConflictBranch(DropGuard row) {
        for (String sql : row.setup()) {
            executeSql(sql);
        }
        IMigrationChangeHandler handler = engine.getHandlerRegistry().get(row.type());
        GuardEvaluationContext guardContext = new GuardEvaluationContext(jdbcTemplate, QS, VERSION,
                row.change().getId(), row.type());

        GuardOutcome outcome = MigrationGuardEvaluator.evaluate(handler, row.change(), guardContext);

        assertNotNull(outcome);
        assertEquals(GuardResult.UNSATISFIED, outcome.getResult(),
                row.type() + ": the object exists, so the guard asks for the operation; it never conflicts");
    }

    // ------------------------------------------------------------------
    // guardKind=NONE: replayClass + reversibility instead of a fake CONFLICT
    // ------------------------------------------------------------------

    @Test
    void testNoneGuardTypesDeclareReplayClassAndReversibility() {
        Map<String, ReplayClass> replay = new LinkedHashMap<>();
        replay.put(ChangeTypes.ALTER_COLUMN, ReplayClass.TRANSACTIONAL_ONLY);
        replay.put(ChangeTypes.SQL, ReplayClass.MANUAL);
        replay.put(ChangeTypes.INSERT_DATA, ReplayClass.NON_REPLAYABLE);
        replay.put(ChangeTypes.UPDATE_DATA, ReplayClass.NON_REPLAYABLE);
        replay.put(ChangeTypes.DELETE_DATA, ReplayClass.NON_REPLAYABLE);
        replay.put(ChangeTypes.CUSTOM_CHANGE, ReplayClass.MANUAL);
        replay.put(ChangeTypes.SCRIPT, ReplayClass.MANUAL);
        replay.put(ChangeTypes.EQL, ReplayClass.NON_REPLAYABLE);
        replay.put(ChangeTypes.DB_TYPE_FILTER, ReplayClass.MANUAL);

        Map<String, Reversibility> reversibility = new LinkedHashMap<>();
        reversibility.put(ChangeTypes.ALTER_COLUMN, Reversibility.CONDITIONAL);
        reversibility.put(ChangeTypes.SQL, Reversibility.IMPOSSIBLE);
        reversibility.put(ChangeTypes.INSERT_DATA, Reversibility.CONDITIONAL);
        reversibility.put(ChangeTypes.UPDATE_DATA, Reversibility.CONDITIONAL);
        reversibility.put(ChangeTypes.DELETE_DATA, Reversibility.CONDITIONAL);
        reversibility.put(ChangeTypes.CUSTOM_CHANGE, Reversibility.IMPOSSIBLE);
        // WI23 Phase 2: the script is declared-reversible (compensate is its inverse)
        reversibility.put(ChangeTypes.SCRIPT, Reversibility.EXACT);
        reversibility.put(ChangeTypes.EQL, Reversibility.IMPOSSIBLE);
        reversibility.put(ChangeTypes.DB_TYPE_FILTER, Reversibility.IMPOSSIBLE);

        assertEquals(replay.keySet(), reversibility.keySet());
        for (Map.Entry<String, ReplayClass> entry : replay.entrySet()) {
            IMigrationChangeHandler handler = engine.getHandlerRegistry().get(entry.getKey());
            assertEquals(GuardKind.NONE, handler.getDeclarations().getGuardKind(), entry.getKey());
            assertEquals(entry.getValue(), handler.getDeclarations().getReplayClass(), entry.getKey());
            assertEquals(reversibility.get(entry.getKey()),
                    handler.getDeclarations().getReversibility(), entry.getKey());
        }
    }

    // ------------------------------------------------------------------
    // dialect N/A list (D15) and full 18-type coverage of the negative matrix
    // ------------------------------------------------------------------

    /**
     * The D15 N/A list with one reason per group; the union of this map, the
     * dialect negative rows and the types whose availability negative is EQL
     * must be exactly the eighteen change types.
     */
    private static Map<String, String> dialectNa() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(ChangeTypes.CREATE_TABLE,
                "dialect-conditional rendering (auto increment, comment) lives in the xlib"
                        + " templates and dialect capability bits, handed to WI16");
        map.put(ChangeTypes.ADD_COLUMN,
                "dialect-conditional rendering (auto increment, comment) lives in the xlib"
                        + " templates and dialect capability bits, handed to WI16");
        for (String type : List.of(ChangeTypes.DROP_TABLE, ChangeTypes.DROP_COLUMN,
                ChangeTypes.CREATE_INDEX, ChangeTypes.DROP_INDEX, ChangeTypes.CREATE_VIEW,
                ChangeTypes.DROP_VIEW)) {
            map.put(type, "one portable DDL statement (or an already implemented dialect shape):"
                    + " no unsupported dialect face in this work item");
        }
        for (String type : List.of(ChangeTypes.INSERT_DATA, ChangeTypes.UPDATE_DATA,
                ChangeTypes.DELETE_DATA)) {
            map.put(type, "pure DML: no dialect-unsupported face");
        }
        map.put(ChangeTypes.CUSTOM_CHANGE,
                "XPL runs arbitrary logic: the availability negative is a missing implementation,"
                        + " not a dialect");
        map.put(ChangeTypes.SCRIPT,
                "XPL runs arbitrary logic: the availability negative is a missing body,"
                        + " not a dialect");
        map.put(ChangeTypes.EQL,
                "the EQL runtime is unavailable on every dialect in this work item:"
                        + " the availability negative is the EQL-specific error");
        map.put(ChangeTypes.DB_TYPE_FILTER,
                "wrapper: a filter mismatch is a no-op with an explicit reason, not an unsupported dialect");
        map.put(ChangeTypes.LOAD_DATA,
                "CSV loading uses portable INSERT/DELETE SQL built through InsertDataHandler.escapeValue:"
                        + " no dialect-specific unsupported face");
        map.put(ChangeTypes.SQL_FILE,
                "SQL files execute their authored statements through the shared JDBC primitive:"
                        + " no dialect-specific unsupported face");
        return map;
    }

    @Test
    void testDialectNaListMatchesThePlanAndCoversAllTypes() {
        Map<String, String> na = dialectNa();
        Set<String> covered = new TreeSet<>(na.keySet());
        dialectNegatives().forEach(row -> covered.add(row.changeType()));
        covered.add(ChangeTypes.EQL);
        covered.add(ChangeTypes.CREATE_VIEW);
        covered.add(ChangeTypes.UPDATE_DATA);

        assertEquals(new TreeSet<>(ChangeTypes.ALL), covered,
                "every change type is either a dialect negative row, an EQL negative or a documented N/A");
        for (Map.Entry<String, String> entry : na.entrySet()) {
            assertFalse(entry.getValue().isBlank(), entry.getKey() + " must have a reason");
        }
    }

    @Test
    void testViewHandlersAreDdlSqlCreatorBackedAfterWi15Phase3() {
        for (String type : List.of(ChangeTypes.CREATE_VIEW, ChangeTypes.DROP_VIEW)) {
            DdlRendering rendering = engine.getHandlerRegistry().get(type).getDdlRendering();
            assertTrue(rendering.isApplicable(), type);
            // WI15 plan 2677 Phase 3: the view shell DDL is rendered through the
            // nop-orm input-model entries (xlib CreateView/DropView tags)
            assertFalse(rendering.isTransitional(),
                    type + ": the view shell is xlib-rendered after WI15 Phase 3");
            assertNull(rendering.getTargetTag(), type);
        }
    }

    // ------------------------------------------------------------------
    // end-to-end (a): a mixed executable migration
    // ------------------------------------------------------------------

    @Test
    void testMixedGuardedAndNonReplayableMigrationSucceedsEndToEnd() {
        DbMigrationModel migration = migration(
                createTable("e2e-ct", "e2e_mixed_t", StdSqlType.INTEGER),
                insert("e2e-in", "e2e_mixed_t"),
                addColumn("e2e-ac", "e2e_mixed_t", "email"));

        MigrationResult result = engine.migrate(context(jdbcTemplate, migration));

        assertEquals(1, result.getRecords().size());
        assertTrue(result.getRecords().get(0).isSuccess());
        NopDbMigrationHistory history = ledger.loadHistory(VERSION);
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        List<NopDbMigrationChange> changes = ledger.loadChanges(VERSION, history.getAttempt());
        assertEquals(3, changes.size());
        for (NopDbMigrationChange change : changes) {
            assertEquals(LedgerStates.SUCCEEDED, change.getState(), change.getChangeId());
        }
        assertTrue(tableExists("e2e_mixed_t"));
        assertEquals(1, countRows("e2e_mixed_t"));
        assertTrue(columnNames("e2e_mixed_t").contains("email"));
    }

    // ------------------------------------------------------------------
    // end-to-end (b): a migration with eql reaches a typed terminal state
    // ------------------------------------------------------------------

    @Test
    void testEqlAsFirstChangeLeavesHistoryFailedAndSkipsTheRest() {
        DbMigrationModel migration = migration(
                eql("e2e-eql-first"),
                createTable("e2e-after-first", "e2e_after_first_t", StdSqlType.INTEGER));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        // WI18 D4: the eql change is rejected at plan time without an ORM runtime
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
        NopDbMigrationHistory history = ledger.loadHistory(VERSION);
        assertEquals(LedgerStates.FAILED, history.getState(), "eql first: no successful prefix");
        assertEquals(Arrays.asList(LedgerStates.FAILED, LedgerStates.SKIPPED),
                changeStates(history.getAttempt()));
        assertFalse(tableExists("e2e_after_first_t"), "no later DDL executes");
    }

    @Test
    void testEqlAfterSuccessfulPrefixLeavesHistoryDirtyAndSkipsTheRest() {
        DbMigrationModel migration = migration(
                createTable("e2e-prefix", "e2e_prefix_t", StdSqlType.INTEGER),
                eql("e2e-eql-second"),
                createTable("e2e-after-second", "e2e_after_second_t", StdSqlType.INTEGER));

        NopException error = assertThrows(NopException.class, () -> engine.migrate(context(migration)));

        // WI18 D4: the eql change is rejected at plan time without an ORM runtime
        assertEquals(ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE.getErrorCode(), error.getErrorCode());
        NopDbMigrationHistory history = ledger.loadHistory(VERSION);
        assertEquals(LedgerStates.DIRTY, history.getState(), "a successful prefix means DIRTY");
        assertEquals(Arrays.asList(LedgerStates.SUCCEEDED, LedgerStates.FAILED, LedgerStates.SKIPPED),
                changeStates(history.getAttempt()));
        assertTrue(tableExists("e2e_prefix_t"));
        assertFalse(tableExists("e2e_after_second_t"), "no later DDL executes");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private DbMigrationModel load(String path) {
        return scanner.loadMigration(VirtualFileSystem.instance().getResource(path));
    }

    private MigrationRenderer renderer(IDialect dialect) {
        MigrationContext context = new MigrationContext();
        context.setDialect(dialect);
        context.setParseMode(MigrationParseMode.STRICT);
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        return new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
    }

    private NopException migrateFails(DbMigrationModel migration) {
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(jdbcTemplate, migration)));
        NopDbMigrationHistory history = ledger.loadHistory(migration.getVersion());
        assertNotNull(history);
        assertEquals(LedgerStates.FAILED, history.getState());
        return error;
    }

    private List<String> changeStates(int attempt) {
        List<String> states = new ArrayList<>();
        for (NopDbMigrationChange change : ledger.loadChanges(VERSION, attempt)) {
            states.add(change.getState());
        }
        return states;
    }

    private MigrationContext context(DbMigrationModel migration) {
        return context(jdbcTemplate, migration);
    }

    private MigrationContext context(IJdbcTemplate template, DbMigrationModel migration) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(template);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("negative-matrix");
        // the fixture pre-creates the object to exercise the negative path
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(List.of(migration)));
        return context;
    }

    private static DbMigrationModel migration(DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(VERSION);
        migration.setDescription("phase 4 negative matrix");
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private IJdbcTemplate recordingTemplate(List<SQL> executed) {
        return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                    if ("executeUpdate".equals(method.getName()) && args != null && args.length == 1
                            && args[0] instanceof SQL) {
                        SQL sql = (SQL) args[0];
                        if (sql.getName() != null && BUSINESS_STATEMENT_NAMES.contains(sql.getName())) {
                            executed.add(sql);
                        }
                    }
                    return invoke(method, args);
                });
    }

    private Object invoke(java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(jdbcTemplate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private String singleValue(String sql) {
        Object value = jdbcTemplate.findFirst(SQL.begin().append(sql).end());
        return value == null ? null : value.toString();
    }

    private List<String> columnNames(String tableName) {
        List<String> names = new ArrayList<>();
        for (io.nop.dataset.IDataFieldMeta field : jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas()) {
            names.add(field.getFieldName().toLowerCase());
        }
        return names;
    }

    private static ColumnDefinition column(String name, StdSqlType type) {
        ColumnDefinition column = new ColumnDefinition();
        column.setName(name);
        column.setType(type);
        return column;
    }

    private static CreateTableChange createTable(String id, String tableName, StdSqlType type) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_TABLE);
        change.setName(tableName);
        change.setColumns(List.of(column("id", type)));
        return change;
    }

    private static InsertDataChange insert(String id, String tableName) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType(ChangeTypes.INSERT_DATA);
        change.setTableName(tableName);
        InsertColumnModel column = new InsertColumnModel();
        column.setName("id");
        column.setValueNumeric(1);
        change.setColumns(List.of(column));
        return change;
    }

    private static AddColumnChange addColumn(String id, String tableName, String columnName) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.ADD_COLUMN);
        change.setTableName(tableName);
        change.setColumns(List.of(column(columnName, StdSqlType.VARCHAR)));
        return change;
    }

    private static CreateIndexChange createIndex(String id, String indexName, String tableName) {
        CreateIndexChange change = new CreateIndexChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_INDEX);
        change.setName(indexName);
        change.setTableName(tableName);
        change.setColumnNames(Set.of("id"));
        return change;
    }

    private static DropIndexChange dropIndex(String id, String indexName, String tableName) {
        DropIndexChange change = new DropIndexChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_INDEX);
        change.setName(indexName);
        change.setTableName(tableName);
        return change;
    }

    private static CreateViewChange createView(String id, String viewName) {
        CreateViewChange change = new CreateViewChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName(viewName);
        change.setSelectSql("SELECT 1 AS x");
        return change;
    }

    private static DropViewChange dropView(String id, String viewName) {
        DropViewChange change = new DropViewChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_VIEW);
        change.setName(viewName);
        return change;
    }

    private static DropTableChange dropTable(String id, String tableName) {
        DropTableChange change = new DropTableChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_TABLE);
        change.setName(tableName);
        return change;
    }

    private static DropColumnChange dropColumn(String id, String tableName, String columnName) {
        DropColumnChange change = new DropColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.DROP_COLUMN);
        change.setTableName(tableName);
        change.setColumnName(columnName);
        return change;
    }

    private static RenameTableChange renameTable(String id, String oldName, String newName) {
        RenameTableChange change = new RenameTableChange();
        change.setId(id);
        change.setType(ChangeTypes.RENAME_TABLE);
        change.setOldTableName(oldName);
        change.setNewTableName(newName);
        return change;
    }

    private static RenameColumnChange renameColumn(String id, String tableName, String columnName,
                                                   String newColumnName) {
        RenameColumnChange change = new RenameColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.RENAME_COLUMN);
        change.setTableName(tableName);
        change.setColumnName(columnName);
        change.setNewColumnName(newColumnName);
        return change;
    }

    private static EqlChange eql(String id) {
        EqlChange change = new EqlChange();
        change.setId(id);
        change.setType(ChangeTypes.EQL);
        change.setBody("update e2e_eql_t set name = 'x' where id = 1");
        return change;
    }
}
