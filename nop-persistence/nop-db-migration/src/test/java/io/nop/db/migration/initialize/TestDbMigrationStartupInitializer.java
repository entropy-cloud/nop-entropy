/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.initialize;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.txn.ITransactionManager;
import io.nop.dao.txn.impl.DefaultTransactionManager;
import io.nop.dao.txn.impl.TransactionTemplateImpl;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationPlanResult;
import io.nop.db.migration.core.RollbackPlan;
import io.nop.db.migration.core.RollbackSelection;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationRepairRequest;
import io.nop.db.migration.core.MigrationRepairResult;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationStartupStatus;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import io.nop.orm.schema.ISchemaOwnerResolver;
import io.nop.orm.schema.SchemaOwner;
import io.nop.orm.schema.SchemaOwnerResolution;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.core.MigrationStartupStatus.Outcome.DIRTY;
import static io.nop.db.migration.core.MigrationStartupStatus.Outcome.FAILED;
import static io.nop.db.migration.core.MigrationStartupStatus.Outcome.SUCCESS;
import static io.nop.orm.schema.SchemaOwner.AUTO_UPGRADE;
import static io.nop.orm.schema.SchemaOwner.INIT;
import static io.nop.orm.schema.SchemaOwner.MIGRATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The startup entry logic (Phase 4, D1/D2/D11/D14), called directly: the bean condition
 * and the container wiring are asserted statically in
 * {@code TestDbMigrationStartupWiring} (this module has no nop-ioc test dependency; the
 * container-level matrix belongs to Phase 6).
 *
 * <p>Covered: the H2 success path through the real engine, one {@code migrate} per
 * querySpace through the recording facade, the typed preconditions (disabled path, owner
 * mismatch, no locations, missing location, missing JDBC seam) with zero database effect,
 * the fail/warn policy matrix and the fail-fast behaviour of the querySpace loop.</p>
 */
class TestDbMigrationStartupInitializer extends AbstractMigrationTestCase {

    private static final String QS = "default";
    private static final String STARTUP_LOCATION = "/nop/db-migration/startup";

    private MigrationEntryConfig config;
    private MigrationStartupStatus status;
    private MigrationEngineProbe engine;

    @BeforeEach
    @Override
    protected void setUp() throws Exception {
        super.setUp();
        engine = new MigrationEngineProbe();
        config = new MigrationEntryConfig();
        config.setEnabled(true);
        config.setLocations(List.of(STARTUP_LOCATION));
        config.setQuerySpaces(List.of(QS));
        status = new MigrationStartupStatus();
        // the loop tests address two query spaces of the same H2 database
        registerQuerySpace("a");
        registerQuerySpace("b");
    }

    private void registerQuerySpace(String querySpace) {
        if (!(transactionTemplate instanceof TransactionTemplateImpl)) {
            return;
        }
        ITransactionManager manager = ((TransactionTemplateImpl) transactionTemplate).getTransactionManager();
        if (manager instanceof DefaultTransactionManager) {
            ((DefaultTransactionManager) manager).addQuerySpace(querySpace, dataSource);
        }
    }

    // ------------------------------------------------------------------
    // real engine on H2
    // ------------------------------------------------------------------

    @Test
    void testStartupAppliesThePendingMigrationOnH2() {
        newStartup(new MigrationEngine(), MIGRATE).startup();

        assertTrue(tableExists("startup_entry_t"), "the startup entry really executed the migration");
        assertEquals(LedgerStates.SUCCEEDED,
                new MigrationLedgerStore(jdbcTemplate, QS).loadHistory("1.0.0").getState());
        assertEquals(SUCCESS, status.getOutcome());
        assertTrue(status.isCompleted());
    }

    @Test
    void testWarnPolicyRecordsTheFailureAndNeverReportsSuccess() {
        config.setStartupFailPolicy("warn");
        MigrationEngineProbe realEngine = new MigrationEngineProbe(new MigrationEngine());
        newStartup(realEngine, MIGRATE, failingContextFactory()).startup();

        assertTrue(status.hasFailure(), "warn still records the error state");
        assertEquals(FAILED, status.getOutcome());
        assertNotNull(status.getErrorCode());
        assertNotEquals(LedgerStates.SUCCEEDED,
                new MigrationLedgerStore(jdbcTemplate, QS).loadHistory("1.0.0").getState(),
                "a failed startup migration is never recorded as applied");
    }

    // ------------------------------------------------------------------
    // one migrate per querySpace through the facade
    // ------------------------------------------------------------------

    @Test
    void testMigrateRunsOncePerQuerySpaceInOrder() {
        config.setQuerySpaces(List.of("b", "a", "a"));
        newStartup(engine, MIGRATE).startup();

        assertEquals(List.of("a", "b"), engine.migratedQuerySpaces,
                "normalized, deduplicated, lexicographic order, exactly once each");
        assertEquals(SUCCESS, status.getOutcome());
    }

    @Test
    void testFailFastStopsAfterTheFirstFailure() {
        config.setStartupFailPolicy("warn");
        config.setFailFast(Boolean.TRUE);
        config.setQuerySpaces(List.of("a", "b"));
        engine.failures.put("a", executionFailure());
        engine.failures.put("b", executionFailure());

        newStartup(engine, MIGRATE).startup();

        assertEquals(List.of("a"), engine.migratedQuerySpaces, "fail-fast stops the querySpace loop");
        assertEquals(FAILED, status.getOutcome());
    }

    @Test
    void testFailPolicyStillRunsEveryQuerySpaceWhenFailFastIsFalse() {
        config.setFailFast(Boolean.FALSE);
        config.setQuerySpaces(List.of("a", "b"));
        NopException first = executionFailure();
        engine.failures.put("a", first);
        engine.failures.put("b", executionFailure());

        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, MIGRATE).startup());

        assertSame(first, thrown, "the first original error is rethrown");
        assertEquals(List.of("a", "b"), engine.migratedQuerySpaces,
                "fail-fast=false finishes the querySpace loop before the policy is applied");
        assertEquals(FAILED, status.getOutcome());
    }

    @Test
    void testFailFastFalseRunsEveryQuerySpace() {
        config.setStartupFailPolicy("warn");
        config.setFailFast(Boolean.FALSE);
        config.setQuerySpaces(List.of("a", "b"));
        engine.failures.put("a", executionFailure());
        engine.failures.put("b", executionFailure());

        newStartup(engine, MIGRATE).startup();

        assertEquals(List.of("a", "b"), engine.migratedQuerySpaces, "fail-fast=false continues");
        assertEquals(2, status.getQuerySpaceStatuses().size());
        assertEquals(FAILED, status.getOutcome());
    }

    // ------------------------------------------------------------------
    // fail / warn policy
    // ------------------------------------------------------------------

    @Test
    void testFailPolicyRethrowsTheOriginalError() {
        NopException original = executionFailure();
        engine.failures.put(QS, original);

        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, MIGRATE).startup());

        assertSame(original, thrown, "the original typed error is preserved, not wrapped");
        assertEquals(FAILED, status.getOutcome());
        assertEquals(original.getErrorCode(), status.getErrorCode());
    }

    @Test
    void testWarnPolicyKeepsTheDirtyOutcome() {
        config.setStartupFailPolicy("warn");
        engine.failures.put(QS, new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY));

        newStartup(engine, MIGRATE).startup();

        assertEquals(DIRTY, status.getOutcome(), "a dirty run is never downgraded to a plain failure");
    }

    @Test
    void testWarnPolicyNeverDowngradesConfigurationFailures() {
        config.setStartupFailPolicy("warn");

        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, INIT).startup());

        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), thrown.getErrorCode());
        assertTrue(engine.migratedQuerySpaces.isEmpty(), "no migration runs for another owner");
    }

    // ------------------------------------------------------------------
    // typed preconditions, zero database effect
    // ------------------------------------------------------------------

    @Test
    void testDisabledMigrationPathIsTyped() {
        config.setEnabled(false);

        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, MIGRATE).startup());

        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), thrown.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_ENABLED, thrown.getParam(ARG_CONFIG_KEY));
        assertTrue(engine.migratedQuerySpaces.isEmpty());
    }

    @Test
    void testOwnerMismatchIsTypedWithZeroDatabaseEffect() {
        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, AUTO_UPGRADE).startup());

        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), thrown.getErrorCode());
        assertEquals("auto-upgrade", thrown.getParam(ARG_CONFIG_VALUE));
        assertTrue(engine.migratedQuerySpaces.isEmpty());
        assertFalse(jdbcTemplate.existsTable(QS, MigrationLedgerModel.HISTORY_TABLE_NAME),
                "the owner check runs before any database access");
    }

    @Test
    void testUnresolvedOwnerIsTyped() {
        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, null).startup());

        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), thrown.getErrorCode());
        assertEquals("unset", thrown.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testNoLocationsIsTyped() {
        config.setLocations(List.of());

        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, MIGRATE).startup());

        assertEquals(ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID.getErrorCode(), thrown.getErrorCode());
        assertTrue(engine.migratedQuerySpaces.isEmpty());
    }

    @Test
    void testMissingLocationIsTyped() {
        config.setLocations(List.of("/nop/db-migration/not-exists"));

        NopException thrown = assertThrows(NopException.class,
                () -> newStartup(engine, MIGRATE).startup());

        assertEquals(ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID.getErrorCode(), thrown.getErrorCode());
        assertTrue(engine.migratedQuerySpaces.isEmpty());
    }

    @Test
    void testMissingJdbcTemplateIsTyped() {
        DbMigrationStartupInitializer startup = newStartup(engine, MIGRATE);
        startup.jdbcTemplate = null;

        NopException thrown = assertThrows(NopException.class, startup::startup);

        assertEquals(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING.getErrorCode(), thrown.getErrorCode());
        assertTrue(engine.migratedQuerySpaces.isEmpty());
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private DbMigrationStartupInitializer newStartup(IMigrationEngine migrationEngine, SchemaOwner owner) {
        return newStartup(migrationEngine, owner, new MigrationContextFactory(config));
    }

    private DbMigrationStartupInitializer newStartup(IMigrationEngine migrationEngine, SchemaOwner owner,
                                                     MigrationContextFactory contextFactory) {
        DbMigrationStartupInitializer startup = new DbMigrationStartupInitializer();
        startup.migrationEngine = migrationEngine;
        startup.schemaOwnerResolver = new StubOwnerResolver(owner);
        startup.entryConfig = config;
        startup.contextFactory = contextFactory;
        startup.startupStatus = status;
        startup.jdbcTemplate = jdbcTemplate;
        return startup;
    }

    /**
     * Drives the real engine with one controlled failing migration: the factory path
     * (locations, dialect, options) stays real, only the resolved migration set is
     * replaced by the caller-provided model.
     */
    private MigrationContextFactory failingContextFactory() {
        return new MigrationContextFactory(config) {
            @Override
            public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
                MigrationContext context = super.create(querySpace, jdbcTemplate);
                context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
                context.setMigrations(List.of(brokenMigration()));
                return context;
            }
        };
    }

    private static DbMigrationModel brokenMigration() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("startup failure probe");
        SqlChange change = new SqlChange();
        change.setId("c-bad");
        change.setType("sql");
        change.setReason("phase 4 startup failure probe");
        change.setBody("THIS IS NOT SQL");
        migration.setChangeset(List.of(change));
        return migration;
    }

    private static NopException executionFailure() {
        return new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED).param(ARG_VERSION, "1.0.0");
    }

    private static final class StubOwnerResolver implements ISchemaOwnerResolver {
        private final SchemaOwner owner;

        private StubOwnerResolver(SchemaOwner owner) {
            this.owner = owner;
        }

        @Override
        public SchemaOwner getSchemaOwner() {
            return owner;
        }

        @Override
        public SchemaOwnerResolution getSchemaOwnerResolution() {
            return null;
        }
    }

    /**
     * The recording facade: every {@code migrate} is recorded with its querySpace; the
     * other commands are not exercised by the startup entry.
     */
    @Test
    void testOrmTemplateIsPassedIntoTheSharedContextFactory() {
        io.nop.orm.IOrmTemplate ormTemplate = (io.nop.orm.IOrmTemplate) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{io.nop.orm.IOrmTemplate.class},
                (proxy, method, args) -> null);
        DbMigrationStartupInitializer startup = newStartup(engine, MIGRATE);
        startup.ormTemplate = ormTemplate;

        startup.startup();

        assertEquals(1, engine.migratedContexts.size());
        assertSame(ormTemplate, engine.migratedContexts.get(0).getOrmTemplate(),
                "the startup entry passes the container ORM runtime into the shared factory");
    }

    private static final class MigrationEngineProbe implements IMigrationEngine {
        private final IMigrationEngine delegate;
        private final List<String> migratedQuerySpaces = new ArrayList<>();
        private final List<MigrationContext> migratedContexts = new ArrayList<>();
        private final Map<String, RuntimeException> failures = new HashMap<>();

        private MigrationEngineProbe() {
            this(null);
        }

        private MigrationEngineProbe(IMigrationEngine delegate) {
            this.delegate = delegate;
        }

        @Override
        public MigrationResult migrate(MigrationContext context) {
            migratedQuerySpaces.add(context.getQuerySpace());
            migratedContexts.add(context);
            RuntimeException failure = failures.get(context.getQuerySpace());
            if (failure != null) {
                throw failure;
            }
            return delegate == null ? new MigrationResult() : delegate.migrate(context);
        }

        @Override
        public MigrationPlanResult migrateDryRun(MigrationContext context) {
            migratedQuerySpaces.add(context.getQuerySpace());
            migratedContexts.add(context);
            RuntimeException failure = failures.get(context.getQuerySpace());
            if (failure != null) {
                throw failure;
            }
            return delegate == null ? null : delegate.migrateDryRun(context);
        }

        @Override
        public MigrationResult rollback(String version, MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public io.nop.db.migration.core.MigrationValidationResult validate(MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public io.nop.db.migration.core.MigrationInfoResult info(MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public io.nop.db.migration.core.MigrationPlanResult plan(MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public MigrationResult baseline(String version, boolean confirm, MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public MigrationResult rollback(RollbackSelection selection, MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public RollbackPlan planRollback(RollbackSelection selection, MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public MigrationRepairResult repair(MigrationRepairRequest request, MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }

        @Override
        public LedgerUpgradeResult upgradeLedger(LedgerUpgradeOptions options, MigrationContext context) {
            throw new UnsupportedOperationException("not used by the startup entry");
        }
    }
}
