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
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.LoadDataColumnType;
import io.nop.db.migration.ScriptDryRun;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.MigrationStatementKind;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_ROW_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_INVALID_CONFIG;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * v3 WI1 F1/F2/F13/F17: strict CSV binding, source limits, event metrics and the dedicated
 * fingerprint-evidence codec.
 */
class TestLoadDataBindingLimitsMetrics extends AbstractMigrationTestCase {
    private static final String QS = "default";
    private static final String DIR = "nop/db-migration/v3/";
    private static final String LOAD_DATA = io.nop.db.migration.api.ChangeTypes.LOAD_DATA;

    private MigrationEngine engine;
    private MigrationLedgerStore store;
    private List<MigrationEvent> events;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
        events = new ArrayList<>();
        engine.addMigrationEventListener(events::add);
    }

    // ------------------------------------------------------------------
    // F2 strict header binding
    // ------------------------------------------------------------------

    @Test
    void testHeaderBindingIgnoresFileAndDeclarationOrderAndReportsUnmappedHeaders() {
        executeSql("CREATE TABLE ld_binding (id INTEGER PRIMARY KEY, name VARCHAR(50),"
                + " score DECIMAL(10,2), note VARCHAR(20) DEFAULT 'dflt',"
                + " nickname VARCHAR(20) DEFAULT 'anon')");
        LoadDataChange load = load("bind", "ld_binding", "binding.csv",
                List.of(col("note", LoadDataColumnType.STRING),
                        col("name", LoadDataColumnType.STRING),
                        col("score", LoadDataColumnType.NUMERIC),
                        optional("nickname", LoadDataColumnType.STRING),
                        col("id", LoadDataColumnType.NUMERIC)));
        load.setDeleteKey("id");
        load.setBatchSize(1);
        load.setDryRun(ScriptDryRun.EXECUTE);
        DbMigrationModel migration = migration("3.0.0", load);

        MigrationContext planContext = context(migration);
        planContext.setSqlPreview(true);
        MigrationPlanResult plan = engine.migrateDryRun(planContext);
        MigrationPlanEntry entry = plan.getEntries().stream()
                .filter(e -> "3.0.0".equals(e.getVersion())).findFirst().orElseThrow();
        MigrationPreviewStatement preview = entry.getChanges().get(0).getStatements().get(0);
        assertEquals(MigrationStatementKind.LOAD_DATA, preview.getKind());
        assertTrue(preview.getNote().contains("unmappedHeaders"), preview.getNote());
        assertTrue(preview.getNote().contains("unused"), preview.getNote());
        assertTrue(preview.getSql().contains("rows=2"), preview.getSql());

        assertTrue(engine.migrate(context(migration)).isSuccess());

        assertEquals("Alice", stringValue("select name from ld_binding where id = 1"));
        assertEquals("Bob", stringValue("select name from ld_binding where id = 2"));
        assertEquals(1L, longValue("select count(*) from ld_binding where id = 1"
                + " and score = 10.50 and note = 'hello' and nickname = 'anon'"));
        assertEquals(1L, longValue("select count(*) from ld_binding where id = 2"
                + " and score is null and note = '' and note is not null and nickname = 'anon'"),
                "the present-but-empty note is a STRING value; the absent optional column takes DEFAULT");
        assertEquals(2L, longValue("select count(*) from ld_binding"), "undeclared source columns are not imported");
    }

    @Test
    void testHeaderMatchingIsExactCaseAndWhitespace() {
        createSimpleTable("ld_label");
        LoadDataChange upper = simpleHeaderLoad("upper", "ld_label", "binding.csv",
                col("id", LoadDataColumnType.NUMERIC), header("name", "NAME", LoadDataColumnType.STRING));
        NopException caseError = assertThrows(NopException.class, () -> render(upper));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(), caseError.getErrorCode());
        assertTrue(String.valueOf(caseError.getParam(ARG_DETAIL)).contains("NAME"));

        LoadDataChange spaced = simpleHeaderLoad("spaced", "ld_label", "spaced-header.csv",
                col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING));
        NopException spaceError = assertThrows(NopException.class, () -> render(spaced));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(), spaceError.getErrorCode(),
                "the file label ' name' must not be trimmed to 'name'");

        LoadDataChange label = simpleHeaderLoad("label-space", "ld_label", "binding.csv",
                col("id", LoadDataColumnType.NUMERIC),
                header("name", "name ", LoadDataColumnType.STRING));
        NopException labelError = assertThrows(NopException.class, () -> render(label));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(), labelError.getErrorCode());
    }

    @Test
    void testHeaderMalformedLabelsDuplicatesAndMissingRequiredColumn() {
        createSimpleTable("ld_bad_header");
        LoadDataChange duplicateFile = simpleHeaderLoad("dup-file", "ld_bad_header",
                "duplicate-header.csv", col("id", LoadDataColumnType.NUMERIC),
                col("name", LoadDataColumnType.STRING));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(duplicateFile)).getErrorCode());

        LoadDataChange blankFile = simpleHeaderLoad("blank-file", "ld_bad_header",
                "blank-header.csv", col("id", LoadDataColumnType.NUMERIC),
                col("name", LoadDataColumnType.STRING));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(blankFile)).getErrorCode());

        LoadDataChange duplicateMapping = simpleHeaderLoad("dup-map", "ld_bad_header",
                "binding.csv", col("id", LoadDataColumnType.NUMERIC),
                header("name", "id", LoadDataColumnType.STRING));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(duplicateMapping)).getErrorCode());

        LoadDataChange missing = simpleHeaderLoad("missing", "ld_bad_header",
                "binding.csv", col("id", LoadDataColumnType.NUMERIC),
                header("name", "not_in_file", LoadDataColumnType.STRING));
        NopException error = assertThrows(NopException.class, () -> render(missing));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(), error.getErrorCode());
        assertEquals("name", error.getParam(ARG_COLUMN_NAME));
        assertEquals("missing", error.getParam(ARG_CHANGE_ID));
    }

    // ------------------------------------------------------------------
    // F2 index-only binding
    // ------------------------------------------------------------------

    @Test
    void testHeaderFalseBindsByExplicitZeroBasedIndexInAnyDeclarationOrder() {
        executeSql("CREATE TABLE ld_nohead (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        LoadDataChange load = load("nohead", "ld_nohead", "noheader.csv",
                List.of(indexed("name", LoadDataColumnType.STRING, 1),
                        indexed("id", LoadDataColumnType.NUMERIC, 0)));
        load.setHeader(false);
        load.setDeleteKey("id");
        load.setBatchSize(2);
        DbMigrationModel migration = migration("3.0.0", load);

        assertTrue(engine.migrate(context(migration)).isSuccess());
        assertEquals("Alice", stringValue("select name from ld_nohead where id = 1"));
        assertEquals("Bob", stringValue("select name from ld_nohead where id = 2"));
    }

    @Test
    void testHeaderFalseRejectsMissingOrInvalidIndexAndHeaderOptionalCombinations() {
        createSimpleTable("ld_nohead_bad");
        LoadDataChange noIndex = load("no-index", "ld_nohead_bad", "noheader.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        noIndex.setHeader(false);
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(noIndex)).getErrorCode());

        LoadDataChange negative = load("negative", "ld_nohead_bad", "noheader.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, -1), indexed("name", LoadDataColumnType.STRING, 1)));
        negative.setHeader(false);
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(negative)).getErrorCode());

        LoadDataChange duplicate = load("dup-index", "ld_nohead_bad", "noheader.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, 0), indexed("name", LoadDataColumnType.STRING, 0)));
        duplicate.setHeader(false);
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(duplicate)).getErrorCode());

        LoadDataChange headerAttr = load("header-attr", "ld_nohead_bad", "noheader.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, 0), indexed("name", LoadDataColumnType.STRING, 1)));
        headerAttr.setHeader(false);
        headerAttr.getColumns().get(0).setHeader("id");
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(headerAttr)).getErrorCode());

        LoadDataChange optionalAttr = load("optional-attr", "ld_nohead_bad", "noheader.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, 0), indexed("name", LoadDataColumnType.STRING, 1)));
        optionalAttr.setHeader(false);
        optionalAttr.getColumns().get(1).setOptional(Boolean.TRUE);
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(optionalAttr)).getErrorCode());

        LoadDataChange headerTrueIndex = load("header-index", "ld_nohead_bad", "binding.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, 0), col("name", LoadDataColumnType.STRING)));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(headerTrueIndex)).getErrorCode());

        LoadDataChange emptyHeader = simpleHeaderLoad("empty-header", "ld_nohead_bad", "binding.csv",
                col("id", LoadDataColumnType.NUMERIC), header("name", "", LoadDataColumnType.STRING));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(),
                assertThrows(NopException.class, () -> render(emptyHeader)).getErrorCode());
    }

    @Test
    void testHeaderFalseRejectsRaggedRowsAndOutOfRangeIndex() {
        LoadDataChange ragged = load("ragged", "ld_nohead_bad", "ragged.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, 0),
                        indexed("name", LoadDataColumnType.STRING, 1)));
        ragged.setHeader(false);
        NopException raggedError = assertThrows(NopException.class, () -> render(ragged));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED.getErrorCode(), raggedError.getErrorCode());

        LoadDataChange outOfRange = load("range", "ld_nohead_bad", "noheader.csv",
                List.of(indexed("id", LoadDataColumnType.NUMERIC, 0),
                        indexed("name", LoadDataColumnType.STRING, 3)));
        outOfRange.setHeader(false);
        NopException rangeError = assertThrows(NopException.class, () -> render(outOfRange));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID.getErrorCode(), rangeError.getErrorCode());
        assertTrue(String.valueOf(rangeError.getParam(ARG_DETAIL)).contains("out of range"));
    }

    // ------------------------------------------------------------------
    // F13 multiline CSV and literal escaping
    // ------------------------------------------------------------------

    @Test
    void testMultilineQuotedFieldAndEscapedSentinelAreStoredLiterally() {
        executeSql("CREATE TABLE ld_multiline (id INTEGER PRIMARY KEY, note VARCHAR(100))");
        LoadDataChange multiline = load("multiline", "ld_multiline", "multiline.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("note", LoadDataColumnType.STRING)));
        multiline.setDeleteKey("id");
        assertTrue(engine.migrate(context(migration("3.0.0", multiline))).isSuccess());
        assertEquals("line1\nline2", stringValue("select note from ld_multiline where id = 1"));

        executeSql("CREATE TABLE ld_sentinel (id INTEGER PRIMARY KEY, note VARCHAR(200))");
        LoadDataChange sentinel = load("sentinel", "ld_sentinel", "sentinel.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("note", LoadDataColumnType.STRING)));
        sentinel.setDeleteKey("id");
        assertTrue(engine.migrate(context(migration("3.0.1", sentinel))).isSuccess());
        assertEquals("O'Brien; \\ slash\n'); DROP TABLE ld_sentinel; -- 你好",
                stringValue("select note from ld_sentinel where id = 1"));
        assertEquals(1L, longValue("select count(*) from ld_sentinel"), "the sentinel must stay literal data");
        assertTrue(tableExists("ld_sentinel"));
    }

    // ------------------------------------------------------------------
    // F1/F13 source limits
    // ------------------------------------------------------------------

    @Test
    void testLimitsDefaultValuesAndNonPositiveOverridesAreInvalidConfig() {
        LoadDataChange load = allTypesLoad("limits", "ld_people", "id");
        assertEquals(64L * 1024 * 1024, load.getMaxBytes());
        assertEquals(1_000_000L, load.getMaxRows());

        for (String attribute : List.of("maxBytes", "maxRows")) {
            for (long invalid : new long[]{0L, -1L}) {
                LoadDataChange broken = allTypesLoad("limits-" + attribute + invalid, "ld_people", "id");
                if ("maxBytes".equals(attribute)) {
                    broken.setMaxBytes(invalid);
                } else {
                    broken.setMaxRows(invalid);
                }
                NopException error = assertThrows(NopException.class, () -> render(broken));
                assertEquals(ERR_DB_MIGRATION_LOAD_DATA_INVALID_CONFIG.getErrorCode(), error.getErrorCode());
                assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains(attribute));
            }
        }
    }

    @Test
    void testMaxBytesBoundaryRejectsBeforeFirstInsertAndDoesNotLeakValues() throws Exception {
        createPeopleTable("ld_limit_bytes");
        long bytes = Files.readAllBytes(Path.of("src/test/resources/_vfs/nop/db-migration/v3/load-data-metrics.csv")).length;
        assertEquals(bytes, MigrationResourceResolver.byteCount(
                io.nop.core.resource.VirtualFileSystem.instance().getResource("/nop/db-migration/v3/load-data-metrics.csv"),
                "byte-count-probe"));
        LoadDataChange over = allTypesLoad("bytes-over", "ld_limit_bytes", "id");
        over.setMaxBytes(bytes - 1);
        assertEquals(bytes - 1, over.getMaxBytes());
        assertThrows(NopException.class, () -> render(over), "direct handler render must enforce maxBytes");
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration("3.0.0", over))));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("maxBytes"));
        assertFalse(error.getMessage().contains("Alice"), "limit errors must not leak data values");
        assertEquals(0L, longValue("select count(*) from ld_limit_bytes"));
        NopDbMigrationHistory overHistory = store.loadHistory("3.0.0");
        if (overHistory != null) {
            assertEquals("FAILED", overHistory.getState(),
                    "a pre-insert limit failure leaves no data effect to repair");
        }
    }

    @Test
    void testMaxBytesExactBoundarySucceeds() throws Exception {
        createPeopleTable("ld_limit_bytes_exact");
        long bytes = Files.readAllBytes(Path.of(
                "src/test/resources/_vfs/nop/db-migration/v3/load-data-metrics.csv")).length;
        LoadDataChange exact = allTypesLoad("bytes-exact", "ld_limit_bytes_exact", "id");
        exact.setMaxBytes(bytes);
        assertTrue(engine.migrate(context(migration("3.0.1", exact))).isSuccess());
        assertEquals(2L, longValue("select count(*) from ld_limit_bytes_exact"));
    }

    @Test
    void testMaxRowsBoundaryCountsDataRowsOnly() {
        createPeopleTable("ld_limit_rows");
        LoadDataChange over = allTypesLoad("rows-over", "ld_limit_rows", "id");
        over.setMaxRows(1);
        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration("3.1.0", over))));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED.getErrorCode(), error.getErrorCode());
        assertTrue(String.valueOf(error.getParam(ARG_DETAIL)).contains("maxRows"));
        assertEquals(0L, longValue("select count(*) from ld_limit_rows"));
        NopDbMigrationHistory overHistory = store.loadHistory("3.1.0");
        if (overHistory != null) {
            assertEquals("FAILED", overHistory.getState(),
                    "a pre-insert maxRows failure leaves no data effect to repair");
        }
    }

    @Test
    void testMaxRowsExactBoundarySucceedsAndHeaderIsNotCounted() {
        createPeopleTable("ld_limit_rows_exact");
        LoadDataChange exact = allTypesLoad("rows-exact", "ld_limit_rows_exact", "id");
        exact.setMaxRows(2);
        assertTrue(engine.migrate(context(migration("3.1.1", exact))).isSuccess(),
                "the default header is not counted as a data row");
        assertEquals(2L, longValue("select count(*) from ld_limit_rows_exact"));
    }

    // ------------------------------------------------------------------
    // F1/F13 terminal metrics
    // ------------------------------------------------------------------

    @Test
    void testLoadDataSuccessMetricsAreReportedOnTheTerminalChangeEvent() throws Exception {
        createPeopleTable("ld_metrics");
        LoadDataChange load = allTypesLoad("load-metrics", "ld_metrics", "id");
        assertTrue(engine.migrate(context(migration("3.0.0", load))).isSuccess());

        MigrationEvent success = singleEvent(MigrationEventType.CHANGE_SUCCEEDED, "load-metrics");
        long bytes = Files.readAllBytes(Path.of("src/test/resources/_vfs/nop/db-migration/v3/load-data-metrics.csv")).length;
        assertEquals(bytes, success.getSourceBytes());
        assertEquals(2L, success.getDataRows());
        assertEquals(2L, success.getProcessedRows());
        assertEquals(2L, success.getInsertedRows());
        assertEquals(Long.valueOf(2L), success.getDataRows());
    }

    @Test
    void testPartialFailureMetricsNeverClaimTheFailedChunkWasInserted() {
        executeSql("CREATE TABLE ld_partial_metrics (id INTEGER PRIMARY KEY, name VARCHAR(20))");
        executeSql("INSERT INTO ld_partial_metrics (id, name) VALUES (2, 'existing')");
        LoadDataChange load = load("partial-metrics", "ld_partial_metrics", "partial.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC), col("name", LoadDataColumnType.STRING)));
        load.setBatchSize(1);

        NopException error = assertThrows(NopException.class,
                () -> engine.migrate(context(migration("3.2.0", load))));
        assertEquals(ERR_DB_MIGRATION_LOAD_DATA_PARTIAL_FAILURE.getErrorCode(), error.getErrorCode());

        MigrationEvent failed = singleEvent(MigrationEventType.CHANGE_FAILED, "partial-metrics");
        assertEquals(3L, failed.getDataRows());
        assertEquals(2L, failed.getProcessedRows());
        assertEquals(1L, failed.getInsertedRows());
        assertEquals(1L, longValue("select count(*) from ld_partial_metrics where id = 1"));
        assertFalse(failed.getInsertedRows().equals(failed.getDataRows()),
                "a failed chunk must not be counted as inserted");
    }

    @Test
    void testNonLoadDataChangeAfterLoadDataReportsNoMetricsInsteadOfStaleValues() {
        createPeopleTable("ld_metrics_after");
        LoadDataChange load = allTypesLoad("first-load", "ld_metrics_after", "id");
        CreateTableChange create = createTable("after-create", "ld_after_load");
        assertTrue(engine.migrate(context(migration("3.3.0", load, create))).isSuccess());

        MigrationEvent loadEvent = singleEvent(MigrationEventType.CHANGE_SUCCEEDED, "first-load");
        assertEquals(2L, loadEvent.getInsertedRows());
        MigrationEvent createEvent = singleEvent(MigrationEventType.CHANGE_SUCCEEDED, "after-create");
        assertNull(createEvent.getSourceBytes());
        assertNull(createEvent.getDataRows());
        assertNull(createEvent.getProcessedRows());
        assertNull(createEvent.getInsertedRows());
        assertTrue(tableExists("ld_after_load"));
    }

    // ------------------------------------------------------------------
    // F17 codec negative tests
    // ------------------------------------------------------------------

    @Test
    void testFingerprintEvidenceIsNotReadableAsBeforeImageDocument() {
        createPeopleTable("ld_codec");
        LoadDataChange load = allTypesLoad("codec", "ld_codec", "id");
        assertTrue(engine.migrate(context(migration("3.4.0", load))).isSuccess());
        NopDbMigrationHistory history = store.loadHistory("3.4.0");
        assertNotNull(history);
        NopDbMigrationChange header = store.loadBeforeImageHeader("3.4.0",
                history.getApplyAttempt(), "codec");
        assertNotNull(header);
        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertEquals("FINGERPRINT", header.getBeforeImageKind());
        assertEquals("source-file-fingerprint-evidence", header.getBeforeImageReason());

        String evidence = store.loadBeforeImageContent("3.4.0", history.getApplyAttempt(), "codec");
        assertNotNull(evidence);
        assertNotNull(MigrationSourceEvidence.fingerprintOf(evidence));
        assertNull(MigrationSourceEvidence.fingerprintOf("{\"formatVersion\":1}"),
                "a non-fingerprint JSON has no fingerprint verdict");
        assertNull(MigrationSourceEvidence.fingerprintOf("not-json"));

        BeforeImageKey key = new BeforeImageKey("3.4.0", history.getApplyAttempt(), "codec");
        NopException codecError = assertThrows(NopException.class,
                () -> BeforeImageDocumentCodec.decode(evidence, key));
        assertEquals(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE.getErrorCode(), codecError.getErrorCode());

        LedgerBeforeImageProvider provider = new LedgerBeforeImageProvider(store);
        NopException readError = assertThrows(NopException.class, () -> provider.readDocument(key));
        assertEquals(ERR_DB_MIGRATION_BEFORE_IMAGE_UNREADABLE.getErrorCode(), readError.getErrorCode());
        BeforeImage lookup = provider.lookup(key, BeforeImageRequirement.DATA);
        assertEquals(BeforeImage.Status.NOT_CAPTURED, lookup.getStatus());
        assertEquals("source-file-fingerprint-evidence", lookup.getReason());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationEvent singleEvent(MigrationEventType type, String changeId) {
        List<MigrationEvent> matched = events.stream()
                .filter(e -> e.getType() == type && changeId.equals(e.getChangeId()))
                .collect(Collectors.toList());
        assertEquals(1, matched.size(), "expected one " + type + " for " + changeId + " but got " + events);
        return matched.get(0);
    }

    private String stringValue(String sql) {
        return jdbcTemplate.findFirst(SQL.begin().append(sql).end(), (r, n, c) -> r.getString(0));
    }

    private long longValue(String sql) {
        Long value = jdbcTemplate.findLong(SQL.begin().append(sql).end(), -1L);
        return value == null ? -1L : value;
    }

    private void createSimpleTable(String table) {
        executeSql("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY, name VARCHAR(20))");
    }

    private void createPeopleTable(String table) {
        executeSql("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY, name VARCHAR(50),"
                + " active BOOLEAN, score DECIMAL(10,2), born DATE, created_at TIMESTAMP,"
                + " note VARCHAR(100))");
    }

    private LoadDataChange allTypesLoad(String id, String table, String deleteKey) {
        LoadDataChange load = load(id, table, "load-data-metrics.csv",
                List.of(col("id", LoadDataColumnType.NUMERIC),
                        col("name", LoadDataColumnType.STRING),
                        col("active", LoadDataColumnType.BOOLEAN),
                        col("score", LoadDataColumnType.NUMERIC),
                        col("born", LoadDataColumnType.DATE),
                        col("created_at", LoadDataColumnType.TIMESTAMP),
                        col("note", LoadDataColumnType.STRING)));
        load.setDeleteKey(deleteKey);
        load.setBatchSize(1);
        return load;
    }

    private LoadDataChange simpleHeaderLoad(String id, String table, String file,
                                            LoadDataColumnModel... columns) {
        return load(id, table, file, Arrays.asList(columns));
    }

    private LoadDataChange load(String id, String table, String file, List<LoadDataColumnModel> columns) {
        LoadDataChange load = new LoadDataChange();
        load.setId(id);
        load.setType(LOAD_DATA);
        load.setTableName(table);
        load.setFile(DIR + file);
        load.setRelativeToMigrationFile(false);
        load.setColumns(columns);
        return load;
    }

    private static LoadDataColumnModel col(String name, LoadDataColumnType type) {
        LoadDataColumnModel column = new LoadDataColumnModel();
        column.setName(name);
        column.setType(type);
        return column;
    }

    private static LoadDataColumnModel header(String name, String header, LoadDataColumnType type) {
        LoadDataColumnModel column = col(name, type);
        column.setHeader(header);
        return column;
    }

    private static LoadDataColumnModel optional(String name, LoadDataColumnType type) {
        LoadDataColumnModel column = col(name, type);
        column.setOptional(Boolean.TRUE);
        return column;
    }

    private static LoadDataColumnModel indexed(String name, LoadDataColumnType type, int index) {
        LoadDataColumnModel column = col(name, type);
        column.setIndex(index);
        return column;
    }

    private DbMigrationModel migration(String version, DbChangeModel... changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("loadData binding " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(changes)));
        return migration;
    }

    private CreateTableChange createTable(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(Collections.singletonList(column));
        return change;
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
}
