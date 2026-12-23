/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.sql.SqlHelper;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.jdbc.datasource.ReadWriteHint;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerUpgradeMarkerStore;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerUpgrade;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wiring verification (Phase 1 exit): each writing entry acquires its outer lock exactly once,
 * the work happens between acquire and release, and a failed acquisition executes nothing.
 */
class TestMigrationLockCommandWiring extends AbstractMigrationTestCase {

    private static final String QUERY_SPACE = "default";

    @Test
    void testMigrateAcquiresOnceAroundTheWork() {
        RecordingMigrationLock lock = new RecordingMigrationLock(
                MigrationLockProvider.RESOURCE_LOCK, null, () -> historyState("1.0.0"));
        MigrationEngine engine = engineWithLock(lock);

        engine.migrate(newContext(List.of(applyMigration())));

        assertEquals(List.of("acquire", "release"), lock.actions());
        RecordingMigrationLock.Event acquire = lock.events.get(0);
        assertEquals("db-migration/" + QUERY_SPACE, acquire.resourceId);
        assertEquals(Thread.currentThread().getName(), acquire.thread,
                "the command lock is acquired by the command thread");
        assertEquals(LedgerStates.SUCCEEDED, lock.releaseProbes.get(0),
                "the ledger write must be visible before the lock is released");
        assertTrue(tableExists("wiring_probe"));
    }

    @Test
    void testRollbackAcquiresOnceAroundTheWork() {
        DbMigrationModel migration = migrationWithRollback();
        new MigrationEngine().migrate(newContext(List.of(migration)));

        RecordingMigrationLock lock = new RecordingMigrationLock(
                MigrationLockProvider.RESOURCE_LOCK, null, () -> historyState(migration.getVersion()));
        engineWithLock(lock).rollback(migration, newContext(Collections.emptyList()));

        assertEquals(List.of("acquire", "release"), lock.actions());
        assertEquals(LedgerStates.ROLLED_BACK, lock.releaseProbes.get(0),
                "the rollback ledger write must be visible before the lock is released");
        assertFalse(tableExists("wiring_probe"), "the inverse change dropped the probe table");
    }

    @Test
    void testUpgradeAcquiresOnceAroundTheWork() {
        executeUpgradeSourceScript();

        RecordingMigrationLock lock = new RecordingMigrationLock(
                MigrationLockProvider.RESOURCE_LOCK, null, this::markerStage);
        MigrationLedgerUpgrade upgrade = new MigrationLedgerUpgrade(jdbcTemplate, QUERY_SPACE,
                MigrationLedgerModel.load(), () -> lock);

        upgrade.upgrade(dialect, LedgerUpgradeOptions.defaults());

        assertEquals(List.of("acquire", "release"), lock.actions());
        assertEquals("DONE", lock.releaseProbes.get(0),
                "all upgrade stages must complete before the lock is released");
    }

    @Test
    void testNoLockMeansNoExecution() {
        NopException timeout = new NopException(ERR_DB_MIGRATION_LOCK_TIMEOUT);
        RecordingMigrationLock lock = new RecordingMigrationLock(
                MigrationLockProvider.RESOURCE_LOCK, timeout, null);

        NopException thrown = assertThrows(NopException.class,
                () -> engineWithLock(lock).migrate(newContext(List.of(applyMigration()))));

        assertEquals(ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(), thrown.getErrorCode());
        assertEquals(List.of("acquire-failed"), lock.actions());
        assertFalse(tableExists("wiring_probe"), "no change may execute without the lock");
        assertFalse(jdbcTemplate.existsTable(QUERY_SPACE, MigrationHistoryManager.TABLE_NAME),
                "no ledger write may happen without the lock");
    }

    @Test
    void testCommandRunsWithPrimaryReadWriteHint() {
        AtomicReference<ReadWriteHint.Hint> hintAtChange = new AtomicReference<>();
        MigrationEngine engine = new MigrationEngine();
        engine.registerExecutor("sql", (change, context, dialect) -> {
            hintAtChange.set(ReadWriteHint.currentHint());
            new io.nop.db.migration.executor.SqlExecutor().execute(change, context, dialect);
        });

        engine.migrate(newContext(List.of(applyMigration())));

        assertEquals(ReadWriteHint.Hint.PRIMARY, hintAtChange.get(),
                "the whole command segment must run with the primary hint (D10)");
    }

    private MigrationEngine engineWithLock(IMigrationLock lock) {
        return new MigrationEngine() {
            @Override
            protected IMigrationLock newCommandLock(MigrationContext context) {
                return lock;
            }
        };
    }

    private MigrationContext newContext(List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(QUERY_SPACE);
        context.setInstalledBy("test-user");
        context.setMigrationPaths(Collections.emptyList());
        context.setMigrations(new ArrayList<>(migrations));
        // the fixtures pair <sql> forward changes with explicit <sql> rollback entries:
        // a handler-level IMPOSSIBLE inverse needs the explicit destructive permission
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel applyMigration() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("wiring probe");
        migration.setChangeset(List.of(sqlChange("create-wiring-probe",
                "CREATE TABLE wiring_probe (id INT)")));
        return migration;
    }

    private DbMigrationModel migrationWithRollback() {
        DbMigrationModel migration = applyMigration();
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(new ArrayList<>(List.of(sqlChange("drop-wiring-probe",
                "DROP TABLE wiring_probe"))));
        migration.setRollback(rollback);
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("phase 1 wiring probe");
        change.setBody(body);
        return change;
    }

    private String historyState(String version) {
        return jdbcTemplate.findString(SQL.begin()
                .sql("SELECT state FROM " + MigrationHistoryManager.TABLE_NAME + " WHERE version = ?", version)
                .end(), null);
    }

    private String markerStage() {
        LedgerUpgradeMarkerStore store = new LedgerUpgradeMarkerStore(jdbcTemplate, QUERY_SPACE,
                MigrationLedgerModel.load());
        NopDbMigrationLedgerUpgrade marker = store.load();
        return marker == null ? null : marker.getStage();
    }

    private void executeUpgradeSourceScript() {
        String text = ResourceHelper.readText(VirtualFileSystem.instance()
                .getResource("/nop/db-migration/upgrade/shape-a.sql"));
        for (SQL sql : SqlHelper.splitSqlText(text)) {
            jdbcTemplate.executeUpdate(sql);
        }
    }

}
