/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
package io.nop.db.migration.core;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.commons.type.StdSqlType;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.InsertColumnModel;
import io.nop.db.migration.model.InsertDataChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 3 log field contract (plan 2682 WI20, D3): every migration state transition is
 * locatable in the logs by {@code querySpace / version / state / durationMs} on the default
 * SLF4J face; the unified {@code nop.db.migration.} message prefix has no legacy
 * {@code nop.db-migration.} residue in main sources; and the {@link MigrationEvent} payload
 * carries exactly the frozen whitelisted field set (no statement text, parameter values,
 * before-image content, connection strings or credentials).
 */
class TestMigrationLogFieldContract extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String NEW_PREFIX = "nop.db.migration.";
    private static final String OLD_PREFIX = "nop.db-migration.";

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

    @Test
    void testMigrationStateTransitionLogLineLocatesAllContractFields() {
        executeSql("CREATE TABLE lf_t (id INT PRIMARY KEY, name VARCHAR(100))");
        DbMigrationModel migration = migration("1.0.0",
                changes(insertData("c0", "lf_t", 1, "lf-sentinel-value")));

        List<ILoggingEvent> events = capture(() -> engine.migrate(context(migration)));

        String line = events.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(message -> message.contains(NEW_PREFIX + "event:")
                        && message.contains("type=MIGRATION_SUCCEEDED"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no MIGRATION_SUCCEEDED log line: " + events));

        assertTrue(line.contains("querySpace=" + QS), line);
        assertTrue(line.contains("version=1.0.0"), line);
        assertTrue(line.contains("to=" + LedgerStates.SUCCEEDED), line);
        assertTrue(line.contains("durationMs="), line);
        assertFalse(line.contains(OLD_PREFIX), line);

        // the FAILED edge is locatable the same way (asserted inside the sentinel gate's
        // failure case, which shares this contract via the same event face)
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testOldPrefixHasNoResidueInMainSources() {
        Path mainJava = Paths.get("src", "main", "java");
        assertTrue(Files.isDirectory(mainJava), "test must run with the module as working dir: "
                + mainJava.toAbsolutePath());
        try (Stream<Path> files = Files.walk(mainJava)) {
            List<String> offenders = new ArrayList<>();
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                try {
                    String content = Files.readString(path);
                    if (content.contains(OLD_PREFIX)) {
                        offenders.add(path.toString());
                    }
                } catch (IOException e) {
                    throw new AssertionError("cannot read " + path, e);
                }
            });
            assertTrue(offenders.isEmpty(),
                    "legacy log prefix residue in main sources: " + offenders);
        } catch (IOException e) {
            throw new AssertionError("cannot walk " + mainJava, e);
        }
    }

    @Test
    void testEventPayloadCarriesExactlyTheWhitelistedFieldSet() {
        List<String> actual = new ArrayList<>();
        for (Field field : MigrationEvent.class.getDeclaredFields()) {
            actual.add(field.getName());
        }
        Collections.sort(actual);
        List<String> expected = Arrays.asList(
                "changeId", "changeType", "dataRows", "durationMs", "errorCode", "fromState",
                "insertedRows", "processedRows", "querySpace", "sourceBytes", "timestamp",
                "toState", "type", "version");
        assertEquals(expected, actual,
                "the MigrationEvent payload field set is a frozen contract: no statement text, "
                        + "parameter values, before-image content, connection strings or credentials");

        // and the built payload really carries only identifier-shaped values
        MigrationEvent event = MigrationEvent.builder(MigrationEventType.MIGRATION_SUCCEEDED)
                .querySpace(QS).version("1.0.0").changeId("c0").changeType("insertData")
                .fromState(LedgerStates.RUNNING).toState(LedgerStates.SUCCEEDED)
                .durationMs(5L).build();
        assertNotNull(event.getDurationMs());
        assertTrue(event.getDurationMs() >= 0L);
        assertNotNull(event.getToState());
    }

    // ==================================================================
    // helpers (mirrors of the module test conventions)
    // ==================================================================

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

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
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
        migration.setDescription("log field contract " + version);
        migration.setChangeset(new ArrayList<>(changes));
        return migration;
    }

    private static List<DbChangeModel> changes(DbChangeModel... changes) {
        return new ArrayList<>(Arrays.asList(changes));
    }

    private static InsertDataChange insertData(String id, String table, Number idValue,
                                               String nameValue) {
        InsertDataChange change = new InsertDataChange();
        change.setId(id);
        change.setType("insertData");
        change.setTableName(table);
        InsertColumnModel idColumn = new InsertColumnModel();
        idColumn.setName("id");
        idColumn.setValueNumeric(idValue);
        InsertColumnModel nameColumn = new InsertColumnModel();
        nameColumn.setName("name");
        nameColumn.setValue(nameValue);
        change.setColumns(new ArrayList<>(Arrays.asList(idColumn, nameColumn)));
        return change;
    }
}
