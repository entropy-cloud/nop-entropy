/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.dao.DaoErrors;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageData;
import io.nop.db.migration.api.BeforeImageDocument;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.DmlStatement;
import io.nop.db.migration.api.IBeforeImageContentAccess;
import io.nop.db.migration.api.InverseChangeContext;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.OrmTestSupport;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.render.MigrationRenderer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Capture, storage, bounds and serialization of the before-image (plan D4/D6).
 */
class TestBeforeImageCapture extends BeforeImageTestSupport {

    // ------------------------------------------------------------------
    // structure
    // ------------------------------------------------------------------

    @Test
    void testDropColumnCapturesColumnTypeAndDeclaresUnavailableAspects() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        AlterColumnChange change = alterColumnType("c0", BIZ_TABLE, "NAME", StdSqlType.INTEGER);
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        NopDbMigrationChange header = capture(context, row, change, 0);

        assertEquals("CAPTURED", header.getBeforeImageStatus());
        assertEquals("STRUCTURE", header.getBeforeImageKind());
        BeforeImageDocument document = document(header);
        assertEquals("VARCHAR", document.aspectValue("column:NAME:type"));
        assertNotNull(document.aspectValue("table.columns"));
        assertTrue(document.aspectValue("table.columns").contains("NAME"));
        for (String aspect : List.of("nullable", "default", "size", "precision", "comment", "primaryKey")) {
            io.nop.db.migration.api.BeforeImageAspect entry =
                    document.findAspect("column:NAME:" + aspect);
            assertNotNull(entry, aspect);
            assertEquals(io.nop.db.migration.api.BeforeImageAspect.Status.UNAVAILABLE, entry.getStatus());
            assertEquals(BeforeImageCapturer.SOURCE_SCHEMA_META, entry.getRequiredSource());
        }
    }

    // ------------------------------------------------------------------
    // minimal column projections
    // ------------------------------------------------------------------

    @Test
    void testUpdateCapturesOnlyUpdatedColumnsAndPrimaryKey() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        UpdateDataChange change = updateData("c0", BIZ_TABLE, "id = 1", "name", "Bob");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        NopDbMigrationChange header = capture(newContext(List.of()), row, change, 0);

        BeforeImageData data = document(header).getData();
        assertEquals(List.of("name", "id"), columnNames(data));
        assertEquals("Alice", data.getRows().get(0).get(data.columnIndex("name")).getValue());
        assertEquals("1", data.getRows().get(0).get(data.columnIndex("id")).getValue());
        assertFalse(columnNames(data).contains("note"));
        assertFalse(columnNames(data).contains("amount"));
        assertFalse(columnNames(data).contains("createdAt"));
    }

    @Test
    void testDeleteCapturesTheWholeRow() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        NopDbMigrationChange header = capture(newContext(List.of()), row, change, 0);

        BeforeImageData data = document(header).getData();
        assertEquals(List.of("id", "name", "amount", "createdAt", "note"), columnNames(data));
        assertEquals(1, data.getRowCount());
    }

    @Test
    void testInsertCapturesOnlyThePrimaryKey() {
        insertCustomer(7L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = insertData("c0", BIZ_TABLE, "id", 7L, "name", "Alice");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        NopDbMigrationChange header = capture(newContext(List.of()), row, change, 0);

        BeforeImageData data = document(header).getData();
        assertEquals(List.of("id"), columnNames(data));
        assertEquals(List.of("id"), data.getKeyColumns());
        assertEquals("7", data.getRows().get(0).get(0).getValue());
    }

    @Test
    void testDropColumnCapturesDroppedColumnAndPrimaryKey() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = dropColumn("c0", BIZ_TABLE, "NOTE");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        NopDbMigrationChange header = capture(newContext(List.of()), row, change, 0);

        BeforeImageData data = document(header).getData();
        assertEquals(List.of("note", "id"), columnNames(data));
        assertEquals("note", data.getRows().get(0).get(data.columnIndex("note")).getValue());
    }

    // ------------------------------------------------------------------
    // typed NOT_CAPTURED
    // ------------------------------------------------------------------

    @Test
    void testLegacySqlPredicateIsTypedNotCaptured() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = updateData("c0", BIZ_TABLE, "ID = 1", "name", "Bob");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        context.setParseMode(MigrationParseMode.LEGACY);
        NopDbMigrationChange header = capture(context, row, change, 0);

        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("legacy SQL"));
        assertNull(loadContent(header));
    }

    @Test
    void testNoOrmRuntimeIsTypedNotCaptured() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        context.setOrmTemplate(null);
        NopDbMigrationChange header = capture(context, row, change, 0);

        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("no ORM runtime"));
        assertNull(loadContent(header));
    }

    @Test
    void testNoEntityMappingIsTypedNotCaptured() {
        DbChangeModel change = deleteData("c0", "unmapped_table", "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        NopDbMigrationChange header = capture(newContext(List.of()), row, change, 0);

        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("no ORM entity mapping"));
        assertNull(loadContent(header));
    }

    @Test
    void testGeneratedKeyInsertIsTypedNotCaptured() {
        DbChangeModel change = insertData("c0", BIZ_TABLE, "name", "Alice");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        NopDbMigrationChange header = capture(newContext(List.of()), row, change, 0);

        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("generated key"));
    }

    // ------------------------------------------------------------------
    // bounds
    // ------------------------------------------------------------------

    @Test
    void testRowLimitIsProbedWithMaxRowsPlusOne() {
        for (long id = 1; id <= 3; id++) {
            insertCustomer(id, "row" + id, "1.00", "2026-01-02T03:04:05", null);
        }
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id > 0");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        context.setBeforeImageLimits(new BeforeImageLimits(2, 1024 * 1024, 1024 * 1024));

        NopDbMigrationChange header = capture(context, row, change, 0);
        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("row limit of 2"));
        assertNull(loadContent(header), "no partial image is stored");

        context.setBeforeImageLimits(new BeforeImageLimits(3, 1024 * 1024, 1024 * 1024));
        header = capture(context, row, change, 0);
        assertEquals("CAPTURED", header.getBeforeImageStatus());
        assertEquals(3, document(header).getData().getRowCount());
    }

    @Test
    void testByteLimitBoundary() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        context.setBeforeImageLimits(new BeforeImageLimits(100, 1024 * 1024, 1024 * 1024));

        NopDbMigrationChange header = capture(context, row, change, 0);
        int length = loadContent(header).getBytes(StandardCharsets.UTF_8).length;

        context.setBeforeImageLimits(new BeforeImageLimits(100, length, 1024 * 1024));
        header = capture(context, row, change, 0);
        assertEquals("CAPTURED", header.getBeforeImageStatus(), "exactly max-bytes is captured");

        context.setBeforeImageLimits(new BeforeImageLimits(100, length - 1, 1024 * 1024));
        header = capture(context, row, change, 0);
        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("above the limit"));
        assertNull(loadContent(header));
    }

    @Test
    void testClobCapacityBoundary() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());

        NopDbMigrationChange header = capture(context, row, change, 0);
        int length = loadContent(header).getBytes(StandardCharsets.UTF_8).length;

        context.setBeforeImageLimits(new BeforeImageLimits(100, 1024 * 1024, length));
        header = capture(context, row, change, 0);
        assertEquals("CAPTURED", header.getBeforeImageStatus());

        context.setBeforeImageLimits(new BeforeImageLimits(100, 1024 * 1024, length - 1));
        header = capture(context, row, change, 0);
        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("known dialect capacity"));
        assertNull(loadContent(header));
    }

    @Test
    void testDatabaseRejectionOfTooLongContentIsNotCapturedNotApplyFailure() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        RejectingOnceStore rejecting = new RejectingOnceStore(jdbcTemplate, QS);

        NopDbMigrationChange header = capture(context, newSession(context), rejecting, row, change, 0);

        assertEquals("NOT_CAPTURED", header.getBeforeImageStatus());
        assertTrue(header.getBeforeImageReason().contains("CLOB capacity"));
        assertNull(loadContent(header));
        assertEquals(1, rejecting.rejections);
    }

    // ------------------------------------------------------------------
    // serialization
    // ------------------------------------------------------------------

    @Test
    void testSerializationRoundTripGeneratesTheSameInverse() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        UpdateDataChange change = updateData("c0", BIZ_TABLE, "id = 1", "name", "Bob");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);

        LedgerBeforeImageProvider provider = new LedgerBeforeImageProvider(store);
        BeforeImageKey key = new BeforeImageKey(VERSION, 1, "c0");
        BeforeImage header = provider.lookup(key, BeforeImageRequirement.DATA);
        BeforeImageDocument original = provider.readDocument(key);
        BeforeImageDocument decoded = BeforeImageDocumentCodec.decode(
                BeforeImageDocumentCodec.encode(original), key);

        DbChangeModel first = generate(change, header, key, original);
        DbChangeModel second = generate(change, header, key, decoded);
        DmlStatement firstSql = render(context, first);
        DmlStatement secondSql = render(context, second);

        assertEquals(firstSql.getSql(), secondSql.getSql());
        assertEquals(firstSql.getParams(), secondSql.getParams());
        assertEquals("Alice", firstSql.getParams().get(0));
    }

    // ------------------------------------------------------------------
    // data inverse execution round trips
    // ------------------------------------------------------------------

    @Test
    void testUpdateInverseRestoresTheOldValues() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        UpdateDataChange change = updateData("c0", BIZ_TABLE, "id = 1", "name", "Bob");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);
        DbChangeModel inverse = generate(change, row, context);

        executeSql("UPDATE " + BIZ_TABLE + " SET NAME = 'Bob' WHERE ID = 1");
        engine.executeChange(inverse, context, renderer(context), VERSION, 0);

        assertEquals("Alice", customerName(1L));
    }

    @Test
    void testUpdateInverseOfAPrimaryKeyChangeUsesTheNewKeyAndRestoresTheOld() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        UpdateDataChange change = updateData("c0", BIZ_TABLE, "id = 1", "id", 2L, "name", "Bob");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);
        DbChangeModel inverse = generate(change, row, context);

        executeSql("UPDATE " + BIZ_TABLE + " SET ID = 2, NAME = 'Bob' WHERE ID = 1");
        engine.executeChange(inverse, context, renderer(context), VERSION, 0);

        assertEquals("Alice", customerName(1L));
        assertEquals(1, countCustomers());
    }

    @Test
    void testDeleteInverseReinsertsTheWholeRow() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id = 1");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);
        DbChangeModel inverse = generate(change, row, context);

        executeSql("DELETE FROM " + BIZ_TABLE + " WHERE ID = 1");
        engine.executeChange(inverse, context, renderer(context), VERSION, 0);

        assertEquals("Alice", customerName(1L));
        assertEquals("note", jdbcTemplate.findFirst(io.nop.core.lang.sql.SQL.begin()
                .sql("SELECT NOTE FROM " + BIZ_TABLE + " WHERE ID = 1").end(), (r, n, c) -> r.getString(0)));
    }

    @Test
    void testInsertInverseDeletesTheRowByPrimaryKey() {
        insertCustomer(1L, "Alice", "10.50", "2026-01-02T03:04:05", "note");
        DbChangeModel change = insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);
        DbChangeModel inverse = generate(change, row, context);

        engine.executeChange(inverse, context, renderer(context), VERSION, 0);

        assertEquals(0, countCustomers());
    }

    @Test
    void testMultiRowDataInverseIsTypedRejected() {
        insertCustomer(1L, "Alice", "1.00", "2026-01-02T03:04:05", null);
        insertCustomer(2L, "Bob", "2.00", "2026-01-02T03:04:05", null);
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id > 0");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);

        NopException error = assertThrows(NopException.class, () -> generate(change, row, context));
        assertTrue(error.getMessage().contains("single-row"), error.getMessage());
    }

    // ------------------------------------------------------------------
    // alterColumn
    // ------------------------------------------------------------------

    @Test
    void testAlterColumnTypeInverseUsesTheCapturedOldType() {
        AlterColumnChange change = alterColumnType("c0", BIZ_TABLE, "NAME", StdSqlType.INTEGER);
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);
        AlterColumnChange inverse = (AlterColumnChange) generate(change, row, context);

        assertEquals("NAME", inverse.getColumnName());
        assertEquals(StdSqlType.VARCHAR, inverse.getNewType());
    }

    @Test
    void testAlterColumnWithSizeIsTypedRejected() {
        AlterColumnChange change = alterColumnType("c0", BIZ_TABLE, "NAME", StdSqlType.VARCHAR);
        change.setNewSize(50);
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);

        NopException error = assertThrows(NopException.class, () -> generate(change, row, context));
        assertTrue(error.getMessage().contains("size"), error.getMessage());
    }

    @Test
    void testDropColumnInverseIsStillTypedRejected() {
        DbChangeModel change = dropColumn("c0", BIZ_TABLE, "NOTE");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());
        capture(context, row, change, 0);

        NopException error = assertThrows(NopException.class, () -> generate(change, row, context));
        assertTrue(error.getMessage().contains("BEFORE_IMAGE_STRUCTURE"), error.getMessage());
    }

    // ------------------------------------------------------------------
    // sensitive content
    // ------------------------------------------------------------------

    @Test
    void testContentNeverAppearsInToStringLogsOrExceptionMessages() {
        String sentinel = "SENTINEL-SECRET-42";
        insertCustomer(1L, sentinel, "10.50", "2026-01-02T03:04:05", sentinel);
        insertCustomer(2L, sentinel, "20.50", "2026-01-02T03:04:05", sentinel);
        DbChangeModel change = deleteData("c0", BIZ_TABLE, "id > 0");
        NopDbMigrationChange row = insertRunningRow(VERSION, 1, 0, change);
        MigrationContext context = newContext(List.of());

        Logger logger = (Logger) LoggerFactory.getLogger("io.nop.db.migration");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            capture(context, row, change, 0);
            BeforeImageDocument document = document(row);
            assertFalse(document.toString().contains(sentinel));
            assertFalse(document.getData().toString().contains(sentinel));
            assertFalse(document.getData().getRows().get(0).get(0).toString().contains(sentinel));
            assertFalse(row.toString().contains(sentinel));
        } finally {
            logger.detachAppender(appender);
        }
        for (ILoggingEvent event : appender.list) {
            assertFalse(event.getFormattedMessage().contains(sentinel),
                    "the before-image content never reaches a log: " + event.getFormattedMessage());
        }

        // an exception of the inverse rejection carries the reason, never the row content
        NopException error = assertThrows(NopException.class, () -> generate(change, row, context));
        assertFalse(error.getMessage().contains(sentinel));
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private BeforeImageDocument document(NopDbMigrationChange header) {
        return BeforeImageDocumentCodec.decode(loadContent(header),
                new BeforeImageKey(header.getVersion(), header.getAttempt(), header.getChangeId()));
    }

    private DbChangeModel generate(DbChangeModel forward, NopDbMigrationChange row,
                                   MigrationContext context) {
        LedgerBeforeImageProvider provider = new LedgerBeforeImageProvider(store);
        BeforeImageKey key = new BeforeImageKey(row.getVersion(), row.getAttempt(), row.getChangeId());
        BeforeImage header = provider.lookup(key, BeforeImageRequirement.DATA);
        return generate(forward, header, key, provider.readDocument(key));
    }

    private DbChangeModel generate(DbChangeModel forward, BeforeImage header, BeforeImageKey key,
                                   BeforeImageDocument document) {
        IBeforeImageContentAccess access = k -> document;
        InverseChangeContext context = new InverseChangeContext(forward, VERSION, 0,
                key.getApplyAttempt(), header, ormTemplate.getOrmModel(), access);
        return engine.getHandlerRegistry().get(forward.getType()).getInverseGenerator().generate(context);
    }

    private MigrationRenderer renderer(MigrationContext context) {
        return new MigrationRenderer(engine.getHandlerRegistry(), context, dialect);
    }

    private DmlStatement render(MigrationContext context, DbChangeModel change) {
        List<MigrationStatement> statements = renderer(context).render(change, VERSION, 0);
        assertEquals(1, statements.size());
        return (DmlStatement) statements.get(0);
    }

    private String customerName(long id) {
        return jdbcTemplate.findFirst(io.nop.core.lang.sql.SQL.begin()
                .sql("SELECT NAME FROM " + BIZ_TABLE + " WHERE ID = ").param(id).end(),
                (r, n, c) -> r.getString(0));
    }

    private static List<String> columnNames(BeforeImageData data) {
        return data.getColumns().stream().map(c -> c.getName()).collect(Collectors.toList());
    }

    /** A store whose first before-image write is rejected with the typed data-exception error. */
    private static final class RejectingOnceStore extends MigrationLedgerStore {
        int rejections;

        RejectingOnceStore(IJdbcTemplate jdbcTemplate, String querySpace) {
            super(jdbcTemplate, querySpace);
        }

        @Override
        public void updateBeforeImage(NopDbMigrationChange row, String status, String kind,
                                      String reason, String content) {
            if (rejections == 0) {
                rejections++;
                throw new NopException(DaoErrors.ERR_SQL_DATA_EXCEPTION);
            }
            super.updateBeforeImage(row, status, kind, reason, content);
        }
    }
}
