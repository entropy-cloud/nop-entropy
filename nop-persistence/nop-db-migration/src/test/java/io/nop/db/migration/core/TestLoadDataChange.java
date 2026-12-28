/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.DbMigrationErrors;
import io.nop.db.migration.LoadDataColumnType;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUIRED_EVIDENCE;
import static io.nop.db.migration.DbMigrationErrors.ARG_ROW_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_TYPE_CONVERSION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v3 WI1: {@code <loadData>} CSV batch loading.
 */
class TestLoadDataChange extends AbstractMigrationTestCase {
    private static final String QS = "default";
    private static final String MIGRATION = "/nop/db-migration/v3/load-data.migration.xml";
    private static final String CSV = "/nop/db-migration/v3/load-data.csv";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    // ------------------------------------------------------------------
    // XML contract
    // ------------------------------------------------------------------

    @Test
    void testStrictScannerParsesLoadDataAttributesAndColumnTypes() {
        DbMigrationModel migration = new MigrationFileScanner().loadMigration(
                VirtualFileSystem.instance().getResource(MIGRATION), MigrationParseMode.STRICT);
        LoadDataChange load = (LoadDataChange) migration.getChangeset().get(0);
        assertEquals(ChangeTypesAlias.LOAD_DATA, load.getType());
        assertEquals("ld_people", load.getTableName());
        assertEquals("load-data.csv", load.getFile());
        assertEquals("id", load.getDeleteKey());
        assertEquals(1, load.getBatchSize());
        assertTrue(load.isRelativeToMigrationFile());
        assertTrue(load.isHeader());
        assertEquals(7, load.getColumns().size());
        assertEquals(LoadDataColumnType.NUMERIC, load.getColumns().get(0).getType());
        assertEquals(LoadDataColumnType.TIMESTAMP, load.getColumns().get(5).getType());
        assertEquals(LoadDataColumnType.STRING, load.getColumns().get(6).getType());
    }

    /** Avoids importing ChangeTypes twice through the migration package. */
    private static final class ChangeTypesAlias {
        static final String LOAD_DATA = io.nop.db.migration.api.ChangeTypes.LOAD_DATA;
    }

    // ------------------------------------------------------------------
    // positive path + evidence + exactly-once
    // ------------------------------------------------------------------

    @Test
    void testTypedCsvMigratesAndRecordsFingerprintEvidence() throws Exception {
        createPeopleTable();
        DbMigrationModel migration = migration("3.0.0", allTypesLoad("c0", "id"));

        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertEquals(1L, longValue("select count(*) from ld_people where id = 1 and name = 'Alice'"
                + " and active = true and score = 10.50 and born = DATE '2000-01-02'"
                + " and created_at = TIMESTAMP '2000-01-02 03:04:05' and note = 'hello, world'"));
        assertEquals(1L, longValue("select count(*) from ld_people where id = 2"
                + " and name = 'Bob \"B\"' and active = false and score is null"
                + " and born = DATE '2001-02-03' and created_at = TIMESTAMP '2001-02-03 04:05:06'"
                + " and note = ''"));

        List<NopDbMigrationChange> changes = store.loadChanges("3.0.0", 1);
        assertEquals(1, changes.size());
        NopDbMigrationChange row = changes.get(0);
        assertEquals("SUCCEEDED", row.getState());
        NopDbMigrationChange evidence = store.loadBeforeImageHeader("3.0.0", 1, "c0");
        assertNotNull(evidence);
        assertEquals(MigrationSourceEvidence.STATUS, evidence.getBeforeImageStatus());
        assertEquals(MigrationSourceEvidence.KIND, evidence.getBeforeImageKind());
        assertEquals(MigrationSourceEvidence.REASON, evidence.getBeforeImageReason());
        String json = store.loadBeforeImageContent("3.0.0", 1, "c0");
        assertNotNull(json);
        io.nop.db.migration.api.MigrationFileFingerprint recorded =
                MigrationSourceEvidence.fingerprintOf(json);
        assertNotNull(recorded);
        assertEquals(MigrationFileFingerprintSupport.SHA256, recorded.getAlgorithm());
        assertEquals(64, recorded.getChecksum().length());
        assertEquals(2L, recorded.getRowCount());
        byte[] bytes = Files.readAllBytes(Path.of("src/test/resources/_vfs/nop/db-migration/v3/load-data.csv"));
        assertEquals((long) bytes.length, recorded.getByteCount());
        assertEquals(CSV, MigrationSourceEvidence.resourcePathOf(json));

        // exactly-once: a second migrate skips the applied version and inserts nothing
        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertEquals(2L, longValue("select count(*) from ld_people"));

        // recorded evidence is also the comparison base of the validator
        MigrationValidationResult validation = engine.validate(context(migration));
        assertTrue(validation.getProblems(MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH).isEmpty(),
                "an unchanged file is not a drift");
    }

    @Test
    void testFingerprintDriftFailsValidationUntilSourceIsRestored() throws Exception {
        createPeopleTable();
        DbMigrationModel migration = migration("3.0.0", allTypesLoad("c0", "id"));
        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertTrue(engine.validate(context(migration))
                .getProblems(MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH).isEmpty());

        List<Path> targets = fixturePaths();
        byte[] original = Files.readAllBytes(targets.get(0));
        try {
            String changed = new String(original, StandardCharsets.UTF_8)
                    + "3,Carol,true,1.00,2002-02-02,2002-02-02 02:02:02,extra\n";
            writeAll(targets, changed.getBytes(StandardCharsets.UTF_8));
            String visible = new String(VirtualFileSystem.instance().getResource(CSV)
                    .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(visible.endsWith("extra\n"), "VFS must see the changed bytes: " + visible);

            MigrationValidationResult validation = engine.validate(context(migration));
            List<MigrationProblem> problems = validation.getProblems(
                    MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH);
            assertEquals(1, problems.size(), String.valueOf(problems));
            MigrationProblem problem = problems.get(0);
            assertEquals("3.0.0", problem.getVersion());
            assertEquals(MigrationProblem.Severity.ERROR, problem.getSeverity());
            assertTrue(problem.getDetail().contains("changeId=c0"), problem.getDetail());
            assertTrue(problem.getDetail().contains("recordedRows=2"), problem.getDetail());
            assertTrue(problem.getDetail().contains("currentRows=3"), problem.getDetail());
        } finally {
            writeAll(targets, original);
        }
        assertTrue(engine.validate(context(migration))
                .getProblems(MigrationProblemCode.SOURCE_FINGERPRINT_MISMATCH).isEmpty(),
                "restoring the original bytes clears the drift");
    }

    // ------------------------------------------------------------------
    // path safety / file and mapping errors
    // ------------------------------------------------------------------

    @Test
    void testPathTraversalAbsoluteBackslashAndSchemeAreRejected() {
        for (String path : List.of("../secret.csv", "nop/../secret.csv", "/etc/passwd",
                "nop\\sub\\a.csv", "file:nop/a.csv", "nop//x.csv", ".")) {
            LoadDataChange change = oneColumnLoad("bad-" + path.hashCode(), "ld_path_t", path);
            NopException error = assertThrows(NopException.class, () -> render(change), path);
            assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID.getErrorCode(),
                    error.getErrorCode(), path);
            assertEquals("bad-" + path.hashCode(), error.getParam(ARG_CHANGE_ID));
        }
    }

    @Test
    void testMissingFileBlankFileAndUnknownHeaderAreTyped() {
        LoadDataChange blank = oneColumnLoad("blank-file", "ld_t", " ");
        NopException blankError = assertThrows(NopException.class, () -> render(blank));
        assertEquals(ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED.getErrorCode(),
                blankError.getErrorCode());

        LoadDataChange missing = oneColumnLoad("missing-file", "ld_t",
                "nop/db-migration/v3/does-not-exist.csv");
        NopException missingError = assertThrows(NopException.class, () -> render(missing));
        assertEquals(ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND.getErrorCode(),
                missingError.getErrorCode());
        assertEquals("missing-file", missingError.getParam(ARG_CHANGE_ID));

        LoadDataChange header = oneColumnLoad("bad-header", "ld_t", "nop/db-migration/v3/load-data.csv");
        header.getColumns().get(0).setHeader("no_such_header");
        NopException headerError = assertThrows(NopException.class, () -> render(header));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                headerError.getErrorCode());
        assertTrue(headerError.getMessage().contains("no_such_header"), headerError.getMessage());
        assertEquals("id", headerError.getParam(ARG_COLUMN_NAME));
    }

    @Test
    void testConversionErrorNeverCarriesTheDataValue() {
        LoadDataChange load = load("bad-number", "ld_t", "nop/db-migration/v3/bad-number.csv",
                columns("id", LoadDataColumnType.NUMERIC, "amount", LoadDataColumnType.NUMERIC));
        NopException error = assertThrows(NopException.class, () -> render(load));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_TYPE_CONVERSION_FAILED.getErrorCode(),
                error.getErrorCode());
        assertEquals(1L, error.getParam(ARG_ROW_INDEX));
        assertEquals("amount", error.getParam(ARG_COLUMN_NAME));
        assertEquals("NUMERIC", error.getParam(ARG_EXPECTED));
        assertFalse(error.getMessage().contains("SECRET_NOT_A_NUMBER"), error.getMessage());
    }

    @Test
    void testMalformedCsvAndMissingColumnsAreTyped() {
        LoadDataChange broken = load("broken-csv", "ld_t", "nop/db-migration/v3/malformed.csv",
                columns("id", LoadDataColumnType.NUMERIC, "name", LoadDataColumnType.STRING));
        NopException error = assertThrows(NopException.class, () -> render(broken));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED.getErrorCode(), error.getErrorCode());

        LoadDataChange shortRow = load("short-row", "ld_t", "nop/db-migration/v3/partial.csv",
                columns("id", LoadDataColumnType.NUMERIC, "name", LoadDataColumnType.STRING,
                        "extra", LoadDataColumnType.STRING));
        NopException shortError = assertThrows(NopException.class, () -> render(shortRow));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                shortError.getErrorCode());
    }

    // ------------------------------------------------------------------
    // chunk failure -> DIRTY
    // ------------------------------------------------------------------

    @Test
    void testFailureInLaterChunkRecordsDirtyWithPartialFailure() {
        executeSql("CREATE TABLE ld_partial (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO ld_partial (id, name) VALUES (2, 'existing')");
        LoadDataChange load = load("partial", "ld_partial", "nop/db-migration/v3/partial.csv",
                columns("id", LoadDataColumnType.NUMERIC, "name", LoadDataColumnType.STRING));
        load.setBatchSize(1);
        DbMigrationModel migration = migration("3.0.0", load);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration)));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE.getErrorCode(),
                error.getErrorCode());
        assertEquals("partial", error.getParam(ARG_CHANGE_ID));
        assertEquals("1", String.valueOf(error.getParam(ARG_ROW_INDEX)));
        NopDbMigrationHistory history = store.loadHistory("3.0.0");
        assertEquals(LedgerStates.DIRTY, history.getState());
        assertEquals(1L, longValue("select count(*) from ld_partial where id = 1"),
                "the first chunk was committed before the failing chunk");
        assertTrue(store.loadChangesByApplyAttempt("3.0.0", history.getApplyAttempt(),
                io.nop.db.migration.ledger.LedgerRunKind.ROLLBACK.name()).isEmpty());
    }

    // ------------------------------------------------------------------
    // reversibility: missing key vs compensation and drift gate
    // ------------------------------------------------------------------

    @Test
    void testLoadDataWithoutDeleteKeyIsReportedIrreversibleAndRejectedByInverseGenerator() {
        createPeopleTable();
        LoadDataChange load = load("no-key", "ld_people", "nop/db-migration/v3/partial.csv",
                columns("id", LoadDataColumnType.NUMERIC, "name", LoadDataColumnType.STRING));
        DbMigrationModel migration = migration("3.0.0", load);
        assertTrue(engine.migrate(context(migration)).isSuccess());

        List<MigrationProblem> problems = engine.validate(context(migration))
                .getProblems(MigrationProblemCode.ROLLBACK_IMPOSSIBLE);
        assertEquals(1, problems.size(), String.valueOf(problems));
        assertEquals(MigrationProblem.Severity.WARN, problems.get(0).getSeverity());

        io.nop.db.migration.api.IInverseChangeGenerator generator =
                engine.getHandlerRegistry().get(ChangeTypesAlias.LOAD_DATA).getInverseGenerator();
        assertNotNull(generator);
        NopException rejected = assertThrows(NopException.class,
                () -> generator.generate(new InverseChangeContext(load, "3.0.0", 0, 1, null, null)));
        assertEquals(ERR_DB_MIGRATION_INVERSE_NOT_GENERATABLE.getErrorCode(),
                rejected.getErrorCode());
        assertEquals("no-key", rejected.getParam(ARG_CHANGE_ID));
        assertNotNull(rejected.getParam(ARG_REQUIRED_EVIDENCE));
    }

    @Test
    void testCompensationRefusesToDeleteWhenSourceFingerprintChanged() throws Exception {
        createPeopleTable();
        DbMigrationModel migration = migration("3.0.0", allTypesLoad("c0", "id"));
        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertEquals(2L, longValue("select count(*) from ld_people"));

        List<Path> targets = fixturePaths();
        byte[] original = Files.readAllBytes(targets.get(0));
        try {
            writeAll(targets, "id,name,active,score,born,created_at,note\n".getBytes(StandardCharsets.UTF_8));
            MigrationResult result = engine.rollback(RollbackSelection.last(), context(migration));
            assertFalse(result.isSuccess(), "drift must fail the compensation, not silently pass");
            assertEquals(ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH.getErrorCode(),
                    result.getErrorCode());
            assertEquals("2", String.valueOf(longValue("select count(*) from ld_people")),
                    "a changed source must never delete rows");
            assertEquals(LedgerStates.DIRTY, store.loadHistory("3.0.0").getState());
        } finally {
            writeAll(targets, original);
        }
    }

    // ------------------------------------------------------------------
    // dry run
    // ------------------------------------------------------------------

    @Test
    void testDryRunSkipDoesNotReadMissingFile() {
        LoadDataChange load = oneColumnLoad("dry-skip", "ld_dry_t",
                "nop/db-migration/v3/does-not-exist.csv");
        DbMigrationModel migration = migration("3.0.0", load);
        MigrationContext context = context(migration);
        context.setSqlPreview(true);

        MigrationPlanResult plan = engine.migrateDryRun(context);

        assertNotNull(plan);
        assertNull(store.loadHistory("3.0.0"), "a dry run writes no ledger row");
        MigrationPlanEntry entry = plan.getEntries().stream()
                .filter(e -> "3.0.0".equals(e.getVersion())).findFirst().orElseThrow();
        List<MigrationPreviewStatement> previews = entry.getChanges().get(0).getStatements();
        assertEquals(1, previews.size());
        assertEquals(MigrationStatementKind.LOAD_DATA, previews.get(0).getKind());
        assertFalse(previews.get(0).isExecutable());
        assertTrue(previews.get(0).getNote().contains("dryRun=skip"), previews.get(0).getNote());
    }

    @Test
    void testDryRunExecuteValidatesFullyAndInsertsNothing() {
        executeSql("CREATE TABLE ld_dry_people (id INTEGER PRIMARY KEY, name VARCHAR(50),"
                + " active BOOLEAN, score DECIMAL(10,2), born DATE, created_at TIMESTAMP,"
                + " note VARCHAR(100))");
        LoadDataChange load = allTypesLoad("dry-exec", "id");
        load.setDryRun(ScriptDryRun.EXECUTE);
        DbMigrationModel migration = migration("3.0.0", load);
        MigrationContext context = context(migration);
        context.setSqlPreview(true);

        MigrationPlanResult plan = engine.migrateDryRun(context);

        assertNotNull(plan);
        assertNull(store.loadHistory("3.0.0"));
        assertEquals(0L, longValue("select count(*) from ld_dry_people"),
                "dry-run execute validates but writes zero rows");
        MigrationPlanEntry entry = plan.getEntries().stream()
                .filter(e -> "3.0.0".equals(e.getVersion())).findFirst().orElseThrow();
        MigrationPreviewStatement preview = entry.getChanges().get(0).getStatements().get(0);
        assertEquals(MigrationStatementKind.LOAD_DATA, preview.getKind());
        assertTrue(preview.isExecutable());
        assertTrue(preview.getSql().contains("loadData ld_people"), preview.getSql());
        assertTrue(preview.getSql().contains("rows=2"), preview.getSql());
        assertTrue(preview.getNote().contains("INSERT"), preview.getNote());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static final class MigrationFileFingerprintSupport {
        static final String SHA256 = io.nop.db.migration.api.MigrationFileFingerprint.ALGORITHM_SHA256;
    }

    /** The fixture may be resolved from src/test/resources (dev VFS) or target/test-classes. */
    private static List<Path> fixturePaths() {
        List<Path> paths = new ArrayList<>();
        paths.add(Path.of("src/test/resources/_vfs/nop/db-migration/v3/load-data.csv"));
        paths.add(Path.of("target/test-classes/_vfs/nop/db-migration/v3/load-data.csv"));
        for (Path path : paths) {
            assertTrue(Files.isRegularFile(path), "fixture is missing: " + path);
        }
        return paths;
    }

    private static void writeAll(List<Path> paths, byte[] content) throws Exception {
        for (Path path : paths) {
            Files.write(path, content);
        }
        VirtualFileSystem.instance().refresh(false);
    }

    private void createPeopleTable() {
        executeSql("CREATE TABLE ld_people (id INTEGER PRIMARY KEY, name VARCHAR(50),"
                + " active BOOLEAN, score DECIMAL(10,2), born DATE, created_at TIMESTAMP,"
                + " note VARCHAR(100))");
    }

    private LoadDataChange allTypesLoad(String id, String deleteKey) {
        LoadDataChange load = load(id, "ld_people", "nop/db-migration/v3/load-data.csv",
                columns("id", LoadDataColumnType.NUMERIC, "name", LoadDataColumnType.STRING,
                        "active", LoadDataColumnType.BOOLEAN, "score", LoadDataColumnType.NUMERIC,
                        "born", LoadDataColumnType.DATE, "created_at", LoadDataColumnType.TIMESTAMP,
                        "note", LoadDataColumnType.STRING));
        load.setDeleteKey(deleteKey);
        load.setBatchSize(1);
        return load;
    }

    private LoadDataChange oneColumnLoad(String id, String table, String file) {
        return load(id, table, file, columns("id", LoadDataColumnType.NUMERIC));
    }

    private static LoadDataChange load(String id, String table, String file,
                                       List<LoadDataColumnModel> columns) {
        LoadDataChange load = new LoadDataChange();
        load.setId(id);
        load.setType(ChangeTypesAlias.LOAD_DATA);
        load.setTableName(table);
        load.setFile(file);
        load.setColumns(columns);
        return load;
    }

    private static List<LoadDataColumnModel> columns(Object... nameAndType) {
        List<LoadDataColumnModel> columns = new ArrayList<>();
        for (int i = 0; i < nameAndType.length; i += 2) {
            LoadDataColumnModel column = new LoadDataColumnModel();
            column.setName((String) nameAndType[i]);
            column.setType((LoadDataColumnType) nameAndType[i + 1]);
            columns.add(column);
        }
        return columns;
    }

    private List<MigrationStatement> render(LoadDataChange change) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setMigrationPaths(new ArrayList<>());
        MigrationRenderer renderer = new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
        return renderer.render(change, "3.0.0", 0);
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        context.setAllowExisting(true);
        return context;
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("loadData " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private long longValue(String sql) {
        Long value = jdbcTemplate.findLong(SQL.begin().append(sql).end(), -1L);
        return value == null ? -1L : value;
    }
}
