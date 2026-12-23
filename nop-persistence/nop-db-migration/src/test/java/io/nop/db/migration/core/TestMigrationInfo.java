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
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.sql.SQL;
import io.nop.dataset.IDataRow;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_BASELINE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_FAKE;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_IGNORED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_MARKED_RAN;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN;
import static io.nop.db.migration.core.MigrationInfoEntry.FLAG_ROLLING_BACK;
import static io.nop.db.migration.core.MigrationInfoState.APPLIED;
import static io.nop.db.migration.core.MigrationInfoState.BASELINE;
import static io.nop.db.migration.core.MigrationInfoState.DIRTY;
import static io.nop.db.migration.core.MigrationInfoState.FAILED;
import static io.nop.db.migration.core.MigrationInfoState.FUTURE;
import static io.nop.db.migration.core.MigrationInfoState.IGNORED;
import static io.nop.db.migration.core.MigrationInfoState.MARKED_RAN;
import static io.nop.db.migration.core.MigrationInfoState.MISSING;
import static io.nop.db.migration.core.MigrationInfoState.OUT_OF_ORDER;
import static io.nop.db.migration.core.MigrationInfoState.PENDING;
import static io.nop.db.migration.core.MigrationInfoState.ROLLED_BACK;
import static io.nop.db.migration.core.MigrationInfoState.RUNNING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The twelve {@code info} display states, their derivation priorities and the read-only
 * command (plan D4, design 04 §7.2). Every state has a constructed resolved×ledger case; the
 * priority cases cover the ones the plain matrix can not show (baseline+fake,
 * filtered+applied, PENDING row vs no row below the baseline, ROLLING_BACK, out-of-order
 * vs PENDING, FUTURE vs MISSING) and the output/read-only guarantees are pinned here too.
 */
class TestMigrationInfo extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String V1 = "V1.0.0__create_user";
    private static final String V2 = "V2.0.0__create_order";
    private static final String V3 = "V3.0.0__create_item";
    private static final String R1 = "R__view";

    private MigrationEngine engine;
    private MigrationLedgerStore store;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngine();
        store = new MigrationLedgerStore(jdbcTemplate, QS);
    }

    // ------------------------------------------------------------------
    // the vocabulary itself
    // ------------------------------------------------------------------

    @Test
    void testVocabularyHasTheTwelveDesignStates() {
        assertEquals(List.of(
                PENDING, APPLIED, FAILED, DIRTY, RUNNING, MISSING, FUTURE, OUT_OF_ORDER,
                IGNORED, BASELINE, MARKED_RAN, ROLLED_BACK),
                Arrays.asList(MigrationInfoState.values()),
                "the twelve states are exactly the design 04 §7.2 list, in its order");
    }

    // ------------------------------------------------------------------
    // the full matrix: one constructed case per state
    // ------------------------------------------------------------------

    @Test
    void testTwelveStateMatrix() {
        bootstrapLedger();
        // baseline row: BASELINE (priority 1)
        seedBaseline("V0.5.0__baseline", null);
        // baseline takeover: no row and a PENDING row at or below the baseline
        DbMigrationModel takenOver = migration("V0.4.0__taken", "t_taken");
        DbMigrationModel pendingTakenOver = migration("V0.4.5__pending_taken", "t_pending_taken");
        seed("V0.4.5__pending_taken", LedgerStates.PENDING, pendingTakenOver);
        // pending versioned file below the highest applied version: OUT_OF_ORDER
        DbMigrationModel outOfOrder = migration("V1.0.0__out_of_order", "t_out_of_order");
        // one row per ledger state
        DbMigrationModel applied = migration("V2.0.0__applied", "t_applied");
        seedApplied("V2.0.0__applied", applied);
        DbMigrationModel failed = migration("V3.0.0__failed", "t_failed");
        seed("V3.0.0__failed", LedgerStates.FAILED, failed);
        DbMigrationModel dirty = migration("V4.0.0__dirty", "t_dirty");
        seed("V4.0.0__dirty", LedgerStates.DIRTY, dirty);
        DbMigrationModel running = migration("V5.0.0__running", "t_running");
        seed("V5.0.0__running", LedgerStates.RUNNING, running);
        DbMigrationModel rollingBack = migration("V5.5.0__rolling_back", "t_rolling_back");
        seed("V5.5.0__rolling_back", LedgerStates.ROLLING_BACK, rollingBack);
        // filtered by ignore: IGNORED
        DbMigrationModel ignored = migration("V6.0.0__ignored", "t_ignored");
        ignored.setIgnore(true);
        // MARKED_RAN (non-baseline)
        DbMigrationModel markedRan = migration("V7.0.0__marked_ran", "t_marked_ran");
        seedHistory("V7.0.0__marked_ran", LedgerStates.MARKED_RAN, markedRan, false);
        // ROLLED_BACK
        DbMigrationModel rolledBack = migration("V8.0.0__rolled_back", "t_rolled_back");
        seed("V8.0.0__rolled_back", LedgerStates.ROLLED_BACK, rolledBack);
        // ledger-only applied row below the highest resolved version: MISSING
        seedApplied("V9.0.0__missing", null);
        // ledger-only PENDING row: PENDING (priority 9)
        seed("V7.5.0__orphan_pending", LedgerStates.PENDING, null);
        // the highest resolved version and a repeatable one (PENDING is only reachable above
        // the highest applied version, or for a repeatable migration)
        DbMigrationModel highest = migration("V12.0.0__highest", "t_highest");
        DbMigrationModel repeatable = migration(R1, "t_view");
        // ledger-only applied row above every resolved version: FUTURE
        seedApplied("V13.0.0__future", null);

        MigrationInfoResult result = info(context(takenOver, pendingTakenOver, outOfOrder, applied,
                failed, dirty, running, rollingBack, ignored, markedRan, rolledBack, highest,
                repeatable));

        assertEquals(BASELINE, result.getState("V0.4.0__taken"), "no row, at or below the baseline");
        assertEquals(BASELINE, result.getState("V0.4.5__pending_taken"),
                "a PENDING row at or below the baseline is taken over too");
        assertEquals(BASELINE, result.getState("V0.5.0__baseline"), "the baseline row itself");
        assertEquals(OUT_OF_ORDER, result.getState("V1.0.0__out_of_order"));
        assertEquals(APPLIED, result.getState("V2.0.0__applied"));
        assertEquals(FAILED, result.getState("V3.0.0__failed"));
        assertEquals(DIRTY, result.getState("V4.0.0__dirty"));
        assertEquals(RUNNING, result.getState("V5.0.0__running"));
        assertEquals(RUNNING, result.getState("V5.5.0__rolling_back"),
                "ROLLING_BACK has no own display state: it is RUNNING plus the flag");
        assertTrue(result.getEntry("V5.5.0__rolling_back").hasFlag(FLAG_ROLLING_BACK));
        assertEquals(IGNORED, result.getState("V6.0.0__ignored"));
        assertEquals(MARKED_RAN, result.getState("V7.0.0__marked_ran"));
        assertEquals(ROLLED_BACK, result.getState("V8.0.0__rolled_back"));
        assertEquals(MISSING, result.getState("V9.0.0__missing"));
        assertEquals(PENDING, result.getState("V7.5.0__orphan_pending"),
                "a PENDING ledger row without a file is not a missing migration");
        assertEquals(FUTURE, result.getState("V13.0.0__future"));
        assertEquals(PENDING, result.getState(R1),
                "a repeatable migration above the highest applied version stays PENDING");

        assertEquals(EnumSet.allOf(MigrationInfoState.class),
                EnumSet.copyOf(result.getStates()),
                "no state is left without a constructed case and no case invents a state");
    }

    // ------------------------------------------------------------------
    // priority cases
    // ------------------------------------------------------------------

    @Test
    void testBaselineRowWinsOverFakeAndMarkedRan() {
        bootstrapLedger();
        NopDbMigrationHistory row = history(V1, LedgerStates.MARKED_RAN);
        row.setBaseline(Boolean.TRUE);
        row.setFake(Boolean.TRUE);
        row.setType("BASELINE");
        store.insertHistoryIfAbsent(row);

        MigrationInfoEntry entry = info(context()).getEntry(V1);

        assertEquals(BASELINE, entry.getState(), "priority 1: a baseline row is BASELINE");
        assertTrue(entry.hasFlag(FLAG_BASELINE));
        assertTrue(entry.hasFlag(FLAG_FAKE), "the flags still expose the raw evidence");
        assertTrue(entry.hasFlag(FLAG_MARKED_RAN));
        assertEquals(LedgerStates.MARKED_RAN, entry.getLedgerState());
    }

    @Test
    void testAppliedButFilteredKeepsItsLedgerStateAndOnlyGetsTheIgnoredFlag() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, "t_user");
        migration.setIgnore(true);
        seedApplied(V1, migration);

        MigrationInfoEntry entry = info(context(migration)).getEntry(V1);

        assertEquals(APPLIED, entry.getState(),
                "IGNORED is only the display state of an unapplied filtered migration");
        assertTrue(entry.hasFlag(FLAG_IGNORED));
        assertTrue(entry.isApplied());
        assertEquals(LedgerStates.SUCCEEDED, entry.getLedgerState());
    }

    @Test
    void testMissingVersusFutureAndEmptyResolvedSet() {
        bootstrapLedger();
        seedApplied(V1, null);
        seed("V2.5.0__dirty", LedgerStates.DIRTY, null);
        seed("V3.0.0__pending", LedgerStates.PENDING, null);

        MigrationInfoResult empty = info(context());
        assertEquals(FUTURE, empty.getState(V1),
                "without any resolved version every applied/residual ledger row is FUTURE");
        assertEquals(FUTURE, empty.getState("V2.5.0__dirty"));
        assertEquals(PENDING, empty.getState("V3.0.0__pending"),
                "a PENDING orphan keeps its token instead of pretending to be FUTURE");

        MigrationInfoResult withResolved = info(context(migration(V2, "t_order")));
        assertEquals(MISSING, withResolved.getState(V1),
                "below the highest resolved version the same row is MISSING");
        assertEquals(FUTURE, withResolved.getState("V2.5.0__dirty"));

        seedApplied("V9.0.0__above", null);
        assertEquals(FUTURE, info(context(migration(V2, "t_order"))).getState("V9.0.0__above"));
    }

    @Test
    void testOutOfOrderOutranksPending() {
        bootstrapLedger();
        seedApplied(V2, migration(V2, "t_order"));

        MigrationInfoEntry entry = info(context(migration(V1, "t_user"))).getEntry(V1);

        assertEquals(OUT_OF_ORDER, entry.getState(), "not PENDING: a higher version is applied");
        assertTrue(entry.hasFlag(FLAG_OUT_OF_ORDER));
    }

    @Test
    void testResidualStatesAreNotTakenOverByTheBaseline() {
        bootstrapLedger();
        seedBaseline(V3, null);
        DbMigrationModel dirty = migration(V1, "t_dirty");
        seed(V1, LedgerStates.DIRTY, dirty);
        DbMigrationModel failed = migration(V2, "t_failed");
        seed(V2, LedgerStates.FAILED, failed);

        MigrationInfoResult result = info(context(dirty, failed));

        assertEquals(DIRTY, result.getState(V1),
                "priority 2 only accepts no row or PENDING; DIRTY is reported as DIRTY");
        assertEquals(FAILED, result.getState(V2));
    }

    @Test
    void testOutOfOrderExecutedIsDerivedFromInstalledOn() {
        bootstrapLedger();
        NopDbMigrationHistory low = history(V1, LedgerStates.SUCCEEDED);
        low.setInstalledOn(LocalDateTime.of(2026, 12, 23, 12, 0));
        store.insertHistoryIfAbsent(low);
        NopDbMigrationHistory high = history(V2, LedgerStates.SUCCEEDED);
        high.setInstalledOn(LocalDateTime.of(2026, 12, 23, 11, 0));
        store.insertHistoryIfAbsent(high);

        MigrationInfoEntry entry = info(context(migration(V1, "t_user"), migration(V2, "t_order")))
                .getEntry(V1);

        assertTrue(entry.hasFlag(FLAG_OUT_OF_ORDER_EXECUTED),
                "a lower version installed after a higher one was executed out of order");
        assertFalse(entry.hasFlag(FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN));

        executeSql("UPDATE nop_db_migration_history SET installed_on = TIMESTAMP '2026-12-23 11:00:00' "
                + "WHERE version = '" + V1 + "'");
        assertTrue(info(context(migration(V1, "t_user"), migration(V2, "t_order")))
                        .getEntry(V1).hasFlag(FLAG_OUT_OF_ORDER_EXECUTED_UNKNOWN),
                "an equal timestamp is unknown, never a guess");
    }

    // ------------------------------------------------------------------
    // ordering, uniqueness and the ledger-only fields
    // ------------------------------------------------------------------

    @Test
    void testEntriesAreSortedByTheVersionComparatorWithRepeatablesLast() {
        bootstrapLedger();
        seedApplied("V10.0.0__ten", null);
        seedApplied("V2.0.0__two", null);
        seedApplied("R__b_view", null);
        seedApplied("V1.0.0__one", null);
        seedApplied("R__a_view", null);

        MigrationInfoResult result = info(context());

        List<String> versions = new ArrayList<>();
        for (MigrationInfoEntry entry : result.getEntries()) {
            versions.add(entry.getVersion());
        }
        assertEquals(List.of("V1.0.0__one", "V2.0.0__two", "V10.0.0__ten",
                "R__a_view", "R__b_view"), versions,
                "the version comparator is the only order: numeric versions, repeatables last");
        assertEquals(5, result.getEntries().size(), "one entry per version key");
    }

    @Test
    void testTypesAndLedgerStateAreDerivedPerEntry() {
        bootstrapLedger();
        DbMigrationModel versioned = migration(V1, "t_user");
        seedApplied(V1, versioned);
        DbMigrationModel repeatable = migration(R1, "t_view");
        seedApplied(R1, repeatable);
        seedApplied("V9.0.0__ledger_only", null);

        MigrationInfoResult result = info(context(versioned, repeatable));

        assertEquals(MigrationInfoEntry.Type.VERSIONED, result.getEntry(V1).getType());
        assertEquals(MigrationInfoEntry.Type.REPEATABLE, result.getEntry(R1).getType());
        assertEquals(MigrationInfoEntry.Type.LEDGER_ONLY,
                result.getEntry("V9.0.0__ledger_only").getType());
        assertEquals(LedgerStates.SUCCEEDED, result.getEntry(V1).getLedgerState());
        assertTrue(result.getEntry(V1).isApplied());
        assertFalse(result.getEntry("V9.0.0__ledger_only").hasFlag(FLAG_FAKE));
    }

    @Test
    void testFakeAndMarkedRanFlags() {
        bootstrapLedger();
        DbMigrationModel fake = migration(V1, "t_user");
        NopDbMigrationHistory fakeRow = history(V1, LedgerStates.SUCCEEDED);
        fakeRow.setFake(Boolean.TRUE);
        store.insertHistoryIfAbsent(fakeRow);
        DbMigrationModel marked = migration(V2, "t_order");
        seedHistory(V2, LedgerStates.MARKED_RAN, marked, false);

        MigrationInfoResult result = info(context(fake, marked));

        assertEquals(APPLIED, result.getState(V1));
        assertTrue(result.getEntry(V1).hasFlag(FLAG_FAKE));
        assertEquals(MARKED_RAN, result.getState(V2));
        assertTrue(result.getEntry(V2).hasFlag(FLAG_MARKED_RAN));
        assertFalse(result.getEntry(V2).hasFlag(FLAG_FAKE));
    }

    // ------------------------------------------------------------------
    // output shapes
    // ------------------------------------------------------------------

    @Test
    void testJsonShapeIsFixedAndCarriesNoBeforeImageContent() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, "t_user");
        seedApplied(V1, migration);
        seed("V2.0.0__dirty", LedgerStates.DIRTY, null);

        MigrationInfoResult result = info(context(migration));
        Object parsed = JsonTool.parse(result.toJson());
        assertTrue(parsed instanceof List, "the JSON form is the array of entry objects");
        List<?> entries = (List<?>) parsed;
        assertEquals(2, entries.size());
        Map<?, ?> first = (Map<?, ?>) entries.get(0);
        assertEquals(Set.of("version", "type", "state", "ledgerState", "applied", "flags",
                        "installedOn", "executionTime", "description", "checksum", "checksumVersion",
                        "errorCode", "errorMessage", "repairActions"), first.keySet(),
                "the field set is fixed");
        assertEquals(V1, first.get("version"));
        assertEquals("APPLIED", first.get("state"));
        assertEquals("SUCCEEDED", first.get("ledgerState"));
        assertEquals(Boolean.TRUE, first.get("applied"));
        for (Map<?, ?> entry : (List<Map<?, ?>>) (List<?>) entries) {
            for (Object key : entry.keySet()) {
                String name = String.valueOf(key).toLowerCase();
                assertFalse(name.contains("before") || name.contains("image") || name.contains("data"),
                        "no before-image content and no data value: " + key);
            }
        }
    }

    @Test
    void testTextTableHasTheFixedColumns() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, "t_user");
        seedApplied(V1, migration);

        String text = info(context(migration)).toText();
        String[] lines = text.split("\n");

        assertEquals(2, lines.length);
        for (String column : List.of("version", "type", "state", "applied", "installedOn", "ms",
                "flags", "errorCode", "actions")) {
            assertTrue(lines[0].contains(column), "the header names " + column + ": " + lines[0]);
        }
        assertTrue(lines[1].startsWith(V1), lines[1]);
        assertTrue(lines[1].contains("VERSIONED"));
        assertTrue(lines[1].contains("APPLIED"));
    }

    @Test
    void testEmptyResultShape() {
        MigrationInfoResult result = info(context());

        assertTrue(result.isEmpty());
        assertEquals("version  type  state  applied  installedOn  ms  flags  errorCode  actions",
                result.toText(), "an empty result still prints the header");
        assertEquals("[]", result.toJson());
        assertEquals("default", result.getQuerySpace());
    }

    // ------------------------------------------------------------------
    // read-only guarantee and failure modes
    // ------------------------------------------------------------------

    @Test
    void testInfoWritesNothing() {
        bootstrapLedger();
        DbMigrationModel migration = migration(V1, "t_user");
        seedApplied(V1, migration);
        String history = fingerprint("nop_db_migration_history");
        String changes = fingerprint("nop_db_migration_change");

        info(context(migration));

        assertEquals(history, fingerprint("nop_db_migration_history"), "history rows are untouched");
        assertEquals(changes, fingerprint("nop_db_migration_change"), "change rows are untouched");
    }

    @Test
    void testInfoDoesNotCreateTheLedger() {
        assertFalse(tableExists("nop_db_migration_history"));

        info(context(migration(V1, "t_user")));

        assertFalse(tableExists("nop_db_migration_history"), "the read-only command never bootstraps");
        assertFalse(tableExists("nop_db_migration_change"));
        assertFalse(tableExists("nop_db_migration_ledger_upgrade"));
    }

    @Test
    void testUnknownLedgerStateTokenIsATypedFailure() {
        bootstrapLedger();
        executeSql("INSERT INTO nop_db_migration_history (version, state) VALUES ('V9.0.0__bogus', 'BOGUS')");

        NopException error = assertThrows(NopException.class, () -> info(context()));

        assertEquals(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode(), error.getErrorCode());
    }

    @Test
    void testEveryVersionOfTheUnionHasExactlyOneEntry() {
        bootstrapLedger();
        seedApplied(V1, null);
        seedApplied("V2.0.0__two", null);
        DbMigrationModel resolvedOnly = migration(V3, "t_item");
        DbMigrationModel resolvedTwice = migration(V1, "t_user");
        // a duplicate version is one version key, not two entries
        DbMigrationModel duplicate = migration(V1, "t_other");

        MigrationInfoResult result = info(context(resolvedOnly, resolvedTwice, duplicate));

        assertEquals(3, result.getEntries().size(),
                "V1 (ledger + two files), V2 (ledger only), V3 (files only)");
        assertNotNull(result.getEntry(V1));
        assertNotNull(result.getEntry("V2.0.0__two"));
        assertNotNull(result.getEntry(V3));
        assertNull(result.getEntry("V4.0.0__absent"));
        for (MigrationInfoEntry entry : result.getEntries()) {
            assertNotNull(entry.getState(), entry.getVersion());
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationInfoResult info(MigrationContext context) {
        return engine.info(context);
    }

    private MigrationContext context(DbMigrationModel... migrations) {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(Arrays.asList(migrations)));
        return context;
    }

    private void bootstrapLedger() {
        new MigrationHistoryManager(jdbcTemplate, QS).ensureHistoryTableExists(dialect);
    }

    private DbMigrationModel migration(String version, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(Arrays.asList(change)));
        return migration;
    }

    private NopDbMigrationHistory history(String version, String state) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType(MigrationVersionComparator.isRepeatable(version) ? "REPEATABLE" : "VERSIONED");
        row.setInstalledBy("test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        return row;
    }

    private void seed(String version, String state, DbMigrationModel migration) {
        NopDbMigrationHistory row = history(version, state);
        row.setChecksum(migration == null ? null
                : MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    private void seedHistory(String version, String state, DbMigrationModel migration, boolean baseline) {
        NopDbMigrationHistory row = history(version, state);
        row.setChecksum(migration == null ? null
                : MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setBaseline(baseline);
        store.insertHistoryIfAbsent(row);
    }

    private void seedApplied(String version, DbMigrationModel migration) {
        seed(version, LedgerStates.SUCCEEDED, migration);
    }

    private void seedBaseline(String version, DbMigrationModel migration) {
        NopDbMigrationHistory row = history(version, LedgerStates.MARKED_RAN);
        row.setBaseline(Boolean.TRUE);
        row.setType("BASELINE");
        row.setChecksum(migration == null ? null : MigrationChecksumAlgorithms.checksum(
                MigrationChecksumAlgorithms.currentVersion(), migration));
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        store.insertHistoryIfAbsent(row);
    }

    private String fingerprint(String tableName) {
        StringBuilder text = new StringBuilder();
        jdbcTemplate.executeQuery(SQL.begin().querySpace(QS).name("test-fingerprint")
                .sql("SELECT * FROM " + tableName + " ORDER BY 1").end(), dataSet -> {
            for (IDataRow row : dataSet) {
                text.append(Arrays.deepToString(row.getFieldValues())).append('\n');
            }
            return null;
        });
        return text.toString();
    }
}
