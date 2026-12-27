/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.nop.commons.metrics.GlobalMeterRegistry;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import io.nop.commons.type.StdSqlType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 4 wiring proof of the metrics face (plan 2682 WI20, D2 / design 04 §九): the five
 * design meters are really incremented inside a migrate run — read back from the meter
 * registry against the execution facts, not merely registered. Each test binds an isolated
 * {@link SimpleMeterRegistry} through the engine test seam; the unsafe-sql meter is fed at
 * the executor against {@link GlobalMeterRegistry#instance()} and asserted as a delta.
 */
class TestMigrationMetricsWiring extends AbstractMigrationTestCase {

    private static final String QS = "default";

    private MigrationEngine engine;
    private MigrationLedgerStore store;
    private MeterRegistry registry;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        registry = new SimpleMeterRegistry();
        engine = new MigrationEngine();
        engine.resetMetrics(registry);
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    // ------------------------------------------------------------------
    // the naming SSOT: the five meter names are verbatim design 04:406-410
    // ------------------------------------------------------------------

    @Test
    void testMetricNamesMatchDesign04Section9Verbatim() {
        assertEquals("nop.db.migration.command", MigrationMetrics.METRIC_COMMAND);
        assertEquals("nop.db.migration.migration", MigrationMetrics.METRIC_MIGRATION);
        assertEquals("nop.db.migration.change", MigrationMetrics.METRIC_CHANGE);
        assertEquals("nop.db.migration.dirty", MigrationMetrics.METRIC_DIRTY);
        assertEquals("nop.db.migration.unsafe-sql", MigrationMetrics.METRIC_UNSAFE_SQL);
    }

    // ------------------------------------------------------------------
    // successful migrate: command counter, migration timer, change timer, dirty gauge
    // ------------------------------------------------------------------

    @Test
    void testMigrateSuccessIncrementsCommandMigrationAndChangeMeters() {
        List<DbMigrationModel> migrations = List.of(
                migration("1.0.0", List.of(createTable("c1", "met_ok_one_t"))),
                migration("2.0.0", List.of(createTable("c2", "met_ok_two_t"))));

        assertTrue(engine.migrate(context(migrations)).isSuccess());

        // command counter: exactly one finished migrate command for this querySpace
        assertEquals(1.0, commandCounter("migrate", "SUCCEEDED").count(), 0.0);

        // migration timer: one VERSIONED terminal SUCCEEDED edge per migration
        Timer migrationTimer = migrationTimer(MigrationMetrics.TYPE_VERSIONED,
                LedgerStates.SUCCEEDED);
        assertEquals(2L, migrationTimer.count());
        assertTrue(migrationTimer.totalTime(TimeUnit.MILLISECONDS) >= 0.0);

        // change timer: one createTable SUCCEEDED edge per change
        assertEquals(2L, changeTimer("createTable", LedgerStates.SUCCEEDED).count());

        // dirty gauge: a clean run never raises the dirty balance
        assertEquals(0.0, registry.get(MigrationMetrics.METRIC_DIRTY).gauge().value(), 0.0);
    }

    @Test
    void testRepeatableMigrationCarriesTheRepeatableTypeTag() {
        List<DbMigrationModel> migrations = List.of(
                migration("R__metrics_rep", List.of(createTable("c1", "met_rep_t"))));

        assertTrue(engine.migrate(context(migrations)).isSuccess());

        assertEquals(1L, migrationTimer(MigrationMetrics.TYPE_REPEATABLE,
                LedgerStates.SUCCEEDED).count());
        org.junit.jupiter.api.Assertions.assertNull(registry.find(MigrationMetrics.METRIC_MIGRATION)
                        .tag("type", MigrationMetrics.TYPE_VERSIONED)
                        .tag("state", LedgerStates.SUCCEEDED).timer(),
                "a repeatable-only run creates no VERSIONED terminal meter");
    }

    // ------------------------------------------------------------------
    // failure path: FAILED command counter + FAILED terminal timers
    // ------------------------------------------------------------------

    @Test
    void testFailedMigrationRecordsFailedCommandCounterAndFailedTimers() {
        DbMigrationModel migration = migration("1.0.0",
                List.of(sql("c0", "CREATE TABLE met_fail_broken_t (id INT")));

        assertThrows(Exception.class, () -> engine.migrate(context(List.of(migration))));

        assertEquals(LedgerStates.FAILED, store.loadHistory("1.0.0").getState());
        assertEquals(1.0, commandCounter("migrate", "FAILED").count(), 0.0);
        assertEquals(1L, migrationTimer(MigrationMetrics.TYPE_VERSIONED,
                LedgerStates.FAILED).count());
        assertEquals(1L, changeTimer("sql", LedgerStates.FAILED).count());
    }

    // ------------------------------------------------------------------
    // dirty branch: gauge rises and the DIRTY terminal edge is timed
    // ------------------------------------------------------------------

    @Test
    void testDirtyBranchRaisesTheDirtyGaugeAndRecordsTheDirtyTimer() {
        // a non-compensable failure (the executed prefix cannot be undone): the history row
        // lands DIRTY exactly like TestFailureDisposition's non-compensable fixture
        DbMigrationModel migration = migration("1.0.0",
                List.of(sql("c0", "CREATE TABLE met_dirty_t (id INT)"),
                        sql("c1", "CREATE TABLE met_dirty_broken_t (id INT")));

        assertThrows(Exception.class, () -> engine.migrate(context(List.of(migration))));

        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());
        assertEquals(1.0, registry.get(MigrationMetrics.METRIC_DIRTY).gauge().value(), 0.0);
        assertEquals(1L, migrationTimer(MigrationMetrics.TYPE_VERSIONED,
                LedgerStates.DIRTY).count());
    }

    // ------------------------------------------------------------------
    // unsafe-sql counter: every escape-hatch use counts (design 04 §11)
    // ------------------------------------------------------------------

    @Test
    void testEscapeHatchUseIncrementsTheUnsafeSqlCounter() {
        double before = unsafeSqlCount();
        DbMigrationModel migration = migration("1.0.0",
                List.of(sql("c0", "CREATE TABLE met_escape_t (id INT)"),
                        sql("c1", "CREATE TABLE met_escape_two_t (id INT)")));

        assertTrue(engine.migrate(context(migrations(migration))).isSuccess());
        assertTrue(tableExists("met_escape_t"));

        // two escape-hatch statements executed -> the counter moved by two
        assertEquals(2.0, unsafeSqlCount() - before, 0.0);
    }

    private static List<DbMigrationModel> migrations(DbMigrationModel... models) {
        return List.of(models);
    }

    private double unsafeSqlCount() {
        return GlobalMeterRegistry.instance().counter(MigrationMetrics.METRIC_UNSAFE_SQL).count();
    }

    private io.micrometer.core.instrument.Counter commandCounter(String command, String state) {
        return registry.get(MigrationMetrics.METRIC_COMMAND)
                .tag("command", command)
                .tag("state", state)
                .tag("querySpace", QS)
                .counter();
    }

    private Timer migrationTimer(String type, String state) {
        return registry.get(MigrationMetrics.METRIC_MIGRATION)
                .tag("type", type)
                .tag("state", state)
                .timer();
    }

    private Timer changeTimer(String changeType, String state) {
        return registry.get(MigrationMetrics.METRIC_CHANGE)
                .tag("changeType", changeType)
                .tag("state", state)
                .timer();
    }

    // ------------------------------------------------------------------
    // helpers (same fixture shape as TestMigrationEventWiring)
    // ------------------------------------------------------------------

    private MigrationContext context(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(migrations));
        return context;
    }

    private DbMigrationModel migration(String version, List<DbChangeModel> changes) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(changes));
        return migration;
    }

    private static CreateTableChange createTable(String id, String tableName) {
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

    private static SqlChange sql(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        change.setReason("metrics wiring");
        return change;
    }
}
