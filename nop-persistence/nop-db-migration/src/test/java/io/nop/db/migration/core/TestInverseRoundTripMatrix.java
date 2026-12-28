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
import io.nop.core.lang.eval.IEvalAction;
import io.nop.core.lang.sql.SQL;
import io.nop.core.reflect.IClassModel;
import io.nop.core.reflect.ReflectionManager;
import io.nop.api.core.util.SourceLocation;
import io.nop.db.migration.model.ScriptChange;
import io.nop.xlang.api.XLang;
import io.nop.xlang.api.XLangCompileTool;
import io.nop.xlang.ast.definition.ImportClassDefinition;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dataset.IDataFieldMeta;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameColumnChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.UpdateDataChange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round-trip matrix of the inverse registry (plan Phase 4): every change class whose
 * inverse can be generated is applied, rolled back through the public command, and the
 * schema is compared for equivalence.
 *
 * <h2 <b> <strong>Equivalence criteria per class</strong> (observable vs not)</h2>
 *
 * <pre>
 * class                          observable (asserted)                      not observable (not covered)
 * renameTable / renameColumn     existsTable / existsColumn, field names    nullable, default, size/len,
 *                                and the native type text of getTableMeta   precision/scale, comment, PK mark,
 *                                                                           index/view/FK definitions
 * createIndex / dropIndex        existsIndex                                index definition (columns, unique)
 * createView / dropView          existsView                                 view definition
 * createTable / dropTable        existsTable + field names + native type   constraints, defaults, comments
 * addColumn / dropColumn         existsColumn + field type                  nullable/default/comment of the column
 * alterColumn                    field StdSqlType + native type text        size, precision/scale, nullable,
 *                                                                           default, comment, PK mark
 * insertData/updateData/         the row values themselves (full row read)   column storage details beyond the
 * deleteData                     (the data is the observable aspect)          ORM-declared scalar types
 * </pre>
 *
 * <p>The unobservable aspects are <b>explicitly not covered</b> by this work item: they can
 * only be read through the {@code ISchemaMetaProvider} SPI, which belongs to WI19. A test in
 * this class therefore never claims to prove them.</p>
 *
 * <p><b>H2 boundary</b>: H2 commits DDL implicitly, so this class never claims DDL transaction
 * rollback. It only asserts the resulting structure and ledger state; the real-database
 * matrix is WI17.</p>
 *
 * <p>The native type text is the {@link io.nop.dao.dialect.IDialect} rendering of the
 * {@link StdSqlType} read from {@code IDataSetMeta} (with unknown precision/scale), not just
 * the {@code StdSqlType} enum: two columns are equivalent only when the rendered text is
 * equal too.</p>
 *
 * <p>{@code insertData} / {@code updateData} / {@code deleteData} run the full apply
 * command: since WI18 Phase 2 the strict {@code <where>} of the data changes is compiled
 * by the EQL data plane, so their round trips cover the real forward apply (including the
 * before-image capture of the apply loop) and the real public rollback command.</p>
 */
class TestInverseRoundTripMatrix extends BeforeImageTestSupport {

    /**
     * The change classes proven by a round trip in this class. The five {@code IMPOSSIBLE}
     * classes plus {@code dropColumn}/{@code dropIndex}/{@code dropView} (they need the WI19
     * SPI or an explicit rollback) are covered by the rejection matrix instead.
     */
    private static final Map<String, String> ROUND_TRIP_TEST_BY_TYPE = new LinkedHashMap<>();

    static {
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.CREATE_TABLE, "testRoundTripCreateTable");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.RENAME_TABLE, "testRoundTripRenameTable");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.RENAME_COLUMN, "testRoundTripRenameColumn");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.ADD_COLUMN, "testRoundTripAddColumn");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.ALTER_COLUMN, "testRoundTripAlterColumnType");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.CREATE_INDEX, "testRoundTripCreateIndex");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.CREATE_VIEW, "testRoundTripCreateView");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.INSERT_DATA, "testRoundTripInsertData");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.UPDATE_DATA, "testRoundTripUpdateDataPrimaryKeyChange");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.DELETE_DATA, "testRoundTripDeleteData");
        // WI23 Phase 2: the declared-reversible script round-trips through <compensate>
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.SCRIPT, "testRoundTripScript");
        ROUND_TRIP_TEST_BY_TYPE.put(ChangeTypes.LOAD_DATA, "testRoundTripLoadData");
    }

    // ------------------------------------------------------------------
    // structural round trips (apply -> rollback -> equivalent schema)
    // ------------------------------------------------------------------

    @Test
    void testRoundTripCreateTable() {
        DbMigrationModel migration = migration("1.0.0", changes(createTable("c0", "rt_ct", "id", StdSqlType.INTEGER)));

        List<String> before = snapshot("rt_ct", null, null);
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(jdbcTemplate.existsTable(QS, "rt_ct"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                allowDestructive(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_ct", null, null), "createTable -> dropTable restores the schema");
        assertRolledBack("1.0.0", "dropTable");
    }

    @Test
    void testRoundTripRenameTable() {
        executeSql("CREATE TABLE rt_ren_old (id INTEGER, name VARCHAR(20))");
        DbMigrationModel migration = migration("1.0.0", changes(renameTable("c0", "rt_ren_old", "rt_ren_new")));

        List<String> before = snapshot("rt_ren_old", null, null);
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(jdbcTemplate.existsTable(QS, "rt_ren_new"));
        assertFalse(jdbcTemplate.existsTable(QS, "rt_ren_old"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_ren_old", null, null),
                "renameTable -> renameTable swapped restores the table name and columns");
        assertFalse(jdbcTemplate.existsTable(QS, "rt_ren_new"));
        assertRolledBack("1.0.0", "renameTable");
    }

    @Test
    void testRoundTripRenameColumn() {
        executeSql("CREATE TABLE rt_col (id INTEGER, old_col VARCHAR(20))");
        DbMigrationModel migration = migration("1.0.0", changes(renameColumn("c0", "rt_col", "old_col", "new_col")));

        List<String> before = snapshot("rt_col", null, null);
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(columnNames("rt_col").contains("new_col"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_col", null, null),
                "renameColumn -> renameColumn swapped restores the column name");
        assertRolledBack("1.0.0", "renameColumn");
    }

    @Test
    void testRoundTripCreateIndex() {
        executeSql("CREATE TABLE rt_idx (id INTEGER, name VARCHAR(20))");
        DbMigrationModel migration = migration("1.0.0", changes(createIndex("c0", "rt_idx", "idx_rt_idx_name", "name")));

        List<String> before = snapshot("rt_idx", "idx_rt_idx_name", null);
        assertFalse(jdbcTemplate.existsIndex(QS, null, "rt_idx", "idx_rt_idx_name"));
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(jdbcTemplate.existsIndex(QS, null, "rt_idx", "idx_rt_idx_name"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_idx", "idx_rt_idx_name", null),
                "createIndex -> dropIndex restores the absence of the index");
        assertRolledBack("1.0.0", "dropIndex");
    }

    @Test
    void testRoundTripCreateView() {
        executeSql("CREATE TABLE rt_view_base (id INTEGER)");
        DbMigrationModel migration = migration("1.0.0",
                changes(createView("c0", "rt_view", "SELECT id FROM rt_view_base")));

        List<String> before = snapshot("rt_view_base", null, "rt_view");
        assertFalse(jdbcTemplate.existsView(QS, null, "rt_view"));
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(jdbcTemplate.existsView(QS, null, "rt_view"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_view_base", null, "rt_view"),
                "createView -> dropView restores the absence of the view");
        assertRolledBack("1.0.0", "dropView");
    }

    @Test
    void testRoundTripAddColumn() {
        executeSql("CREATE TABLE rt_ac (id INTEGER)");
        DbMigrationModel migration = migration("1.0.0", changes(addColumn("c0", "rt_ac", "email", StdSqlType.VARCHAR)));

        List<String> before = snapshot("rt_ac", null, null);
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(columnNames("rt_ac").contains("email"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                allowDestructive(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_ac", null, null),
                "addColumn -> dropColumn restores the original columns");
        assertRolledBack("1.0.0", "dropColumn");
    }

    @Test
    void testRoundTripAlterColumnType() {
        executeSql("CREATE TABLE rt_alt (id INTEGER, amount INTEGER)");
        executeSql("INSERT INTO rt_alt (id, amount) VALUES (1, 42)");
        DbMigrationModel migration = migration("1.0.0",
                changes(alterColumnType("c0", "rt_alt", "amount", StdSqlType.BIGINT)));

        List<String> before = snapshot("rt_alt", null, null);
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertEquals("BIGINT", columnSqlType("rt_alt", "amount"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(before, snapshot("rt_alt", null, null),
                "alterColumn -> alterColumn(old type from the before-image) restores the native type text");
        assertEquals(Integer.valueOf(42), singleInt("SELECT amount FROM rt_alt WHERE id = 1"));
        assertRolledBack("1.0.0", "alterColumn");
    }

    // ------------------------------------------------------------------
    // data round trips
    // ------------------------------------------------------------------

    @Test
    void testRoundTripInsertData() {
        DbMigrationModel migration = migration("1.0.0",
                changes(insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice")));

        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertEquals(1, countCustomers());

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(0, countCustomers(), "insertData -> deleteData (by captured PK) removes the row");
        assertRolledBack("1.0.0", "deleteData");
    }

    @Test
    void testRoundTripUpdateDataPrimaryKeyChange() {
        insertCustomer(1L, "SENTINEL-OLD", "10.50", "2026-01-02T03:04:05", "note");
        UpdateDataChange change = updateData("c0", BIZ_TABLE, "id = 1", "id", 2L, "name", "SENTINEL-NEW");
        DbMigrationModel migration = migration("1.0.0", changes(change));

        // WI18 Phase 2: the full apply command runs, the strict EQL predicate
        // ("id = 1" as entity property names) is compiled and the before-image
        // is captured by the real apply-loop hook
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertEquals("SENTINEL-NEW", customerName(2L),
                "the strict EQL predicate matched the row and the forward apply ran");
        int applyAttempt = store.loadHistory(VERSION).getAttempt();
        assertEquals("CAPTURED", store.loadBeforeImageHeader("1.0.0", applyAttempt, "c0")
                .getBeforeImageStatus());

        List<SQL> executed = new ArrayList<>();
        MigrationContext rollbackContext = newContext(List.of(migration));
        rollbackContext.setJdbcTemplate(recordingSqlTemplate(executed));

        assertTrue(engine.rollback(RollbackSelection.last(), rollbackContext).isSuccess());

        // predicate uses the new PK, SET restores the old PK and the old values
        SQL inverse = singleDataInverse(executed, "UPDATE", "BIZ_CUSTOMER");
        assertEquals("UPDATE biz_customer SET ID = ?, NAME = ? WHERE ID = ?", inverse.getText());
        assertEquals(Arrays.asList(1L, "SENTINEL-OLD", 2L), inverse.getParams(),
                "params are bound in order: old PK in SET, old name, new PK in the predicate");
        assertNoDataLiteral(inverse.getText(), "SENTINEL-OLD", "SENTINEL-NEW");

        assertEquals("SENTINEL-OLD", customerName(1L), "the row is back at the old primary key");
        assertEquals(1, countCustomers());
        assertEquals(Integer.valueOf(0), singleInt("SELECT COUNT(*) FROM biz_customer WHERE ID = 2"),
                "no row is left at the new primary key");
        assertRolledBack("1.0.0", "updateData");
    }

    @Test
    void testRoundTripDeleteData() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DeleteDataChange change = deleteData("c0", BIZ_TABLE, "id = 1");
        DbMigrationModel migration = migration("1.0.0", changes(change));

        // WI18 Phase 2: the full apply command runs, the strict EQL predicate is compiled
        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertEquals(0, countCustomers(), "the strict EQL predicate deleted the row");
        int applyAttempt = store.loadHistory(VERSION).getAttempt();
        assertEquals("CAPTURED", store.loadBeforeImageHeader("1.0.0", applyAttempt, "c0")
                .getBeforeImageStatus());

        List<SQL> executed = new ArrayList<>();
        MigrationContext rollbackContext = newContext(List.of(migration));
        rollbackContext.setJdbcTemplate(recordingSqlTemplate(executed));

        assertTrue(engine.rollback(RollbackSelection.last(), rollbackContext).isSuccess());

        SQL inverse = singleDataInverse(executed, "INSERT INTO", "BIZ_CUSTOMER");
        assertTrue(inverse.getText().contains("?"), inverse.getText());
        assertNoDataLiteral(inverse.getText(), "Alice", "note");
        assertEquals(Arrays.asList(1L, "Alice", new java.math.BigDecimal("10.50"),
                        java.time.LocalDateTime.parse("2026-01-02T03:04:05"), "note"),
                inverse.getParams(), "every column value is a bound parameter, in column order");

        assertEquals("Alice", customerName(1L), "deleteData -> insertData restores the whole row");
        assertEquals(1, countCustomers());
        assertRolledBack("1.0.0", "insertData");
    }

    /**
     * WI23 Phase 2: the declared-reversible script round-trips through its
     * {@code <compensate>} body — the generated {@code inv:<id>} script is the inverse.
     */
    @Test
    void testRoundTripScript() {
        ScriptChange change = new ScriptChange();
        change.setId("c0");
        change.setType(ChangeTypes.SCRIPT);
        change.setBody(compileXpl("sdk.getJdbcTemplate().executeUpdate("
                + "SQL.begin().name('rt-script').sql('CREATE TABLE rt_script (id INT)').end())"));
        change.setCompensate(compileXpl("sdk.getJdbcTemplate().executeUpdate("
                + "SQL.begin().name('rt-script').sql('DROP TABLE rt_script').end())"));
        DbMigrationModel migration = migration("1.0.0", changes(change));

        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertTrue(jdbcTemplate.existsTable(QS, "rt_script"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertFalse(jdbcTemplate.existsTable(QS, "rt_script"),
                "script -> compensate restores the schema");
        assertRolledBack("1.0.0", "script");
    }

    /**
     * v3 WI1: loadData with a deleteKey round-trips through the generated delete
     * compensation: migrate loads the CSV rows, rollback removes exactly those rows.
     */
    @Test
    void testRoundTripLoadData() {
        executeSql("CREATE TABLE rt_load (id INTEGER PRIMARY KEY, name VARCHAR(50))");
        io.nop.db.migration.model.LoadDataChange load =
                new io.nop.db.migration.model.LoadDataChange();
        load.setId("c0");
        load.setType(ChangeTypes.LOAD_DATA);
        load.setTableName("rt_load");
        load.setFile("nop/db-migration/v3/rt-load-data.csv");
        load.setDeleteKey("id");
        io.nop.db.migration.model.LoadDataColumnModel idColumn =
                new io.nop.db.migration.model.LoadDataColumnModel();
        idColumn.setName("id");
        idColumn.setType(io.nop.db.migration.LoadDataColumnType.NUMERIC);
        io.nop.db.migration.model.LoadDataColumnModel nameColumn =
                new io.nop.db.migration.model.LoadDataColumnModel();
        nameColumn.setName("name");
        nameColumn.setType(io.nop.db.migration.LoadDataColumnType.STRING);
        load.setColumns(List.of(idColumn, nameColumn));
        DbMigrationModel migration = migration("1.0.0", changes(load));

        assertTrue(engine.migrate(newContext(List.of(migration))).isSuccess());
        assertEquals(2, countRows("rt_load"));

        assertTrue(engine.rollback(RollbackSelection.last(),
                newContext(List.of(migration))).isSuccess());

        assertEquals(0, countRows("rt_load"), "loadData -> delete compensation removes the loaded rows");
        assertRolledBack("1.0.0", ChangeTypes.LOAD_DATA);
    }

    // ------------------------------------------------------------------
    // coverage of the matrix
    // ------------------------------------------------------------------

    @Test
    void testEveryRoundTrippableClassHasARoundTripTest() throws Exception {
        for (Map.Entry<String, String> entry : ROUND_TRIP_TEST_BY_TYPE.entrySet()) {
            IMigrationChangeHandler handler = engine.getHandlerRegistry().get(entry.getKey());
            assertNotNull(handler, entry.getKey());
            assertNotNull(handler.getInverseGenerator(),
                    entry.getKey() + " is listed as round-trippable but has no inverse generator");
            assertNotNull(TestInverseRoundTripMatrix.class.getDeclaredMethod(entry.getValue()),
                    entry.getKey() + " has no round-trip test " + entry.getValue());
        }
        // every generatable public type is either round-tripped or rejected with a typed reason
        List<String> covered = new ArrayList<>(ROUND_TRIP_TEST_BY_TYPE.keySet());
        covered.addAll(REJECTED_TYPES);
        for (String changeType : ChangeTypes.ALL) {
            IMigrationChangeHandler handler = engine.getHandlerRegistry().get(changeType);
            if (handler.getInverseGenerator() != null) {
                assertTrue(covered.contains(changeType),
                        changeType + ": a generatable class needs a round-trip or a documented rejection");
            } else {
                assertFalse(ROUND_TRIP_TEST_BY_TYPE.containsKey(changeType),
                        changeType + " can not be round-tripped without a generator");
            }
        }
    }

    // ------------------------------------------------------------------
    // irreversible rejection matrix
    // ------------------------------------------------------------------

    /** The seven classes the plan names, plus the two remaining {@code IMPOSSIBLE} types. */
    private static final List<String> REJECTED_TYPES = List.of(
            ChangeTypes.DROP_TABLE, ChangeTypes.DROP_COLUMN, ChangeTypes.DROP_INDEX,
            ChangeTypes.DROP_VIEW, ChangeTypes.SQL, ChangeTypes.CUSTOM_CHANGE,
            ChangeTypes.EQL, ChangeTypes.DB_TYPE_FILTER);

    static Stream<Arguments> irreversibleChanges() {
        return Stream.of(
                Arguments.of(ChangeTypes.DROP_TABLE, dropTableModel()),
                Arguments.of(ChangeTypes.DROP_COLUMN, dropColumnModel()),
                Arguments.of(ChangeTypes.DROP_INDEX, dropIndexModel()),
                Arguments.of(ChangeTypes.DROP_VIEW, dropViewModel()),
                Arguments.of(ChangeTypes.SQL, sqlModel()),
                Arguments.of(ChangeTypes.CUSTOM_CHANGE, customChangeModel()),
                Arguments.of(ChangeTypes.EQL, eqlModel()),
                Arguments.of(ChangeTypes.DB_TYPE_FILTER, dbTypeFilterModel()));
    }

    /**
     * The reason token of each rejection: a missing inverse source for handlers that declare
     * {@code IMPOSSIBLE}, the inverse-registry reason for handlers whose generator refuses
     * because the evidence (WI19 SPI, before-image structure) does not exist.
     */
    private static final Map<String, String> EXPECTED_REASON = Map.of(
            ChangeTypes.DROP_TABLE, "INVERSE_SOURCE_MISSING",
            ChangeTypes.DROP_COLUMN, "INVERSE_REGISTRY_UNAVAILABLE",
            ChangeTypes.DROP_INDEX, "INVERSE_REGISTRY_UNAVAILABLE",
            ChangeTypes.DROP_VIEW, "INVERSE_REGISTRY_UNAVAILABLE",
            ChangeTypes.SQL, "INVERSE_SOURCE_MISSING",
            ChangeTypes.CUSTOM_CHANGE, "INVERSE_SOURCE_MISSING",
            ChangeTypes.EQL, "INVERSE_SOURCE_MISSING",
            ChangeTypes.DB_TYPE_FILTER, "INVERSE_SOURCE_MISSING");

    @ParameterizedTest(name = "{0}")
    @MethodSource("irreversibleChanges")
    void testIrreversibleChangeIsRejectedWithChangeIdAndReason(String changeType, DbChangeModel change) {
        DbMigrationModel migration = migration("1.0.0", changes(change));
        MigrationContext context = newContext(List.of(migration));
        context.setSqlEscapeHatchPolicy(io.nop.db.migration.SqlEscapeHatchPolicy.ALLOW);
        int applyAttempt = seedSucceededApply(migration, List.of(change), context);

        NopException error = assertThrows(NopException.class,
                () -> engine.rollback(RollbackSelection.last(), context));

        assertEquals(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE.getErrorCode(), error.getErrorCode());
        String detail = String.valueOf(error.getParam(ARG_DETAIL));
        assertTrue(detail.contains(EXPECTED_REASON.get(changeType)),
                changeType + ": " + detail);
        assertTrue(detail.contains(change.getId()), "the rejection names the change: " + detail);
        assertTrue(store.loadChangesByApplyAttempt("1.0.0", applyAttempt,
                LedgerRunKind.ROLLBACK.name()).isEmpty(), "zero inverse rows are written");
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState(),
                "the rejected command writes no history state");
    }

    // ------------------------------------------------------------------
    // ledger helpers
    // ------------------------------------------------------------------

    /**
     * Writes the ledger evidence of a successful apply (history {@code SUCCEEDED}, one
     * {@code SUCCEEDED} forward row per change, and the real before-image capture) without
     * running the forward command. It is used only where the forward data plane can not
     * execute yet (WI18); the rollback under test is the real public command.
     */
    private int seedSucceededApply(DbMigrationModel migration, List<DbChangeModel> changes,
                                   MigrationContext context) {
        String version = migration.getVersion();
        seedHistory(migration);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("installedBy", "roundtrip-test");
        metadata.put("installedOn", LocalDateTime.now());
        int attempt = store.beginApply(version, LedgerStates.PENDING, 0, false, metadata);
        MigrationCommandSession session = newSession(context);
        List<MigrationEngine.PreparedChange> prepared = engine.prepareChanges(version, changes);
        for (int i = 0; i < changes.size(); i++) {
            NopDbMigrationChange row = engine.newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, prepared.get(i), LedgerStates.RUNNING);
            store.insertChange(row);
            new BeforeImageCapturer(context, session, engine.getHandlerRegistry())
                    .captureAndStore(store, row, changes.get(i), version, i);
            store.finishChange(row, LedgerStates.SUCCEEDED, 0L, null, null);
        }
        store.finishApply(version, attempt, LedgerStates.SUCCEEDED, 0L, null, null);
        return attempt;
    }

    private void seedHistory(DbMigrationModel migration) {
        io.nop.db.migration.entity.NopDbMigrationHistory seed = store.getLedgerModel().newHistoryEntity();
        seed.setVersion(migration.getVersion());
        seed.setState(LedgerStates.PENDING);
        seed.setAttempt(0);
        seed.setApplyAttempt(0);
        seed.setInstalledOn(LocalDateTime.now());
        store.insertHistoryIfAbsent(seed);
    }

    private void assertRolledBack(String version, String expectedInverseType) {
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory(version).getState());
        int rollbackAttempt = store.loadHistory(version).getAttempt();
        List<NopDbMigrationChange> inverseRows = new ArrayList<>();
        for (NopDbMigrationChange row : store.loadChangesByApplyAttempt(version, 1,
                LedgerRunKind.ROLLBACK.name())) {
            inverseRows.add(row);
        }
        assertFalse(inverseRows.isEmpty(), "the rollback ran at least one inverse");
        for (NopDbMigrationChange inverse : inverseRows) {
            assertEquals(LedgerStates.SUCCEEDED, inverse.getState());
            assertEquals(Integer.valueOf(rollbackAttempt), inverse.getAttempt());
            assertEquals(Integer.valueOf(1), inverse.getApplyAttempt());
        }
        assertEquals(expectedInverseType, inverseRows.get(0).getChangeType(),
                "the ledger keeps the declared public inverse token");
        for (NopDbMigrationChange forward : store.loadChanges(version, 1)) {
            if (!LedgerRunKind.APPLY.name().equals(forward.getRunKind())) {
                continue;
            }
            assertEquals(LedgerStates.COMPENSATED, forward.getState(), forward.getChangeId());
            assertEquals(Integer.valueOf(rollbackAttempt), forward.getCompensatedByAttempt());
            assertEquals(Integer.valueOf(1), forward.getApplyAttempt(),
                    "the forward attempt is never overwritten");
        }
    }

    // ------------------------------------------------------------------
    // observable schema snapshot
    // ------------------------------------------------------------------

    /**
     * The observable schema facts: table existence, field names, {@code StdSqlType} and the
     * native type text rendered by the dialect, index and view existence. It deliberately
     * contains nothing that needs the WI19 SPI (nullable, default, size, precision/scale,
     * comment, PK mark, index/view/FK definitions).
     */
    private List<String> snapshot(String tableName, String indexName, String viewName) {
        List<String> facts = new ArrayList<>();
        boolean tableExists = jdbcTemplate.existsTable(QS, tableName);
        facts.add("table:" + tableName + "=" + tableExists);
        if (tableExists) {
            for (IDataFieldMeta field : jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas()) {
                facts.add("column:" + tableName + "."
                        + field.getFieldName().toLowerCase(Locale.ENGLISH)
                        + "=" + field.getStdSqlType() + "/" + nativeTypeText(field.getStdSqlType()));
            }
        }
        if (indexName != null) {
            facts.add("index:" + indexName + "="
                    + jdbcTemplate.existsIndex(QS, null, tableName, indexName));
        }
        if (viewName != null) {
            facts.add("view:" + viewName + "=" + jdbcTemplate.existsView(QS, null, viewName));
        }
        facts.sort(String::compareTo);
        return facts;
    }

    private String nativeTypeText(StdSqlType sqlType) {
        return dialect.stdToNativeSqlType(sqlType, -1, -1).toString();
    }

    private String columnSqlType(String tableName, String columnName) {
        for (IDataFieldMeta field : jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas()) {
            if (field.getFieldName().equalsIgnoreCase(columnName)) {
                return field.getStdSqlType().name();
            }
        }
        return null;
    }

    private List<String> columnNames(String tableName) {
        List<String> names = new ArrayList<>();
        for (IDataFieldMeta field : jdbcTemplate.getTableMeta(QS, tableName).getFieldMetas()) {
            names.add(field.getFieldName().toLowerCase(Locale.ENGLISH));
        }
        return names;
    }

    private Integer singleInt(String sql) {
        return jdbcTemplate.findFirst(SQL.begin().append(sql).end(),
                (record, rowNumber, columnIndex) -> record.getInt(0));
    }

    private String customerName(long id) {
        return jdbcTemplate.findFirst(SQL.begin()
                .sql("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = ?", id).end(),
                (record, rowNumber, columnIndex) -> record.getString(0));
    }

    // ------------------------------------------------------------------
    // SQL recording (parameter binding evidence)
    // ------------------------------------------------------------------

    /**
     * A delegating {@link IJdbcTemplate} that records the full {@link SQL} (text and bound
     * parameters) of every statement, so the test can assert the inverse is placeholders
     * plus ordered parameters instead of concatenated literals.
     */
    private IJdbcTemplate recordingSqlTemplate(List<SQL> statements) {
        return (IJdbcTemplate) Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(), new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (args != null && args.length > 0 && args[0] instanceof SQL
                            && ("executeUpdate".equals(method.getName())
                            || "executeQuery".equals(method.getName()))) {
                        statements.add((SQL) args[0]);
                    }
                    try {
                        return method.invoke(jdbcTemplate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private static SQL singleDataInverse(List<SQL> statements, String verb, String table) {
        List<SQL> matches = new ArrayList<>();
        for (SQL statement : statements) {
            String text = statement.getText().toUpperCase(Locale.ENGLISH);
            if (text.startsWith(verb + " " + table)) {
                matches.add(statement);
            }
        }
        assertEquals(1, matches.size(), "exactly one data inverse is executed: " + statements);
        return matches.get(0);
    }

    private static void assertNoDataLiteral(String sql, String... values) {
        for (String value : values) {
            assertFalse(sql.contains(value), "the inverse SQL carries no data literal: " + sql);
        }
    }

    // ------------------------------------------------------------------
    // migration model builders
    // ------------------------------------------------------------------

    private MigrationContext allowDestructive(List<DbMigrationModel> migrations) {
        MigrationContext context = newContext(migrations);
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private static CreateTableChange createTable(String id, String table, String column,
                                                 StdSqlType type) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_TABLE);
        change.setName(table);
        ColumnDefinition definition = new ColumnDefinition();
        definition.setName(column);
        definition.setType(type);
        definition.setPrimaryKey(true);
        definition.setNullable(false);
        change.setColumns(List.of(definition));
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

    private static RenameColumnChange renameColumn(String id, String table, String column,
                                                   String newColumn) {
        RenameColumnChange change = new RenameColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.RENAME_COLUMN);
        change.setTableName(table);
        change.setColumnName(column);
        change.setNewColumnName(newColumn);
        return change;
    }

    private static CreateIndexChange createIndex(String id, String table, String index,
                                                 String column) {
        CreateIndexChange change = new CreateIndexChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_INDEX);
        change.setTableName(table);
        change.setName(index);
        change.setColumnNames(new java.util.LinkedHashSet<>(List.of(column)));
        return change;
    }

    private static CreateViewChange createView(String id, String view, String selectSql) {
        CreateViewChange change = new CreateViewChange();
        change.setId(id);
        change.setType(ChangeTypes.CREATE_VIEW);
        change.setName(view);
        change.setSelectSql(selectSql);
        return change;
    }

    private static AddColumnChange addColumn(String id, String table, String column,
                                             StdSqlType type) {
        AddColumnChange change = new AddColumnChange();
        change.setId(id);
        change.setType(ChangeTypes.ADD_COLUMN);
        change.setTableName(table);
        ColumnDefinition definition = new ColumnDefinition();
        definition.setName(column);
        definition.setType(type);
        change.setColumns(List.of(definition));
        return change;
    }

    private static DropTableChange dropTableModel() {
        DropTableChange change = new DropTableChange();
        change.setId("f-dropTable");
        change.setType(ChangeTypes.DROP_TABLE);
        change.setName("rt_missing");
        return change;
    }

    private static DropColumnChange dropColumnModel() {
        DropColumnChange change = new DropColumnChange();
        change.setId("f-dropColumn");
        change.setType(ChangeTypes.DROP_COLUMN);
        change.setTableName(BIZ_TABLE);
        change.setColumnName("NOTE");
        return change;
    }

    private static DropIndexChange dropIndexModel() {
        DropIndexChange change = new DropIndexChange();
        change.setId("f-dropIndex");
        change.setType(ChangeTypes.DROP_INDEX);
        change.setTableName(BIZ_TABLE);
        change.setName("idx_missing");
        return change;
    }

    private static DropViewChange dropViewModel() {
        DropViewChange change = new DropViewChange();
        change.setId("f-dropView");
        change.setType(ChangeTypes.DROP_VIEW);
        change.setName("v_missing");
        return change;
    }

    private static SqlChange sqlModel() {
        SqlChange change = new SqlChange();
        change.setId("f-sql");
        change.setType(ChangeTypes.SQL);
        change.setReason("round-trip rejection matrix");
        change.setBody("SELECT 1");
        return change;
    }

    private static CustomChange customChangeModel() {
        CustomChange change = new CustomChange();
        change.setId("f-customChange");
        change.setType(ChangeTypes.CUSTOM_CHANGE);
        // the model only has to be identifiable for the rejection matrix: the inverse
        // resolution rejects it before any implementation could run
        change.setImplementation(null);
        return change;
    }

    private static EqlChange eqlModel() {
        EqlChange change = new EqlChange();
        change.setId("f-eql");
        change.setType(ChangeTypes.EQL);
        change.setBody("update biz_customer set name = 'x' where id = 1");
        return change;
    }

    private static DbTypeFilterChange dbTypeFilterModel() {
        DbTypeFilterChange change = new DbTypeFilterChange();
        change.setId("f-dbTypeFilter");
        change.setType(ChangeTypes.DB_TYPE_FILTER);
        change.setDbTypes(new java.util.LinkedHashSet<>(List.of("h2")));
        change.setChanges(List.of(sqlModel()));
        return change;
    }

    private static IEvalAction compileXpl(String source) {
        XLangCompileTool tool = XLang.newCompileTool().allowUnregisteredScopeVar(true);
        IClassModel sqlClass = ReflectionManager.instance().loadClassModel(SQL.class.getName());
        tool.getScope().addImportedClass("SQL", new ImportClassDefinition(sqlClass));
        return tool.compileFullExpr(SourceLocation.fromPath("round-trip-script-test.xpl"), source);
    }
}
