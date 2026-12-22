/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Carrier selection (D17): {@code auto} resolves once from the available lock manager,
 * {@code resource-lock} without a manager is a typed failure, and {@code guard-table} never
 * touches a manager even when one is present.
 */
class TestMigrationLockProviderSelection extends AbstractMigrationTestCase {

    @Test
    void testAutoSelectsResourceLockWhenManagerIsAvailable() {
        MigrationLockConfig config = MigrationLockConfig.resolve(MigrationLockProvider.AUTO, true);
        assertEquals(MigrationLockProvider.RESOURCE_LOCK, config.getProvider());
        assertEquals(MigrationLockConfig.DEFAULT_WAIT_TIME_MILLIS, config.getWaitTimeMillis());
        assertEquals(MigrationLockConfig.DEFAULT_LEASE_TIME_MILLIS, config.getLeaseTimeMillis());
    }

    @Test
    void testAutoSelectsGuardTableWithoutManager() {
        MigrationLockConfig config = MigrationLockConfig.resolve(MigrationLockProvider.AUTO, false);
        assertEquals(MigrationLockProvider.GUARD_TABLE, config.getProvider());
    }

    @Test
    void testResourceLockWithoutManagerFailsTypedAtEngineInitialization() {
        MigrationEngine engine = new MigrationEngine();
        engine.setLockProvider(MigrationLockProvider.RESOURCE_LOCK.configName());

        NopException e = assertThrows(NopException.class, engine::init);
        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals("resource-lock", e.getParam(ARG_LOCK_PROVIDER));
        assertTrue(String.valueOf(e.getParam(ARG_DETAIL)).contains("IResourceLockManager"));
    }

    @Test
    void testGuardTableIgnoresManagerEvenWhenPresent() {
        RecordingLockManager manager = new RecordingLockManager();
        MigrationEngine engine = new MigrationEngine();
        engine.setLockProvider(MigrationLockProvider.GUARD_TABLE.configName());
        engine.setResourceLockManager(manager);
        engine.init();

        MigrationContext context = newContext();
        assertTrue(engine.newLockFactory(context).newCommandLock() instanceof GuardTableMigrationLock,
                "the guard-table provider must build the guard-table lock");
        engine.migrate(context);

        assertEquals(MigrationLockProvider.GUARD_TABLE, context.getLockProvider());
        assertEquals(Collections.emptyList(), manager.calls,
                "guard-table must not touch the platform lock manager");
        assertTrue(tableExists(GuardTableLockGuard.GUARD_TABLE_NAME),
                "the guard table carrier must have been used");
        assertTrue(tableExists("provider_probe"),
                "the migration change must have executed through the guard-table fallback");
        MigrationRecord recorded = new MigrationHistoryManager(jdbcTemplate, "default")
                .getMigrationByVersion("1.0.0");
        assertEquals(LedgerStates.SUCCEEDED, recorded.getState(),
                "the ledger must record the migration through the guard-table fallback");
    }

    @Test
    void testCarrierIsResolvedOnceAndNeverSwitched() {
        RecordingLockManager manager = new RecordingLockManager();
        MigrationEngine engine = new MigrationEngine();
        // no manager at initialization: auto resolves to guard-table and freezes
        engine.init();

        MigrationContext context = newContext();
        context.setLockManager(manager);
        assertTrue(engine.newLockFactory(context).newCommandLock() instanceof GuardTableMigrationLock,
                "a manager appearing after resolution must not switch the carrier");
        engine.migrate(context);

        assertEquals(MigrationLockProvider.GUARD_TABLE, context.getLockProvider(),
                "a manager appearing later must not switch the carrier");
        assertEquals(Collections.emptyList(), manager.calls);
    }

    /**
     * D15: the carrier selection log names the querySpace it applies to - {@code default}
     * at bean initialization (no context) and the command's querySpace when a command
     * resolves the carrier.
     */
    @Test
    void testProviderSelectionLogCarriesQuerySpace() {
        Logger logger = (Logger) LoggerFactory.getLogger(MigrationEngine.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new MigrationEngine().init();
            assertTrue(hasResolvedLog(appender, "querySpace=default"),
                    "bean initialization has no context, so the log names the default querySpace");

            appender.list.clear();
            MigrationEngine engine = new MigrationEngine();
            MigrationContext context = newContext();
            context.setQuerySpace("secondary");
            engine.newLockFactory(context);
            assertTrue(hasResolvedLog(appender, "querySpace=secondary"),
                    "a command resolves the carrier for its own querySpace");
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static boolean hasResolvedLog(ListAppender<ILoggingEvent> appender, String querySpace) {
        return appender.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains("lock-provider-resolved")
                        && message.contains(querySpace));
    }

    @Test
    void testUnknownProviderIsTyped() {
        MigrationEngine engine = new MigrationEngine();
        engine.setLockProvider("not-a-provider");

        NopException e = assertThrows(NopException.class, engine::init);
        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), e.getErrorCode());
    }

    @Test
    void testDurationSyntaxAndInvalidTimings() {
        assertEquals(30_000L, MigrationLockConfig.parseMillis("30s", "key"));
        assertEquals(500L, MigrationLockConfig.parseMillis("500ms", "key"));
        assertEquals(60_000L, MigrationLockConfig.parseMillis("1m", "key"));
        assertEquals(250L, MigrationLockConfig.parseMillis("250", "key"));

        assertThrows(NopException.class, () -> MigrationLockConfig.parseMillis("not-a-duration", "key"));
        assertThrows(NopException.class, () -> MigrationLockConfig.resolve(
                MigrationLockProvider.GUARD_TABLE, false, -1, 60_000));
        assertThrows(NopException.class, () -> MigrationLockConfig.resolve(
                MigrationLockProvider.GUARD_TABLE, false, 30_000, 0));
        assertThrows(NopException.class, () -> MigrationLockConfig.resolve(
                MigrationLockProvider.GUARD_TABLE, false, 30_000, 2),
                "lease/3 must stay >= 1ms");
    }

    @Test
    void testTimingOverrideKeepsResolvedCarrier() {
        MigrationLockConfig config = MigrationLockConfig.resolve(MigrationLockProvider.RESOURCE_LOCK, true);
        MigrationLockConfig overridden = config.withTimings(100L, 900L);
        assertEquals(MigrationLockProvider.RESOURCE_LOCK, overridden.getProvider());
        assertEquals(100L, overridden.getWaitTimeMillis());
        assertEquals(900L, overridden.getLeaseTimeMillis());
    }

    @Test
    void testRenewalPeriodIsOneThirdOfTheLease() {
        MigrationLockConfig defaults = MigrationLockConfig.resolve(MigrationLockProvider.GUARD_TABLE, false);
        assertEquals(20_000L, defaults.getRenewalPeriodMillis(),
                "the 60s default lease is renewed every 20s");
        assertEquals(3L, defaults.withTimings(0L, 9L).getRenewalPeriodMillis(),
                "the shortest legal lease (9ms) still renews every 3ms");
    }

    private MigrationContext newContext() {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("test-user");
        context.setMigrationPaths(Collections.emptyList());
        context.setMigrations(List.of(probeMigration()));
        return context;
    }

    private DbMigrationModel probeMigration() {
        SqlChange change = new SqlChange();
        change.setId("create-provider-probe");
        change.setType("sql");
        change.setReason("phase 1 provider selection probe");
        change.setBody("CREATE TABLE provider_probe (id INT)");

        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("provider probe");
        migration.setChangeset(List.of(change));
        return migration;
    }
}
