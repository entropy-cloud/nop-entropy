package io.nop.db.migration.precondition;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.IMigrationHistoryView;
import io.nop.db.migration.PreconditionExpect;
import io.nop.db.migration.core.MigrationCommandSession;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ChangeSetAppliedPrecondition;
import io.nop.db.migration.model.ColumnExistsPrecondition;
import io.nop.db.migration.model.DbmsPrecondition;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;
import io.nop.db.migration.model.RowCountPrecondition;
import io.nop.db.migration.model.SequenceExistsPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import io.nop.db.migration.model.TableIsEmptyPrecondition;
import io.nop.db.migration.model.ViewExistsPrecondition;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI12 Phase 4: the leaf checkers over the platform metadata/query seams.
 *
 * <p>Existence leaves delegate to {@code IJdbcTemplate.exists*}, count leaves build a
 * strict-identifier {@code SELECT COUNT(*)} with dialect escaping, {@code changeSetApplied}
 * reads only the read-only history view, and {@code dbms} uses the single
 * {@code DbTypeNames} normalization.</p>
 */
class TestPreconditionLeaves extends AbstractMigrationTestCase {

    private MigrationContext context() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        return context;
    }

    private static PreconditionEvaluationContext eval(MigrationContext migrationContext) {
        return PreconditionEvaluationContext.of(migrationContext);
    }

    private static PreconditionEvaluationContext eval(MigrationContext migrationContext,
                                                      IMigrationHistoryView historyView) {
        return new PreconditionEvaluationContext(migrationContext, null, historyView, null, null);
    }

    // ------------------------------------------------------------------
    // viewExists / sequenceExists
    // ------------------------------------------------------------------

    @Test
    void testViewExistsPositiveNegativeAndExpect() {
        executeSql("CREATE VIEW test_view AS SELECT 1 AS id");
        ViewExistsChecker checker = new ViewExistsChecker();

        ViewExistsPrecondition exists = new ViewExistsPrecondition();
        exists.setId("view-exists");
        exists.setViewName("test_view");
        assertTrue(checker.check(exists, eval(context())).isSatisfied());

        exists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertFalse(checker.check(exists, eval(context())).isSatisfied());

        ViewExistsPrecondition missing = new ViewExistsPrecondition();
        missing.setId("view-missing");
        missing.setViewName("missing_view");
        assertFalse(checker.check(missing, eval(context())).isSatisfied());

        missing.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(missing, eval(context())).isSatisfied());
    }

    @Test
    void testSequenceExistsPositiveNegativeAndExpect() {
        executeSql("CREATE SEQUENCE test_seq START WITH 1");
        SequenceExistsChecker checker = new SequenceExistsChecker();

        SequenceExistsPrecondition exists = new SequenceExistsPrecondition();
        exists.setId("seq-exists");
        exists.setSequenceName("test_seq");
        assertTrue(checker.check(exists, eval(context())).isSatisfied());

        exists.setExpect(PreconditionExpect.NOT_EXISTS);
        assertFalse(checker.check(exists, eval(context())).isSatisfied());

        SequenceExistsPrecondition missing = new SequenceExistsPrecondition();
        missing.setId("seq-missing");
        missing.setSequenceName("missing_seq");
        assertFalse(checker.check(missing, eval(context())).isSatisfied());

        missing.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(missing, eval(context())).isSatisfied());
    }

    @Test
    void testViewExistsUnsupportedDialectFailsTyped() {
        MigrationContext unsupported = new MigrationContext();
        unsupported.setJdbcTemplate(unsupportedJdbcTemplate("existsView"));
        unsupported.setDialect(dialect);
        unsupported.setQuerySpace("default");

        ViewExistsPrecondition precondition = new ViewExistsPrecondition();
        precondition.setId("view-unsupported");
        precondition.setViewName("any_view");

        NopException e = assertThrows(NopException.class,
                () -> new ViewExistsChecker().check(precondition, eval(unsupported)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), e.getErrorCode());
        assertEquals("existsView", e.getParam(DbMigrationErrors.ARG_CAPABILITY));
    }

    @Test
    void testSequenceExistsUnsupportedDialectFailsTyped() {
        MigrationContext unsupported = new MigrationContext();
        unsupported.setJdbcTemplate(unsupportedJdbcTemplate("existsSequence"));
        unsupported.setDialect(dialect);
        unsupported.setQuerySpace("default");

        SequenceExistsPrecondition precondition = new SequenceExistsPrecondition();
        precondition.setId("seq-unsupported");
        precondition.setSequenceName("any_seq");

        NopException e = assertThrows(NopException.class,
                () -> new SequenceExistsChecker().check(precondition, eval(unsupported)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode(), e.getErrorCode());
        assertEquals("existsSequence", e.getParam(DbMigrationErrors.ARG_CAPABILITY));
    }

    // ------------------------------------------------------------------
    // metadata leaves delegate to exists*, never to a raw query
    // ------------------------------------------------------------------

    @Test
    void testExistenceLeavesUseOnlyThePlatformExistsProbes() {
        executeSql("CREATE TABLE other_table (id INT PRIMARY KEY)");
        executeSql("CREATE TABLE test_table (id INT PRIMARY KEY, name VARCHAR(20), "
                + "CONSTRAINT fk_other FOREIGN KEY (id) REFERENCES other_table(id))");
        executeSql("CREATE VIEW test_view AS SELECT 1 AS id");
        executeSql("CREATE SEQUENCE test_seq START WITH 1");

        List<String> calls = new ArrayList<>();
        MigrationContext recording = new MigrationContext();
        recording.setJdbcTemplate(recordingJdbcTemplate(calls));
        recording.setDialect(dialect);
        recording.setQuerySpace("default");

        TableExistsPrecondition table = new TableExistsPrecondition();
        table.setId("t");
        table.setTableName("test_table");
        assertTrue(new TableExistsChecker().check(table, eval(recording)).isSatisfied());

        ColumnExistsPrecondition column = new ColumnExistsPrecondition();
        column.setId("c");
        column.setTableName("test_table");
        column.setColumnName("name");
        assertTrue(new ColumnExistsChecker().check(column, eval(recording)).isSatisfied());

        ForeignKeyExistsPrecondition foreignKey = new ForeignKeyExistsPrecondition();
        foreignKey.setId("fk");
        foreignKey.setTableName("test_table");
        foreignKey.setConstraintName("fk_other");
        assertTrue(new ForeignKeyExistsChecker().check(foreignKey, eval(recording)).isSatisfied());

        ViewExistsPrecondition view = new ViewExistsPrecondition();
        view.setId("v");
        view.setViewName("test_view");
        assertTrue(new ViewExistsChecker().check(view, eval(recording)).isSatisfied());

        SequenceExistsPrecondition sequence = new SequenceExistsPrecondition();
        sequence.setId("s");
        sequence.setSequenceName("test_seq");
        assertTrue(new SequenceExistsChecker().check(sequence, eval(recording)).isSatisfied());

        assertTrue(calls.contains("existsTable"), calls.toString());
        assertTrue(calls.contains("existsColumn"), calls.toString());
        assertTrue(calls.contains("existsForeignKey"), calls.toString());
        assertTrue(calls.contains("existsView"), calls.toString());
        assertTrue(calls.contains("existsSequence"), calls.toString());
        assertFalse(calls.contains("executeQuery"),
                "no hand-written metadata query remains: " + calls);
        assertFalse(calls.contains("runWithConnection"),
                "the checker never opens a raw connection: " + calls);
    }

    // ------------------------------------------------------------------
    // dbms
    // ------------------------------------------------------------------

    @Test
    void testDbmsMatchesNormalizedDialectNames() {
        DbmsChecker checker = new DbmsChecker();

        assertTrue(checker.check(dbms("dbms-h2", "h2"), eval(context())).isSatisfied());
        assertFalse(checker.check(dbms("dbms-mysql", "mysql"), eval(context())).isSatisfied());

        MigrationContext mssql = context();
        mssql.setDialect(dialectNamed("mssql"));
        assertTrue(checker.check(dbms("dbms-sqlserver", "sqlserver"), eval(mssql)).isSatisfied(),
                "sqlserver and mssql are the same family");

        MigrationContext mysql = context();
        mysql.setDialect(dialectNamed("MySQL"));
        assertTrue(checker.check(dbms("dbms-mysql-case", "mysql"), eval(mysql)).isSatisfied(),
                "the comparison is case-insensitive");
    }

    @Test
    void testDbmsExpectNegatesAndMissingDialectFailsTyped() {
        DbmsPrecondition precondition = dbms("dbms-negated", "mysql");
        precondition.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(new DbmsChecker().check(precondition, eval(context())).isSatisfied());

        MigrationContext noDialect = new MigrationContext();
        noDialect.setJdbcTemplate(jdbcTemplate);
        noDialect.setQuerySpace("default");
        NopException e = assertThrows(NopException.class,
                () -> new DbmsChecker().check(dbms("dbms-no-dialect", "h2"), eval(noDialect)));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE.getErrorCode(), e.getErrorCode());
    }

    private DbmsPrecondition dbms(String id, String... dbTypes) {
        DbmsPrecondition precondition = new DbmsPrecondition();
        precondition.setId(id);
        precondition.setDbTypes(new java.util.LinkedHashSet<>(List.of(dbTypes)));
        return precondition;
    }

    // ------------------------------------------------------------------
    // changeSetApplied
    // ------------------------------------------------------------------

    @Test
    void testChangeSetAppliedUsesTheAppliedProjection() {
        Map<String, String> states = new LinkedHashMap<>();
        states.put("1.0.0", LedgerStates.SUCCEEDED);
        states.put("2.0.0", LedgerStates.MARKED_RAN);
        states.put("3.0.0", LedgerStates.FAILED);
        states.put("4.0.0", LedgerStates.DIRTY);
        states.put("5.0.0", LedgerStates.RUNNING);
        states.put("6.0.0", LedgerStates.PENDING);
        IMigrationHistoryView view = historyView(states);

        ChangeSetAppliedChecker checker = new ChangeSetAppliedChecker();
        assertTrue(checker.check(applied("applied-succeeded", "1.0.0"), eval(context(), view)).isSatisfied());
        assertTrue(checker.check(applied("applied-marked-ran", "2.0.0"), eval(context(), view)).isSatisfied(),
                "MARKED_RAN is applied (the shared planning predicate)");

        assertFalse(checker.check(applied("applied-failed", "3.0.0"), eval(context(), view)).isSatisfied());
        assertFalse(checker.check(applied("applied-dirty", "4.0.0"), eval(context(), view)).isSatisfied());
        assertFalse(checker.check(applied("applied-running", "5.0.0"), eval(context(), view)).isSatisfied());
        assertFalse(checker.check(applied("applied-pending", "6.0.0"), eval(context(), view)).isSatisfied());
        assertFalse(checker.check(applied("applied-missing", "7.0.0"), eval(context(), view)).isSatisfied());

        ChangeSetAppliedPrecondition negated = applied("applied-negated", "6.0.0");
        negated.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(negated, eval(context(), view)).isSatisfied());
    }

    @Test
    void testChangeSetAppliedDoesNotQueryJdbc() {
        List<String> calls = new ArrayList<>();
        MigrationContext recording = new MigrationContext();
        recording.setJdbcTemplate(recordingJdbcTemplate(calls));
        recording.setDialect(dialect);
        recording.setQuerySpace("default");

        Map<String, String> states = new LinkedHashMap<>();
        states.put("1.0.0", LedgerStates.SUCCEEDED);
        assertTrue(new ChangeSetAppliedChecker()
                .check(applied("applied-no-jdbc", "1.0.0"), eval(recording, historyView(states)))
                .isSatisfied());
        assertTrue(calls.isEmpty(), "the checker only reads the history view: " + calls);
    }

    @Test
    void testHistoryViewRejectsAnUnknownLedgerState() {
        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(dialect);
        MigrationLedgerStore store = new MigrationHistoryManager(jdbcTemplate, "default").getLedgerStore();
        insertHistoryRow(store, "9.9.9", "NOT_A_STATE");

        MigrationCommandSession session = new MigrationCommandSession(context(), store);
        NopException e = assertThrows(NopException.class, () -> session.getHistoryState("9.9.9"));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), e.getErrorCode());
        assertEquals("NOT_A_STATE", e.getParam(DbMigrationErrors.ARG_STATE));
    }

    @Test
    void testChangeSetAppliedWithoutHistoryViewFailsTyped() {
        NopException e = assertThrows(NopException.class,
                () -> new ChangeSetAppliedChecker().check(applied("applied-null-view", "1.0.0"),
                        eval(context())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_HISTORY_UNAVAILABLE.getErrorCode(),
                e.getErrorCode());
    }

    private static ChangeSetAppliedPrecondition applied(String id, String version) {
        ChangeSetAppliedPrecondition precondition = new ChangeSetAppliedPrecondition();
        precondition.setId(id);
        precondition.setVersion(version);
        return precondition;
    }

    private static IMigrationHistoryView historyView(Map<String, String> states) {
        return new IMigrationHistoryView() {
            @Override
            public boolean hasHistory(String version) {
                return states.containsKey(version);
            }

            @Override
            public String getHistoryState(String version) {
                String state = states.get(version);
                if (state != null) {
                    LedgerStateMachine.requireKnownHistoryState(state, "test-history");
                }
                return state;
            }

            @Override
            public boolean isApplied(String version) {
                return LedgerStates.isApplied(getHistoryState(version));
            }
        };
    }

    private void insertHistoryRow(MigrationLedgerStore store, String version, String state) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind("APPLY");
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType("VERSIONED");
        row.setChecksum("checksum-" + version);
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    // ------------------------------------------------------------------
    // tableIsEmpty / rowCount
    // ------------------------------------------------------------------

    @Test
    void testTableIsEmptyPositiveNegativeAndExpect() {
        executeSql("CREATE TABLE count_t (id INT)");
        TableIsEmptyChecker checker = new TableIsEmptyChecker();

        TableIsEmptyPrecondition precondition = new TableIsEmptyPrecondition();
        precondition.setId("empty");
        precondition.setTableName("count_t");
        assertTrue(checker.check(precondition, eval(context())).isSatisfied());

        executeSql("INSERT INTO count_t (id) VALUES (1)");
        assertFalse(checker.check(precondition, eval(context())).isSatisfied());

        precondition.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(precondition, eval(context())).isSatisfied(),
                "expect=notExists expresses non-empty");
    }

    @Test
    void testRowCountMinMaxBoundariesAndExpect() {
        executeSql("CREATE TABLE count_t (id INT)");
        executeSql("INSERT INTO count_t (id) VALUES (1)");
        executeSql("INSERT INTO count_t (id) VALUES (2)");
        RowCountChecker checker = new RowCountChecker();

        RowCountPrecondition exact = rowCount("exact", 2L, 2L);
        assertTrue(checker.check(exact, eval(context())).isSatisfied());

        RowCountPrecondition minOnly = rowCount("min-only", 3L, null);
        assertFalse(checker.check(minOnly, eval(context())).isSatisfied());

        RowCountPrecondition maxOnly = rowCount("max-only", null, 1L);
        assertFalse(checker.check(maxOnly, eval(context())).isSatisfied());

        RowCountPrecondition notInRange = rowCount("not-in-range", 3L, 5L);
        assertFalse(checker.check(notInRange, eval(context())).isSatisfied());
        notInRange.setExpect(PreconditionExpect.NOT_EXISTS);
        assertTrue(checker.check(notInRange, eval(context())).isSatisfied());
    }

    @Test
    void testRowCountInvertedRangeAndMissingBoundsFailTyped() {
        executeSql("CREATE TABLE count_t (id INT)");

        NopException inverted = assertThrows(NopException.class,
                () -> new RowCountChecker().check(rowCount("inverted", 5L, 1L), eval(context())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(),
                inverted.getErrorCode());

        NopException noBounds = assertThrows(NopException.class,
                () -> new RowCountChecker().check(rowCount("no-bounds", null, null), eval(context())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(),
                noBounds.getErrorCode());
    }

    @Test
    void testCountLeavesRejectNonIdentifierNames() {
        executeSql("CREATE TABLE count_t (id INT)");

        TableIsEmptyPrecondition injected = new TableIsEmptyPrecondition();
        injected.setId("injected");
        injected.setTableName("count_t; DROP TABLE count_t");
        NopException e = assertThrows(NopException.class,
                () -> new TableIsEmptyChecker().check(injected, eval(context())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(),
                e.getErrorCode());

        RowCountPrecondition badSchema = rowCount("bad-schema", 0L, 10L);
        badSchema.setSchemaName("PUBLIC.OTHER");
        NopException schemaError = assertThrows(NopException.class,
                () -> new RowCountChecker().check(badSchema, eval(context())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID.getErrorCode(),
                schemaError.getErrorCode());
    }

    @Test
    void testCountLeavesAreNotBindableParametersAndUseDialectEscaping() {
        String plain = PreconditionTableCounts.countSql(dialect, null, "count_t");
        assertEquals("SELECT COUNT(*) FROM " + dialect.normalizeTableName("count_t"), plain);
        assertFalse(plain.contains("?"), "the table name is not a bindable parameter: " + plain);

        String withSchema = PreconditionTableCounts.countSql(dialect, "public", "count_t");
        assertEquals("SELECT COUNT(*) FROM " + dialect.normalizeTableName("public") + "."
                + dialect.normalizeTableName("count_t"), withSchema);
    }

    @Test
    void testCountOfAMissingTableFailsTyped() {
        TableIsEmptyPrecondition precondition = new TableIsEmptyPrecondition();
        precondition.setId("missing-table");
        precondition.setTableName("missing_count_t");

        NopException e = assertThrows(NopException.class,
                () -> new TableIsEmptyChecker().check(precondition, eval(context())));
        assertEquals(DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_QUERY_FAILED.getErrorCode(),
                e.getErrorCode());
        assertEquals("missing-table", e.getParam(DbMigrationErrors.ARG_PRECONDITION_ID));
        assertNotNull(e.getCause(), "the database error stays the cause");
    }

    private RowCountPrecondition rowCount(String id, Long min, Long max) {
        RowCountPrecondition precondition = new RowCountPrecondition();
        precondition.setId(id);
        precondition.setTableName("count_t");
        precondition.setMin(min);
        precondition.setMax(max);
        return precondition;
    }

    // ------------------------------------------------------------------
    // no hand-written metadata SQL in the precondition package
    // ------------------------------------------------------------------

    @Test
    void testPreconditionSourcesHaveNoHandWrittenMetadataQuery() throws IOException {
        List<Path> sources = preconditionSources();
        assertFalse(sources.isEmpty());
        for (Path file : sources) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            assertFalse(text.toUpperCase(Locale.ROOT).contains("INFORMATION_SCHEMA"),
                    "no hand-written INFORMATION_SCHEMA query: " + file);
            assertFalse(text.contains("executeUpdate"),
                    "the precondition package has no write/DDL entry: " + file);
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private IJdbcTemplate recordingJdbcTemplate(List<String> calls) {
        IJdbcTemplate delegate = jdbcTemplate;
        return (IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    return invoke(delegate, method, args);
                });
    }

    private IJdbcTemplate unsupportedJdbcTemplate(String... unsupportedMethods) {
        Set<String> blocked = Set.of(unsupportedMethods);
        IJdbcTemplate delegate = jdbcTemplate;
        return (IJdbcTemplate) java.lang.reflect.Proxy.newProxyInstance(
                IJdbcTemplate.class.getClassLoader(),
                new Class<?>[]{IJdbcTemplate.class},
                (proxy, method, args) -> {
                    if (blocked.contains(method.getName())) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return invoke(delegate, method, args);
                });
    }

    private static Object invoke(Object delegate, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private IDialect dialectNamed(String name) {
        return (IDialect) java.lang.reflect.Proxy.newProxyInstance(
                IDialect.class.getClassLoader(),
                new Class<?>[]{IDialect.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getName")) {
                        return name;
                    }
                    return invoke(dialect, method, args);
                });
    }

    private static Path moduleRoot() {
        Path dir = Paths.get("").toAbsolutePath().normalize();
        while (dir != null) {
            Path pom = dir.resolve("pom.xml");
            if (Files.isRegularFile(pom)) {
                try {
                    String text = Files.readString(pom, StandardCharsets.UTF_8);
                    if (text.contains("nop-db-migration")) {
                        return dir;
                    }
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("nop-db-migration module root not found");
    }

    private static List<Path> preconditionSources() throws IOException {
        Path root = moduleRoot().resolve("src/main/java/io/nop/db/migration/precondition");
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .forEach(files::add);
        }
        return files;
    }
}
