/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.sql.SqlHelper;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.DaoErrors;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.RepairOption;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI10 cross-work-item H2 journey (plan D2): one end-to-end sequence over a real v1
 * ledger seed, driven only through the {@link IMigrationEngine} facade with the
 * migration model coming from VFS files (never from a programmatic model).
 *
 * <p>Sequence: v1 seed (v1 ledger DDL + one {@code 0.9.0 SUCCEEDED} row + its business
 * table) -&gt; {@code upgradeLedger} -&gt; file-driven {@code migrate} (1.0.0 succeeds,
 * 1.0.1 fails on its second change and compensates its successful prefix) -&gt; blocked
 * re-{@code migrate} (typed, zero new effects) -&gt; {@code repair --remove-failed} -&gt;
 * external condition fixed -&gt; {@code migrate} succeeds -&gt; {@code rollback("1.0.1")}
 * -&gt; {@code migrate} again -&gt; unapplied-version rollback negative.</p>
 *
 * <p>Distinction from the closest existing tests (plan D1 comparison table; this is
 * what each of them does <b>not</b> assert):</p>
 * <ul>
 *     <li>{@code TestMigrationLedgerE2E}: it covers a programmatic-model
 *     apply/query/rollback/re-apply and a v1-&gt;upgrade-&gt;migrate segment separately;
 *     it never runs upgrade + failure/compensation + repair + rollback + re-apply in
 *     one sequence over one database state, and never checks the per-version attempt
 *     evolution.</li>
 *     <li>{@code TestWi8FaultInjectionMatrix}: it drives the concrete engine with
 *     programmatic models and its E2E row stops at migrate -&gt; auto-compensate -&gt;
 *     repair remove-failed -&gt; migrate; it has no ledger upgrade, no rollback, and no
 *     cross-version history/attempt/run_kind assertions.</li>
 *     <li>{@code TestRollbackByVersion}: it covers rollback selection, the lock
 *     critical section and three negatives on programmatic models; here the rollback
 *     is chained after upgrade + failure + repair on the same database state and the
 *     rollback attempt is asserted to pair with the forward
 *     {@code compensated_by_attempt}.</li>
 *     <li>{@code TestMigrationFileScanner}: it asserts the VFS-&gt;scanner-&gt;engine
 *     happy path by table effect only; this journey continues after the file path
 *     through upgrade, failure, repair, rollback and re-apply and asserts the ledger
 *     shape at every step.</li>
 * </ul>
 */
class TestWi10LifecycleJourney extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String JOURNEY_PATH = "/nop/db-migration/wi10-journey";
    private static final String SEED_SCRIPT = "v1-seed.sql";
    private static final String LEGACY_VERSION = "0.9.0";

    private MigrationLedgerModel ledgerModel;
    private MigrationLedgerStore store;
    private IMigrationEngine engine;
    /** The history attempt / run kind observed for 1.0.1 after every step, in step order. */
    private final List<Integer> historyAttemptLog = new ArrayList<>();
    private final List<String> historyKindLog = new ArrayList<>();

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ledgerModel = MigrationLedgerModel.load();
        store = new MigrationLedgerStore(jdbcTemplate, QS, ledgerModel);
        engine = new MigrationEngine();
    }

    @Test
    void testLedgerUpgradeThenLifecycleFromFilesThroughTheFacade() {
        seedV1Ledger();

        // ---------------------------------------------------------------
        // 1. v1 -> v2 ledger upgrade through the facade
        // ---------------------------------------------------------------
        LedgerUpgradeResult upgrade = engine.upgradeLedger(LedgerUpgradeOptions.defaults(), context());
        assertEquals(LedgerUpgradeStage.DONE.name(), upgrade.getStage());
        assertFalse(upgrade.isAlreadyV2());
        assertEquals(1, upgrade.getSourceRowCount());
        assertEquals(1, upgrade.getMappedRowCount());
        assertTrue(tableExists(MigrationLedgerModel.HISTORY_TABLE_NAME));
        assertTrue(tableExists(MigrationLedgerModel.CHANGE_TABLE_NAME));
        assertEquals(LedgerUpgradeStage.DONE.name(), markerStage());

        NopDbMigrationHistory imported = store.loadHistory(LEGACY_VERSION);
        assertNotNull(imported);
        assertEquals(LedgerStates.SUCCEEDED, imported.getState());
        assertEquals(Integer.valueOf(1), imported.getAttempt());
        assertEquals(Integer.valueOf(1), imported.getApplyAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), imported.getAttemptKind());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, imported.getChecksumVersion());
        assertEquals("md5-legacy", imported.getChecksum(), "the legacy checksum is kept for audit");

        // ---------------------------------------------------------------
        // 2. first file-driven migrate: 1.0.0 succeeds, 1.0.1 fails
        // ---------------------------------------------------------------
        NopException failure = assertThrows(NopException.class, () -> engine.migrate(context()));
        assertEquals(DaoErrors.ERR_SQL_BAD_SQL_GRAMMAR.getErrorCode(), failure.getErrorCode(),
                "the missing target table is a typed SQL error, never a silent skip");

        NopDbMigrationHistory first = store.loadHistory("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, first.getState());
        assertEquals(Integer.valueOf(1), first.getAttempt());
        assertEquals(Integer.valueOf(1), first.getApplyAttempt());
        List<NopDbMigrationChange> firstRows = store.loadChanges("1.0.0", 1);
        assertEquals(1, firstRows.size());
        assertEquals(LedgerStates.SUCCEEDED, firstRows.get(0).getState());
        assertTrue(tableExists("wi10_order"), "the file-driven 1.0.0 change really executed");

        NopDbMigrationHistory failed = store.loadHistory("1.0.1");
        assertEquals(LedgerStates.FAILED, failed.getState(),
                "a compensated failure is pinned to FAILED (never DIRTY, never SUCCEEDED)");
        assertEquals(Integer.valueOf(1), failed.getAttempt(),
                "the history keeps the forward APPLY attempt; the compensation lives in change rows");
        assertEquals(Integer.valueOf(1), failed.getApplyAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), failed.getAttemptKind());
        recordHistory(failed);

        List<NopDbMigrationChange> failedApply = store.loadChanges("1.0.1", 1);
        assertEquals(2, failedApply.size());
        NopDbMigrationChange prefix = failedApply.get(0);
        assertEquals("c-create-item", prefix.getChangeId());
        assertEquals(LedgerStates.COMPENSATED, prefix.getState());
        assertEquals(Integer.valueOf(2), prefix.getCompensatedByAttempt());
        assertEquals("c-add-missing-column", failedApply.get(1).getChangeId());
        assertEquals(LedgerStates.FAILED, failedApply.get(1).getState());
        for (NopDbMigrationChange row : failedApply) {
            assertNotEquals(LedgerStates.SUCCEEDED, row.getState(),
                    "no forward row of the failed attempt stays SUCCEEDED");
        }

        int compensationAttempt = prefix.getCompensatedByAttempt();
        List<NopDbMigrationChange> compensation = store.loadChanges("1.0.1", compensationAttempt);
        assertEquals(1, compensation.size(), "only the executed prefix position has an inverse");
        assertEquals("r-drop-item", compensation.get(0).getChangeId());
        assertEquals(LedgerRunKind.ROLLBACK.name(), compensation.get(0).getRunKind());
        assertEquals(Integer.valueOf(compensationAttempt), compensation.get(0).getAttempt());
        assertEquals(Integer.valueOf(1), compensation.get(0).getApplyAttempt(),
                "the inverse lives in its own attempt but points at the forward attempt");
        assertEquals(LedgerStates.SUCCEEDED, compensation.get(0).getState());
        assertFalse(tableExists("wi10_item"), "the compensation really dropped the prefix effect");

        // ---------------------------------------------------------------
        // 3. blocked re-migrate: typed, zero new change rows, zero new DDL effect
        // ---------------------------------------------------------------
        List<String> beforeBlocked = snapshot();
        NopException blocked = assertThrows(NopException.class, () -> engine.migrate(context()));
        assertEquals(ERR_DB_MIGRATION_VALIDATION_FAILED.getErrorCode(), blocked.getErrorCode(),
                "a FAILED history row is a typed block of the in-lock precheck, never a silent "
                        + "retry or blind replay");
        assertEquals(beforeBlocked, snapshot(),
                "the blocked command changes neither the schema nor any history/change row");

        // ---------------------------------------------------------------
        // 4. repair --remove-failed
        // ---------------------------------------------------------------
        MigrationRepairResult repaired = engine.repair(
                MigrationRepairRequest.of(RepairOption.Kind.REMOVE_FAILED, "1.0.1").withConfirmation(),
                context());
        assertEquals(LedgerStates.PENDING, repaired.getTerminalState());
        assertEquals(LedgerStates.FAILED, repaired.getSourceState());
        assertEquals(Integer.valueOf(1), repaired.getAttempt());

        NopDbMigrationHistory pending = store.loadHistory("1.0.1");
        assertEquals(LedgerStates.PENDING, pending.getState());
        assertEquals(Integer.valueOf(1), pending.getAttempt(), "remove-failed keeps the attempt sequence");
        assertTrue(store.loadChanges("1.0.1", 1).isEmpty(), "the failed APPLY rows are removed");
        assertTrue(store.loadChanges("1.0.1", compensationAttempt).isEmpty(),
                "the compensation rows are removed too");

        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertEquals(Integer.valueOf(1), store.loadHistory("1.0.0").getAttempt());
        NopDbMigrationHistory untouchedImport = store.loadHistory(LEGACY_VERSION);
        assertEquals(LedgerStates.SUCCEEDED, untouchedImport.getState());
        assertEquals(Integer.valueOf(1), untouchedImport.getAttempt());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, untouchedImport.getChecksumVersion());

        // ---------------------------------------------------------------
        // 5. the external condition is repaired outside the engine
        // ---------------------------------------------------------------
        executeSql("CREATE TABLE wi10_missing (id INT NOT NULL PRIMARY KEY)");

        // ---------------------------------------------------------------
        // 6. migrate again: 1.0.1 applies as a new attempt
        // ---------------------------------------------------------------
        MigrationResult applied = engine.migrate(context());
        assertTrue(applied.isSuccess());
        NopDbMigrationHistory reapplied = store.loadHistory("1.0.1");
        assertEquals(LedgerStates.SUCCEEDED, reapplied.getState());
        assertTrue(reapplied.getAttempt() > failed.getAttempt(),
                "the new history attempt is strictly greater than the failed one");
        assertEquals(Integer.valueOf(2), reapplied.getAttempt());
        assertEquals(Integer.valueOf(2), reapplied.getApplyAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), reapplied.getAttemptKind());
        recordHistory(reapplied);
        // The change-level compensation attempt is reallocated after remove-failed:
        // this plan asserts the reuse explicitly instead of claiming attempts are never reused.
        assertEquals(compensationAttempt, reapplied.getAttempt(),
                "after remove-failed the freed change attempt is reallocated to the next APPLY");

        List<NopDbMigrationChange> secondApply = store.loadChanges("1.0.1", 2);
        assertEquals(2, secondApply.size());
        for (NopDbMigrationChange row : secondApply) {
            assertEquals(LedgerRunKind.APPLY.name(), row.getRunKind());
            assertEquals(LedgerStates.SUCCEEDED, row.getState());
            assertEquals(Integer.valueOf(2), row.getApplyAttempt());
        }
        assertTrue(tableExists("wi10_item"));
        assertTrue(jdbcTemplate.existsColumn(QS, null, "wi10_missing", "extra"));
        assertEquals(1, countRows("wi10_legacy_order"), "the imported business data is not duplicated");
        assertEquals(Integer.valueOf(1), store.loadHistory("1.0.0").getAttempt(),
                "the successful 1.0.0 migration is not re-run");
        assertTrue(store.loadChanges("1.0.0", 2).isEmpty());

        // ---------------------------------------------------------------
        // 7. rollback("1.0.1") through the facade
        // ---------------------------------------------------------------
        MigrationResult rollback = engine.rollback("1.0.1", context());
        assertTrue(rollback.isSuccess());
        NopDbMigrationHistory rolledBack = store.loadHistory("1.0.1");
        assertEquals(LedgerStates.ROLLED_BACK, rolledBack.getState());
        assertEquals(Integer.valueOf(3), rolledBack.getAttempt());
        assertEquals(LedgerRunKind.ROLLBACK.name(), rolledBack.getAttemptKind());
        assertEquals(Integer.valueOf(2), rolledBack.getApplyAttempt(),
                "the rollback never replaces the forward apply attempt");
        recordHistory(rolledBack);

        List<NopDbMigrationChange> forwardRows = store.loadChanges("1.0.1", 2);
        assertEquals(2, forwardRows.size());
        for (NopDbMigrationChange row : forwardRows) {
            assertEquals(LedgerStates.COMPENSATED, row.getState());
            assertEquals(Integer.valueOf(3), row.getCompensatedByAttempt(),
                    "every forward row pairs with the rollback attempt");
        }
        List<NopDbMigrationChange> inverseRows = store.loadChanges("1.0.1", 3);
        assertEquals(2, inverseRows.size());
        for (NopDbMigrationChange row : inverseRows) {
            assertEquals(LedgerRunKind.ROLLBACK.name(), row.getRunKind());
            assertEquals(Integer.valueOf(3), row.getAttempt());
            assertEquals(Integer.valueOf(2), row.getApplyAttempt());
            assertEquals(LedgerStates.SUCCEEDED, row.getState());
        }
        assertFalse(tableExists("wi10_item"), "the rollback really executed the inverse DDL");
        assertFalse(jdbcTemplate.existsColumn(QS, null, "wi10_missing", "extra"));

        // ---------------------------------------------------------------
        // 8. migrate again: 1.0.1 is re-applied with a new attempt
        // ---------------------------------------------------------------
        assertTrue(engine.migrate(context()).isSuccess());
        NopDbMigrationHistory finalRow = store.loadHistory("1.0.1");
        assertEquals(LedgerStates.SUCCEEDED, finalRow.getState());
        assertEquals(Integer.valueOf(4), finalRow.getAttempt());
        assertEquals(LedgerRunKind.APPLY.name(), finalRow.getAttemptKind());
        assertEquals(Integer.valueOf(4), finalRow.getApplyAttempt());
        recordHistory(finalRow);
        assertTrue(tableExists("wi10_item"));
        assertTrue(jdbcTemplate.existsColumn(QS, null, "wi10_missing", "extra"));

        // ---------------------------------------------------------------
        // 9. cross-version invariants
        // ---------------------------------------------------------------
        // history attempts are monotonic per version and never shared by another run kind
        assertEquals(List.of(1, 2, 3, 4), historyAttemptLog,
                "the 1.0.1 history attempt only grows: failed apply -> new apply -> rollback -> re-apply");
        assertEquals(List.of(LedgerRunKind.APPLY.name(), LedgerRunKind.APPLY.name(),
                        LedgerRunKind.ROLLBACK.name(), LedgerRunKind.APPLY.name()), historyKindLog,
                "no history attempt number is reused by another run kind");
        assertEquals(Integer.valueOf(1), store.loadHistory("1.0.0").getAttempt());
        assertEquals(Integer.valueOf(1), store.loadHistory(LEGACY_VERSION).getAttempt());
        // the imported row is never rewritten by any later command
        NopDbMigrationHistory finalImport = store.loadHistory(LEGACY_VERSION);
        assertEquals(Integer.valueOf(1), finalImport.getAttempt());
        assertEquals(Integer.valueOf(1), finalImport.getApplyAttempt());
        assertEquals(LedgerChecksumVersions.LEGACY_UNKNOWN, finalImport.getChecksumVersion());
        assertEquals(LedgerStates.SUCCEEDED, finalImport.getState());

        // ---------------------------------------------------------------
        // 10. negative: rollback of an unapplied version
        // ---------------------------------------------------------------
        List<String> beforeNegative = snapshot();
        NopException notApplied = assertThrows(NopException.class,
                () -> engine.rollback("9.9.9", context()));
        assertEquals(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED.getErrorCode(), notApplied.getErrorCode());
        assertEquals("none", notApplied.getParam(ARG_STATE));
        assertEquals(beforeNegative, snapshot(),
                "the rejected rollback changes neither the schema nor the ledger");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private MigrationContext context() {
        MigrationContext context = new MigrationContext();
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QS);
        context.setInstalledBy("wi10-journey");
        context.setFailFast(true);
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.FORBID);
        context.setAllowDestructiveRollback(true);
        context.setMigrationPaths(new ArrayList<>(List.of(JOURNEY_PATH)));
        return context;
    }

    private void seedV1Ledger() {
        String text = ResourceHelper.readText(
                VirtualFileSystem.instance().getResource(JOURNEY_PATH + "/" + SEED_SCRIPT));
        for (SQL sql : SqlHelper.splitSqlText(text)) {
            jdbcTemplate.executeUpdate(sql);
        }
    }

    private String markerStage() {
        NopDbMigrationLedgerUpgrade marker =
                new LedgerUpgradeMarkerStore(jdbcTemplate, QS, ledgerModel).load();
        assertNotNull(marker, "the upgrade marker row exists after DONE");
        return marker.getStage();
    }

    private void recordHistory(NopDbMigrationHistory row) {
        historyAttemptLog.add(row.getAttempt());
        historyKindLog.add(row.getAttemptKind());
    }

    /**
     * Full observable snapshot of the database state used by the negative steps: the
     * public table set plus every history / change row (attempts, kinds, states and
     * pairing), so a write that only touches an existing row is detected too.
     */
    private List<String> snapshot() {
        List<String> snapshot = new ArrayList<>();
        snapshot.add("tables=" + tableNames());
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            snapshot.add("history|" + row.getVersion() + "|" + row.getState() + "|" + row.getAttempt()
                    + "|" + row.getApplyAttempt() + "|" + row.getAttemptKind());
        }
        for (NopDbMigrationChange row : store.loadAllChanges()) {
            snapshot.add("change|" + row.getVersion() + "|" + row.getAttempt() + "|" + row.getChangeId()
                    + "|" + row.getRunKind() + "|" + row.getState() + "|" + row.getApplyAttempt()
                    + "|" + row.getCompensatedByAttempt());
        }
        snapshot.sort(String::compareTo);
        return snapshot;
    }

    private Set<String> tableNames() {
        Set<String> names = new TreeSet<>();
        jdbcTemplate.executeQuery(
                SQL.begin().append("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES"
                        + " WHERE TABLE_SCHEMA = 'PUBLIC'").end(),
                dataSet -> {
                    for (io.nop.dataset.IDataRow row : dataSet) {
                        names.add(row.getString(0));
                    }
                    return null;
                });
        return names;
    }
}
