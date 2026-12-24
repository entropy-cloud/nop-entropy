/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.concurrent.lock.IResourceLock;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.concurrent.lock.IResourceLockState;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.core.lang.sql.SQL;
import io.nop.core.lang.sql.SqlHelper;
import io.nop.core.resource.ResourceHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.api.QuerySpaceEnv;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.LedgerUpgradeMarkerStore;
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import jakarta.annotation.Nonnull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The programming API facade (Phase 3, D3): the interface is exported by the beans file, the
 * concrete engine implements it, every facade command is a registered command and each of
 * the four commands runs a real command on H2 (no stub).
 */
class TestMigrationEngineFacade extends AbstractMigrationTestCase {

    private static final String QS = "default";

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
    // static contract: type, beans export, registry
    // ------------------------------------------------------------------

    @Test
    void testMigrationEngineImplementsTheFacade() {
        assertTrue(IMigrationEngine.class.isAssignableFrom(MigrationEngine.class),
                "the concrete engine is the implementation behind the facade");
        for (Method facadeMethod : IMigrationEngine.class.getDeclaredMethods()) {
            Method implementation = assertDoesNotThrow(() -> MigrationEngine.class.getMethod(
                    facadeMethod.getName(), facadeMethod.getParameterTypes()));
            assertNotNull(MigrationWriteEntryRegistry.find(implementation),
                    "every facade method must be registered as a writing entry or a read-only gate: "
                            + implementation);
            if (!"planRollback".equals(facadeMethod.getName())
                    && !"validate".equals(facadeMethod.getName())
                    && !"info".equals(facadeMethod.getName())
                    && !"plan".equals(facadeMethod.getName())) {
                assertTrue(MigrationWriteEntryRegistry.isCommand(implementation),
                        "every writing facade command must be registered as a whole-command entry: "
                                + implementation);
            }
        }
    }

    @Test
    void testTheFacadeDeclaresOnlyImplementedCommands() {
        java.util.Set<String> declared = new java.util.TreeSet<>();
        for (Method method : IMigrationEngine.class.getDeclaredMethods()) {
            declared.add(method.getName());
        }
        assertEquals(new java.util.TreeSet<>(java.util.Set.of(
                        "migrate", "migrateDryRun", "plan", "validate", "info", "baseline",
                        "rollback", "repair", "upgradeLedger", "planRollback")), declared,
                "an unimplemented command must not be declared as a placeholder");
    }

    @Test
    void testBeansConfigExportsTheInterfaceType() throws Exception {
        Path beansFile = TestZeroBareJdbcSourceScan.moduleRoot()
                .resolve("src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml");
        Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(beansFile.toFile());
        NodeList beans = document.getElementsByTagName("bean");
        Element engineBean = null;
        for (int i = 0; i < beans.getLength(); i++) {
            Element bean = (Element) beans.item(i);
            if ("nopMigrationEngine".equals(bean.getAttribute("id"))) {
                engineBean = bean;
            }
        }
        assertNotNull(engineBean, "the engine bean must stay declared: " + beansFile);
        assertEquals(MigrationEngine.class.getName(), engineBean.getAttribute("class"));
        assertEquals(IMigrationEngine.class.getName(), engineBean.getAttribute("ioc:type"),
                "the programming API is exported as the interface, not the concrete class");
    }

    // ------------------------------------------------------------------
    // four commands, real H2 success paths
    // ------------------------------------------------------------------

    @Test
    void testMigrateThroughTheFacade() {
        MigrationResult result = engine.migrate(context(List.of(
                migration("1.0.0", "facade_migrate_t"))));

        assertTrue(result.isSuccess());
        assertTrue(tableExists("facade_migrate_t"));
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
    }

    @Test
    void testInfoThroughTheFacade() {
        engine.migrate(context(List.of(
                migration("1.0.0", "facade_info_t"), migration("2.0.0", "facade_info_two_t"))));

        MigrationInfoResult result = engine.info(context(List.of(
                migration("1.0.0", "facade_info_t"), migration("2.0.0", "facade_info_two_t"),
                migration("3.0.0", "facade_info_pending_t"))));

        assertEquals(MigrationInfoState.APPLIED, result.getState("1.0.0"));
        assertEquals(MigrationInfoState.APPLIED, result.getState("2.0.0"));
        assertEquals(MigrationInfoState.PENDING, result.getState("3.0.0"),
                "the read-only derivation ran through the facade on the real ledger");
        assertEquals(LedgerStates.SUCCEEDED, result.getEntry("1.0.0").getLedgerState());
    }

    @Test
    void testRollbackByVersionThroughTheFacade() {
        engine.migrate(context(List.of(
                migration("1.0.0", "facade_rb_one_t"), migration("2.0.0", "facade_rb_two_t"))));

        MigrationResult result = engine.rollback("2.0.0", context(List.of(
                migration("1.0.0", "facade_rb_one_t"), migration("2.0.0", "facade_rb_two_t"))));

        assertTrue(result.isSuccess());
        assertEquals(LedgerStates.ROLLED_BACK, store.loadHistory("2.0.0").getState());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState());
        assertFalse(tableExists("facade_rb_two_t"), "the inverse change of 2.0.0 ran");
        assertTrue(tableExists("facade_rb_one_t"), "the older version is untouched");
    }

    @Test
    void testRepairThroughTheFacade() {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion("1.0.0");
        migration.setDescription("repair through the facade");
        migration.setChangeset(List.of(
                sqlChange("c-ok", "CREATE TABLE facade_repair_t (id INT)"),
                sqlChange("c-bad", "THIS IS NOT SQL")));

        assertThrows(NopException.class, () -> engine.migrate(context(List.of(migration))));
        assertEquals(LedgerStates.DIRTY, store.loadHistory("1.0.0").getState());

        MigrationRepairResult result = engine.repair(MigrationRepairRequest
                .of(RepairOption.Kind.MARK_APPLIED, "1.0.0").withConfirmation(), context(List.of(migration)));

        assertEquals(RepairOption.Kind.MARK_APPLIED, result.getAction());
        assertEquals(LedgerStates.SUCCEEDED, result.getTerminalState());
        assertTrue(result.isFake());
        assertEquals(LedgerStates.SUCCEEDED, store.loadHistory("1.0.0").getState(),
                "the explicit repair action really wrote the ledger");
    }

    @Test
    void testUpgradeLedgerThroughTheFacade() {
        executeUpgradeSourceScript();

        LedgerUpgradeResult result = engine.upgradeLedger(LedgerUpgradeOptions.defaults(), context(List.of()));

        assertEquals("DONE", result.getStage());
        assertEquals("DONE", markerStage());
        assertNotNull(store.loadHistory("1.0.0"), "the v1 rows are imported into the v2 ledger");
        assertTrue(jdbcTemplate.existsTable(QS, MigrationLedgerModel.HISTORY_TABLE_NAME + "_v1"),
                "the v1 backup is kept for audit until an explicit cleanup");
    }

    // ------------------------------------------------------------------
    // one lock config / one carrier for upgrade-ledger and migrate
    // ------------------------------------------------------------------

    @Test
    void testUpgradeAndMigrateShareTheSameLockConfigAndCarrier() {
        RecordingResourceLockManager manager =
                new RecordingResourceLockManager(new LocalResourceLockManager());
        CapturingEngine capturingEngine = new CapturingEngine();
        capturingEngine.setResourceLockManager(manager);

        capturingEngine.migrate(context(List.of(migration("1.0.0", "facade_lock_t"))));
        capturingEngine.upgradeLedger(LedgerUpgradeOptions.defaults(), context(List.of()));

        assertEquals(2, capturingEngine.lockConfigs.size());
        assertSame(capturingEngine.lockConfigs.get(0), capturingEngine.lockConfigs.get(1),
                "upgrade-ledger and migrate must use the same resolved lock configuration");
        assertEquals(MigrationLockProvider.RESOURCE_LOCK,
                capturingEngine.lockConfigs.get(0).getProvider(),
                "both commands use the carrier resolved once by the engine");
        assertEquals(List.of("db-migration/default", "db-migration/default"), manager.resourceIds,
                "both commands acquire the same lock resource");
    }

    // ------------------------------------------------------------------
    // querySpace normalization (D10/M6)
    // ------------------------------------------------------------------

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "default"})
    void testUpgradeLedgerNormalizesTheQuerySpace(String configuredQuerySpace) {
        RecordingResourceLockManager manager =
                new RecordingResourceLockManager(new LocalResourceLockManager());
        engine.setResourceLockManager(manager);
        RecordingJdbcTemplate recordingJdbc = new RecordingJdbcTemplate(jdbcTemplate);

        MigrationContext context = context(List.of());
        context.setQuerySpace(configuredQuerySpace);
        context.setJdbcTemplate(recordingJdbc.proxy());

        engine.upgradeLedger(LedgerUpgradeOptions.defaults(), context);

        assertEquals("default", context.getQuerySpace(), "the context is normalized in place");
        assertEquals(List.of("db-migration/default"), manager.resourceIds,
                "the lock resource uses the normalized querySpace");
        assertFalse(recordingJdbc.querySpaces.isEmpty(), "the upgrade executed SQL");
        for (String sqlQuerySpace : recordingJdbc.querySpaces) {
            assertEquals("default", sqlQuerySpace,
                    "every SQL statement targets the same querySpace as the lock resource");
        }
    }

    @Test
    void testUpgradeLedgerSharesTheFrozenCarrierWithMigrate() {
        engine.setResourceLockManager(new LocalResourceLockManager());
        engine.migrate(context(List.of(migration("1.0.0", "facade_frozen_t"))));

        MigrationContext upgradeContext = context(List.of());
        upgradeContext.setLockProvider(MigrationLockProvider.GUARD_TABLE);

        NopException error = assertThrows(NopException.class,
                () -> engine.upgradeLedger(LedgerUpgradeOptions.defaults(), upgradeContext));

        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), error.getErrorCode(),
                "a conflicting carrier request is typed, never silently ignored");
    }

    // ------------------------------------------------------------------
    // helpers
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
        // the fixtures pair <sql> forward changes with explicit <sql> rollback entries:
        // a handler-level IMPOSSIBLE inverse needs the explicit destructive permission
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private DbMigrationModel migration(String version, String tableName) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("facade migration " + version);
        migration.setChangeset(List.of(sqlChange("c-" + version,
                "CREATE TABLE " + tableName + " (id INT)")));
        RollbackDefinition rollback = new RollbackDefinition();
        rollback.setChanges(List.of(sqlChange("r-" + version, "DROP TABLE " + tableName)));
        migration.setRollback(rollback);
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("phase 3 facade probe");
        change.setBody(body);
        return change;
    }

    private String markerStage() {
        LedgerUpgradeMarkerStore markerStore = new LedgerUpgradeMarkerStore(jdbcTemplate, QS,
                MigrationLedgerModel.load());
        io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade marker = markerStore.load();
        return marker == null ? null : marker.getStage();
    }

    private void executeUpgradeSourceScript() {
        String text = ResourceHelper.readText(VirtualFileSystem.instance()
                .getResource("/nop/db-migration/upgrade/shape-a.sql"));
        for (SQL sql : SqlHelper.splitSqlText(text)) {
            jdbcTemplate.executeUpdate(sql);
        }
    }

    private static Method assertDoesNotThrow(ThrowingSupplier<Method> supplier) {
        try {
            return supplier.get();
        } catch (NoSuchMethodException e) {
            throw new AssertionError("the facade method has no implementation on MigrationEngine", e);
        }
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws NoSuchMethodException;
    }

    /** Captures the resolved lock configuration of every factory creation. */
    static final class CapturingEngine extends MigrationEngine {
        final List<MigrationLockConfig> lockConfigs = new ArrayList<>();

        @Override
        protected MigrationLockFactory newLockFactory(MigrationContext context) {
            MigrationLockFactory factory = super.newLockFactory(context);
            lockConfigs.add(factory.getConfig());
            return factory;
        }
    }

    /** Delegating lock manager that records every acquired resource id. */
    static final class RecordingResourceLockManager implements IResourceLockManager {
        private final IResourceLockManager delegate;
        final List<String> resourceIds = Collections.synchronizedList(new ArrayList<>());

        RecordingResourceLockManager(IResourceLockManager delegate) {
            this.delegate = delegate;
        }

        @Override
        public long getDefaultWaitTime() {
            return delegate.getDefaultWaitTime();
        }

        @Override
        public long getDefaultLeaseTime() {
            return delegate.getDefaultLeaseTime();
        }

        @Override
        public IResourceLock getLock(@Nonnull String resourceId, String holderId) {
            resourceIds.add(resourceId);
            return delegate.getLock(resourceId, holderId);
        }

        @Override
        public IResourceLockState getLockState(@Nonnull String resourceId) {
            return delegate.getLockState(resourceId);
        }

        @Override
        public boolean forceUnlock(String resourceId) {
            return delegate.forceUnlock(resourceId);
        }
    }

    /**
     * Recording proxy over the real JDBC seam: every SQL statement and every explicit
     * querySpace argument is recorded with the effective querySpace it targets.
     */
    static final class RecordingJdbcTemplate implements InvocationHandler {
        private final IJdbcTemplate target;
        final List<String> querySpaces = Collections.synchronizedList(new ArrayList<>());

        RecordingJdbcTemplate(IJdbcTemplate target) {
            this.target = target;
        }

        IJdbcTemplate proxy() {
            return (IJdbcTemplate) Proxy.newProxyInstance(
                    IJdbcTemplate.class.getClassLoader(),
                    new Class<?>[]{IJdbcTemplate.class}, this);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) {
                return method.invoke(target, args);
            }
            String querySpace = effectiveQuerySpace(method, args);
            if (querySpace != null) {
                querySpaces.add(querySpace);
            }
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        private static String effectiveQuerySpace(Method method, Object[] args) {
            if (args == null) {
                return null;
            }
            for (Object arg : args) {
                if (arg instanceof SQL) {
                    String querySpace = ((SQL) arg).getQuerySpace();
                    return querySpace == null ? QuerySpaceEnv.getQuerySpaceOrDefault() : querySpace;
                }
            }
            Class<?>[] parameterTypes = method.getParameterTypes();
            if (parameterTypes.length > 0 && parameterTypes[0] == String.class) {
                return (String) args[0];
            }
            return null;
        }
    }
}
