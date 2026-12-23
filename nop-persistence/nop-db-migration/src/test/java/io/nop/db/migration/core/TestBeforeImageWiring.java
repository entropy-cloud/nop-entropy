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
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IBeforeImageProvider;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wiring of the per-command before-image session (plan D5/D6/B1): the capture hook of both
 * apply paths, the absence of an engine singleton provider and the single provider of a
 * command reaching the failure disposition, the recovery gate and the recovery.
 */
class TestBeforeImageWiring extends BeforeImageTestSupport {

    @Test
    void testApplyCaptureThenRollbackExecutesTheGeneratedInverse() {
        DbMigrationModel migration = migration(VERSION, changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice")));
        engine.migrate(newContext(List.of(migration)));
        assertEquals(1, countCustomers());

        MigrationResult result = engine.rollback(VERSION, newContext(List.of(migration)));

        assertTrue(result.isSuccess());
        assertEquals(0, countCustomers(), "the generated delete inverse really executed");
        assertEquals("ROLLED_BACK", store.loadHistory(VERSION).getState());
        List<NopDbMigrationChange> inverseRows = store.loadChangesByApplyAttempt(
                VERSION, 1, "ROLLBACK");
        assertEquals(1, inverseRows.size());
        assertEquals("deleteData", inverseRows.get(0).getChangeType(),
                "the ledger keeps the declared public inverse token");
        assertEquals("SUCCEEDED", inverseRows.get(0).getState());
        NopDbMigrationChange forward = store.loadChange(VERSION, 1, "c0");
        assertEquals("COMPENSATED", forward.getState());
        assertEquals(Integer.valueOf(2), forward.getCompensatedByAttempt());
    }

    // ------------------------------------------------------------------
    // no singleton provider
    // ------------------------------------------------------------------

    @Test
    void testEngineHasNoBeforeImageSingletonSurface() {
        for (Method method : MigrationEngine.class.getMethods()) {
            assertNotEquals("setBeforeImageProvider", method.getName(),
                    "the public singleton setter is removed");
            assertNotEquals("getBeforeImageProvider", method.getName());
        }
        for (Field field : MigrationEngine.class.getDeclaredFields()) {
            assertNotEquals(IBeforeImageProvider.class, field.getType(),
                    "the engine holds no provider field: " + field.getName());
        }
    }

    // ------------------------------------------------------------------
    // capture hook: both apply paths, timing and ALREADY_SATISFIED
    // ------------------------------------------------------------------

    @Test
    void testCaptureHappensAfterTheRunningIntentRowAndBeforeExecution() {
        ProbeEngine probe = new ProbeEngine();
        DbMigrationModel migration = migration(VERSION, changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice")));

        probe.migrate(newContext(List.of(migration)));

        assertEquals(List.of("capture:c0:RUNNING:rows=0"), probe.events);
        assertEquals(List.of("c0:CAPTURED:DATA"), probe.captureResults);
        assertEquals(1, countCustomers());
    }

    @Test
    void testCaptureIsWiredOnBothApplyPaths() {
        // non-transactional path: the H2 dialect declares no DDL transaction
        ProbeEngine nonTransactional = new ProbeEngine();
        nonTransactional.migrate(newContext(List.of(migration(VERSION, changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice"))))));
        assertEquals(List.of("capture:c0:RUNNING:rows=0"), nonTransactional.events);

        // transactional path: the same unit under a dialect that declares DDL transactions
        executeSql("DELETE FROM " + BIZ_TABLE);
        ProbeEngine transactional = new ProbeEngine();
        // a new version: 1.0.0 is already applied by the non-transactional run above
        MigrationContext context = newContext(List.of(migration("2.0.0", changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice")))));
        context.setJdbcTemplate(transactionalSeam());
        transactional.migrate(context);
        assertEquals(List.of("capture:c0:RUNNING:rows=0"), transactional.events,
                "the transactional apply loop runs the same capture hook");
        assertEquals(1, countCustomers());
    }

    @Test
    void testAlreadySatisfiedChangeIsNotCaptured() {
        ProbeEngine probe = new ProbeEngine();
        DbMigrationModel migration = migration(VERSION, changes(
                dropColumn("c0", BIZ_TABLE, "NO_SUCH_COLUMN")));

        probe.migrate(newContext(List.of(migration)));

        assertTrue(probe.events.isEmpty(), "the guard already satisfied the drop: no capture");
        NopDbMigrationChange row = store.loadChange(VERSION, 1, "c0");
        assertEquals("ALREADY_SATISFIED", row.getState());
        assertNull(row.getBeforeImageStatus());
    }

    // ------------------------------------------------------------------
    // read-your-writes and connection budget
    // ------------------------------------------------------------------

    @Test
    void testOrmReadJoinsTheUnitTransactionAndStaysInTwoConnections() {
        ProbeEngine probe = new ProbeEngine();
        DbMigrationModel migration = migration(VERSION, changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice"),
                // duplicate key: the capture of c1 runs before the failing insert and must
                // see c0's uncommitted row (read-your-writes in the same unit)
                insertData("c1", BIZ_TABLE, "id", 1L, "name", "Bob")));
        MigrationContext context = newContext(List.of(migration));
        context.setJdbcTemplate(transactionalSeam());

        assertThrows(NopException.class, () -> probe.migrate(context));

        assertTrue(probe.events.contains("capture:c1:RUNNING:rows=1"),
                "the ORM read of the capture sees the uncommitted insert of the same unit: "
                        + probe.events);
        assertTrue(probe.captureResults.contains("c1:CAPTURED:DATA"), probe.captureResults.toString());
        assertTrue(probe.maxActiveConnections <= 2,
                "connection budget: unit transaction + lease renewal = 2, got "
                        + probe.maxActiveConnections);
        assertEquals(0, countCustomers(), "the unit was rolled back as a whole");
    }

    // ------------------------------------------------------------------
    // one provider per command, shared by every consumer
    // ------------------------------------------------------------------

    @Test
    void testTheCommandSessionProviderReachesEveryConsumer() {
        SharedProviderProbe probe = new SharedProviderProbe();
        DbMigrationModel migration = migration(VERSION, changes(
                dropColumn("c0", BIZ_TABLE, "NOTE"),
                alterColumnType("c1", BIZ_TABLE, "NO_SUCH_COLUMN", StdSqlType.INTEGER)));

        assertThrows(NopException.class, () -> probe.migrate(newContext(List.of(migration))));

        assertEquals(1, probe.sessionProviders.size());
        IBeforeImageProvider provider = probe.sessionProviders.get(0);
        assertEquals(1, probe.gateProviders.size());
        assertSame(provider, probe.gateProviders.get(0), "the recovery gate reads the session provider");
        assertEquals(1, probe.recoveryProviders.size());
        assertSame(provider, probe.recoveryProviders.get(0), "the recovery reads the session provider");
        assertTrue(((RecordingProvider) provider).lookups > 0,
                "the provider really decides the compensation of the failure disposition");
    }

    @Test
    void testEachCommandGetsItsOwnProvider() {
        SharedProviderProbe probe = new SharedProviderProbe();
        DbMigrationModel migration = migration(VERSION, changes(
                insertData("c0", BIZ_TABLE, "id", 1L, "name", "Alice")));

        probe.migrate(newContext(List.of(migration)));
        probe.migrate(newContext(List.of(migration)));

        assertEquals(2, probe.sessionProviders.size());
        assertNotEquals(probe.sessionProviders.get(0), probe.sessionProviders.get(1),
                "a provider is a per-command object, never a singleton");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private IJdbcTemplate transactionalSeam() {
        IDialect ddlDialect = MigrationTransactionTestSupport.withDdlTransactionSupport(dialect, true);
        return MigrationTransactionTestSupport.jdbcSeam(jdbcTemplate, transactionTemplate,
                querySpace -> ddlDialect);
    }

    private class ProbeEngine extends MigrationEngine {
        final List<String> events = new ArrayList<>();
        final List<String> captureResults = new ArrayList<>();
        int maxActiveConnections;

        @Override
        protected void captureBeforeImage(MigrationCommandSession session, MigrationLedgerStore store,
                                          NopDbMigrationChange changeRow, DbChangeModel change,
                                          String version, int changeOrder, MigrationContext context) {
            events.add("capture:" + change.getId() + ":" + changeRow.getState()
                    + ":rows=" + countCustomers());
            maxActiveConnections = Math.max(maxActiveConnections,
                    dataSource.getHikariPoolMXBean().getActiveConnections());
            super.captureBeforeImage(session, store, changeRow, change, version, changeOrder, context);
            NopDbMigrationChange header = store.loadBeforeImageHeader(version,
                    changeRow.getAttempt(), changeRow.getChangeId());
            captureResults.add(change.getId() + ":"
                    + (header == null ? "none" : header.getBeforeImageStatus() + ":" + header.getBeforeImageKind()));
        }
    }

    private class SharedProviderProbe extends ProbeEngine {
        final List<IBeforeImageProvider> sessionProviders = new ArrayList<>();
        final List<IBeforeImageProvider> gateProviders = new ArrayList<>();
        final List<IBeforeImageProvider> recoveryProviders = new ArrayList<>();

        @Override
        protected MigrationCommandSession newCommandSession(MigrationContext context,
                                                            MigrationLedgerStore store) {
            MigrationCommandSession session = new MigrationCommandSession(context, store,
                    new RecordingProvider());
            sessionProviders.add(session.getBeforeImageProvider());
            return session;
        }

        @Override
        protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore store,
                                                        MigrationCommandSession session) {
            gateProviders.add(session.getBeforeImageProvider());
            return super.newRecoveryGate(store, session);
        }

        @Override
        protected IMigrationRecovery newRecovery(MigrationLedgerStore store, MigrationContext context,
                                                 IMigrationCompensator compensator,
                                                 MigrationCommandSession session) {
            recoveryProviders.add(session.getBeforeImageProvider());
            return super.newRecovery(store, context, compensator, session);
        }
    }

    private static final class RecordingProvider implements IBeforeImageProvider {
        int lookups;

        @Override
        public BeforeImage lookup(BeforeImageKey key, BeforeImageRequirement requirement) {
            lookups++;
            return BeforeImage.captured(BeforeImageRequirement.STRUCTURE_AND_DATA);
        }
    }
}
