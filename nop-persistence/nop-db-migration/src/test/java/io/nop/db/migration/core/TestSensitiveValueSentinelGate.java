/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.OrmTestSupport;
import io.nop.orm.IOrmTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 3 sensitive-value sentinel gate (plan 2682 WI20, F6/D3): fixtures carry sentinel
 * tokens in parameter values, data values, exception messages and escape-hatch statement
 * text; after migrate, none of the tokens may appear in any log line of the module. The
 * matrix covers (a) success with before-image capture on, (b) the failure path whose typed
 * exception message embeds the sentinel, (c) the sql escape hatch statement with a sentinel
 * literal, and (d) an eql bound value carrying the sentinel.
 */
class TestSensitiveValueSentinelGate extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String BIZ_ORM = "/nop/db-migration/test/orm/biz-customer.orm.xml";
    private static final String ENTITY = "io.nop.db.migration.test.BizCustomer";
    private static final String BIZ_TABLE = "biz_customer";

    /** Unique tokens: any appearance in a log line is a gate violation. */
    private static final String DATA_SENTINEL = "SENTINEL-DATA-zq71x";
    private static final String PARAM_SENTINEL = "SENTINEL-PARAM-zq71x";
    private static final String SQLTEXT_SENTINEL = "SENTINEL_SQLTEXT_zq71x";
    private static final String EXC_SENTINEL = "SENTINEL-EXCMSG-zq71x";

    private OrmTestSupport ormSupport;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ormSupport = OrmTestSupport.create(jdbcTemplate, BIZ_ORM);
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    @AfterEach
    void tearDownOrm() {
        if (ormSupport != null) {
            ormSupport.close();
        }
    }

    // ------------------------------------------------------------------
    // (a) success + before-image capture on: the captured data value never enters the logs
    // ------------------------------------------------------------------

    @Test
    void testSuccessfulMigrationWithBeforeImageCaptureNeverLogsTheDataSentinel() {
        executeSql("CREATE TABLE " + BIZ_TABLE + " (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
        executeSql("INSERT INTO " + BIZ_TABLE + " (ID, NAME) VALUES (1, '" + DATA_SENTINEL + "')");
        DbMigrationModel migration = migration("1.0.0", changes(deleteData("c0", BIZ_TABLE, "id = 1")));

        MigrationEngine engine = engineWithBeforeImage(
                BeforeImage.captured(BeforeImageRequirement.STRUCTURE_AND_DATA));
        List<ILoggingEvent> events = capture(() -> engine.migrate(context(migration)));

        assertEquals(LedgerStates.SUCCEEDED, store().loadHistory("1.0.0").getState());
        assertNoSentinelInLogs(events, DATA_SENTINEL);
    }

    // ------------------------------------------------------------------
    // (b) failure path: the typed exception message embeds the sentinel; the logs never do
    // ------------------------------------------------------------------

    @Test
    void testFailedMigrationExceptionMessageSentinelNeverEntersTheLogs() {
        // the statement fails and H2's error message carries the sentinel table name
        String body = "CREATE TABLE " + EXC_SENTINEL + "_broken_t (id INT";
        DbMigrationModel migration = migration("1.0.0", changes(sql("c0", body)));

        List<ILoggingEvent> events = new ArrayList<>();
        NopException error = captureThrow(events, () -> engine().migrate(context(migration)));

        assertNotNull(error);
        // design 04 §九 (WI22 Fix): the ledger errorMessage is a persistent channel and
        // carries only a typed summary (errorCode + exception type); the raw failure
        // message with the sentinel must never reach it, and the logs never carry it
        String ledgerMessage = store().loadHistory("1.0.0").getErrorMessage();
        assertNotNull(ledgerMessage);
        assertFalse(String.valueOf(ledgerMessage).contains(EXC_SENTINEL),
                "the ledger errorMessage must not carry raw exception text, got: " + ledgerMessage);
        assertTrue(String.valueOf(ledgerMessage).contains(error.getErrorCode()),
                "the ledger errorMessage must carry the typed errorCode, got: " + ledgerMessage);

        assertNoSentinelInLogs(events, EXC_SENTINEL);
        assertEquals(LedgerStates.FAILED, store().loadHistory("1.0.0").getState());
    }

    // ------------------------------------------------------------------
    // (c) sql escape hatch statement with a sentinel literal (succeeds)
    // ------------------------------------------------------------------

    @Test
    void testEscapeHatchStatementSentinelLiteralNeverEntersTheLogs() {
        DbMigrationModel migration = migration("1.0.0",
                changes(sql("c0", "CREATE TABLE " + SQLTEXT_SENTINEL.toLowerCase() + "_esc_t (id INT)")));

        List<ILoggingEvent> events = capture(() -> engine().migrate(context(migration)));

        assertTrue(tableExists(SQLTEXT_SENTINEL.toLowerCase() + "_esc_t"),
                "the escape hatch statement executed");
        assertEquals(LedgerStates.SUCCEEDED, store().loadHistory("1.0.0").getState());
        assertNoSentinelInLogs(events, SQLTEXT_SENTINEL);
    }

    // ------------------------------------------------------------------
    // (d) eql bound value carries the sentinel
    // ------------------------------------------------------------------

    @Test
    void testEqlBoundValueSentinelNeverEntersTheLogs() {
        executeSql("CREATE TABLE " + BIZ_TABLE + " (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
        DbMigrationModel migration = migration("1.0.0",
                changes(eql("c0", "insert into " + ENTITY + "(id, name) values(1, '" + PARAM_SENTINEL + "')")));

        List<ILoggingEvent> events = capture(() -> engine().migrate(context(migration)));

        assertEquals(1, countRows(BIZ_TABLE), "the eql insert ran");
        assertEquals(LedgerStates.SUCCEEDED, store().loadHistory("1.0.0").getState());
        assertNoSentinelInLogs(events, PARAM_SENTINEL);
    }

    // ------------------------------------------------------------------
    // gate mechanics
    // ------------------------------------------------------------------

    private void assertNoSentinelInLogs(List<ILoggingEvent> events, String... sentinels) {
        List<String> lines = new ArrayList<>();
        for (ILoggingEvent event : events) {
            lines.add(event.getFormattedMessage());
        }
        for (String sentinel : sentinels) {
            for (String line : lines) {
                assertFalse(line.contains(sentinel),
                        "sensitive sentinel leaked into the logs [" + sentinel + "]: " + line);
            }
            assertFalse(lines.isEmpty(), "the gate observed no log lines at all");
        }
    }

    private interface Captured {
        void run();
    }

    private List<ILoggingEvent> capture(Captured action) {
        Logger logger = (Logger) LoggerFactory.getLogger("io.nop.db.migration");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list;
    }

    private NopException captureThrow(List<ILoggingEvent> sink, Captured action) {
        Logger logger = (Logger) LoggerFactory.getLogger("io.nop.db.migration");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
            return null;
        } catch (NopException e) {
            return e;
        } finally {
            logger.detachAppender(appender);
            sink.addAll(appender.list);
        }
    }

    private MigrationEngine engine() {
        return new MigrationEngine();
    }

    private MigrationLedgerStore store() {
        return new MigrationLedgerStore(jdbcTemplate, QS);
    }

    private MigrationEngine engineWithBeforeImage(BeforeImage answer) {
        return new MigrationEngine() {
            @Override
            protected MigrationCommandSession newCommandSession(MigrationContext context,
                                                                MigrationLedgerStore store) {
                return new MigrationCommandSession(context, store, new IBeforeImageProvider() {
                    @Override
                    public BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement) {
                        return answer;
                    }
                });
            }
        };
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        // the matrix deliberately uses the sql escape hatch and eql together
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setOrmTemplate(ormSupport.getOrmTemplate());
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setAllowExisting(true);
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("sentinel gate " + version);
        migration.setChangeset(new ArrayList<>(changes));
        return migration;
    }

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
    }

    private static DeleteDataChange deleteData(String id, String table, String where) {
        DeleteDataChange change = new DeleteDataChange();
        change.setId(id);
        change.setType("deleteData");
        change.setTableName(table);
        change.setWhere(where);
        return change;
    }

    private static SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setReason("sentinel gate");
        return change;
    }

    private static EqlChange eql(String id, String body) {
        EqlChange change = new EqlChange();
        change.setId(id);
        change.setType(EqlChange.CHANGE_TYPE);
        change.setBody(body);
        return change;
    }
}
