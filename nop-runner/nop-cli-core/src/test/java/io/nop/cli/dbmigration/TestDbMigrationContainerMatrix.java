/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.dbmigration;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationStartupStatus;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.impl.BeanDefinition;
import io.nop.ioc.loader.AppBeanContainerLoader;
import io.nop.orm.OrmConfigs;
import io.nop.orm.schema.ISchemaOwnerResolver;
import io.nop.orm.schema.SchemaOwner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_CONFLICT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Container-level condition/order matrix of the WI9 entry wiring (Phase 6, D7).
 *
 * <p>Each case starts its own manual NopIoC container from
 * {@code /nop/cli/db-migration/beans/entry-matrix.beans.xml} (production module beans +
 * the real schema owner arbiter + order probes with the production initializer ids + an
 * H2 JDBC seam). The shared {@code application.yaml} is never modified: the keys of the
 * matrix are assigned through the configuration provider and restored afterwards.</p>
 */
class TestDbMigrationContainerMatrix {

    private static final String BEANS = "/nop/cli/db-migration/beans/entry-matrix.beans.xml";

    private static final String E2E_LOCATION = "/nop/cli/db-migration/e2e";
    private static final String BROKEN_LOCATION = "/nop/cli/db-migration/broken";

    private static final String STARTUP_BEAN = "nopDbMigrationStartupInitializer";
    private static final String ARBITER_BEAN = "nopSchemaOwnerArbiter";
    private static final String ORM_INIT_BEAN = "io.nop.orm.initialize.DataBaseSchemaInitializer";
    private static final String DBTOOL_UPGRADE_BEAN = "io.nop.dbtool.core.initialize.DataBaseUpgradeInitializer";

    private static final String INIT_SWITCH = OrmConfigs.CFG_INIT_DATABASE_SCHEMA.getName();
    private static final String AUTO_UPGRADE_SWITCH = OrmConfigs.CFG_DB_DIFFER_AUTO_UPGRADE_DATABASE.getName();
    private static final String MIGRATE_SWITCH = OrmConfigs.CFG_DB_MIGRATION_ENABLED.getName();
    private static final String OWNER = OrmConfigs.CFG_ORM_SCHEMA_OWNER.getName();
    private static final String STARTUP_SWITCH = "nop.db.migration.startup.enabled";
    private static final String STARTUP_FAIL_POLICY = "nop.db.migration.startup-fail-policy";
    private static final String LOCATIONS = "nop.db.migration.locations";

    private final Map<String, Object> priorValues = new LinkedHashMap<>();
    private IBeanContainerImplementor container;

    @BeforeAll
    static void init() {
        CoreInitialization.initialize();
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @BeforeEach
    void setUp() {
        EntryOrderProbe.clear();
        // baseline: every schema path is off and no owner is declared
        assign(INIT_SWITCH, false);
        assign(AUTO_UPGRADE_SWITCH, false);
        assign(MIGRATE_SWITCH, false);
        assign(STARTUP_SWITCH, false);
        assign(OWNER, "");
        assign(STARTUP_FAIL_POLICY, "fail");
        assign(LOCATIONS, "");
        assign("nop.application.name", "wi9-phase6");
    }

    @AfterEach
    void tearDown() {
        if (container != null) {
            container.stop();
            container = null;
        }
        for (Map.Entry<String, Object> entry : priorValues.entrySet()) {
            AppConfig.getConfigProvider().assignConfigValue(entry.getKey(),
                    entry.getValue() == null ? "" : entry.getValue());
        }
        priorValues.clear();
    }

    // ------------------------------------------------------------------
    // default off
    // ------------------------------------------------------------------

    @Test
    void testDefaultOffStartsWithoutStartupBeanAndWithoutLedgerWrites() {
        startContainer();

        assertFalse(container.containsBean(STARTUP_BEAN),
                "the startup entry is disabled by nop.db.migration.startup.enabled=false");
        assertTrue(container.containsBean(ARBITER_BEAN), "the arbiter is a resident force-init bean");
        assertEquals(SchemaOwner.NONE,
                container.getBeanByType(ISchemaOwnerResolver.class).getSchemaOwner(),
                "no path switch enabled derives none: zero behaviour change");

        TestJdbcSupport jdbc = container.getBeanByType(TestJdbcSupport.class);
        assertFalse(jdbc.tableExists(MigrationLedgerModel.HISTORY_TABLE_NAME),
                "with everything off no ledger is written (the engine is never created)");
        assertFalse(jdbc.tableExists(MigrationLedgerModel.CHANGE_TABLE_NAME));
        assertTrue(EntryOrderProbe.created().isEmpty(), "no schema initializer runs");
    }

    // ------------------------------------------------------------------
    // enabled: startup bean created, migration executed
    // ------------------------------------------------------------------

    @Test
    void testEnabledStartupBeanRunsTheMigration() {
        assign(MIGRATE_SWITCH, true);
        assign(STARTUP_SWITCH, true);
        assign(LOCATIONS, E2E_LOCATION);

        startContainer();

        assertTrue(container.containsBean(STARTUP_BEAN), "the startup entry is enabled by its own switch");
        assertTrue(topoIndex(container, ARBITER_BEAN) < topoIndex(container, STARTUP_BEAN),
                "the startup entry runs after the owner arbiter it consumes");
        assertSame(container.getBeanByType(IMigrationEngine.class),
                field(container.getBean(STARTUP_BEAN), "migrationEngine"),
                "the startup entry consumes the container's facade bean");

        TestJdbcSupport jdbc = container.getBeanByType(TestJdbcSupport.class);
        assertTrue(jdbc.tableExists("cli_e2e_t"), "the startup entry really executed the migration");
        NopDbMigrationHistory history = new MigrationLedgerStore(jdbc.getJdbcTemplate(), "default")
                .loadHistory("1.0.0");
        assertNotNull(history);
        assertEquals(LedgerStates.SUCCEEDED, history.getState());
        assertEquals(MigrationStartupStatus.Outcome.SUCCESS,
                container.getBeanByType(MigrationStartupStatus.class).getOutcome());
        assertTrue(EntryOrderProbe.created().isEmpty(),
                "the two legacy schema initializers stay disabled: only one schema owner");
    }

    @Test
    void testSingleInitSwitchKeepsOwnerInitAndRunsOnlyTheInitProbe() {
        assign(INIT_SWITCH, true);

        startContainer();

        assertEquals(SchemaOwner.INIT,
                container.getBeanByType(ISchemaOwnerResolver.class).getSchemaOwner());
        assertEquals(List.of("orm-init"), EntryOrderProbe.created(),
                "only the enabled initializer is created");
        assertFalse(container.containsBean(STARTUP_BEAN));
    }

    // ------------------------------------------------------------------
    // owner conflict: the container start fails, the policy never downgrades it
    // ------------------------------------------------------------------

    @Test
    void testOwnerConflictFailsTheContainerAndListsEveryConflictKey() {
        assign(INIT_SWITCH, true);
        assign(AUTO_UPGRADE_SWITCH, true);
        assign(MIGRATE_SWITCH, true);
        assign(STARTUP_SWITCH, true);

        IBeanContainerImplementor built = buildContainer();
        NopException error = assertThrows(NopException.class, built::start);

        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), error.getErrorCode());
        assertTrue(error.getMessage().contains("unset"), error.getMessage());
        assertTrue(error.getMessage().contains(INIT_SWITCH), error.getMessage());
        assertTrue(error.getMessage().contains(AUTO_UPGRADE_SWITCH), error.getMessage());
        assertTrue(error.getMessage().contains(MIGRATE_SWITCH), error.getMessage());
        assertTrue(EntryOrderProbe.created().isEmpty(),
                "the arbiter runs before the schema initializers");
        built.stop();
    }

    @Test
    void testOwnerConflictIsNotDowngradedByTheWarnPolicy() {
        assign(INIT_SWITCH, true);
        assign(MIGRATE_SWITCH, true);
        assign(STARTUP_SWITCH, true);
        assign(STARTUP_FAIL_POLICY, "warn");

        IBeanContainerImplementor built = buildContainer();
        NopException error = assertThrows(NopException.class, built::start,
                "startup-fail-policy only covers migration execution failures, never a configuration conflict");

        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), error.getErrorCode());
        built.stop();
    }

    // ------------------------------------------------------------------
    // warn: the container starts, the status carrier records the failure
    // ------------------------------------------------------------------

    @Test
    void testWarnPolicyKeepsTheContainerUpWithAFailedStatusAndNoSucceededLedger() {
        assign(MIGRATE_SWITCH, true);
        assign(STARTUP_SWITCH, true);
        assign(STARTUP_FAIL_POLICY, "warn");
        assign(LOCATIONS, BROKEN_LOCATION);

        startContainer();

        MigrationStartupStatus status = container.getBeanByType(MigrationStartupStatus.class);
        assertEquals(MigrationStartupStatus.Outcome.FAILED, status.getOutcome());
        assertNotNull(status.getErrorCode());
        assertTrue(status.hasFailure());

        TestJdbcSupport jdbc = container.getBeanByType(TestJdbcSupport.class);
        MigrationLedgerStore store = new MigrationLedgerStore(jdbc.getJdbcTemplate(), "default");
        if (jdbc.tableExists(MigrationLedgerModel.HISTORY_TABLE_NAME)) {
            for (NopDbMigrationHistory history : store.loadAllHistory()) {
                assertFalse(LedgerStates.SUCCEEDED.equals(history.getState()),
                        "a failed startup migration is never recorded as applied: " + history.getVersion());
            }
        }
    }

    // ------------------------------------------------------------------
    // order: only the declared edges
    // ------------------------------------------------------------------

    /**
     * The order probe is only meaningful while it mirrors the production declarations:
     * the same bean ids, the arbiter's ioc:before and the startup entry's ioc:after.
     */
    @Test
    void testOrderProbeMirrorsTheProductionBeanIdsAndDeclaredEdges() throws Exception {
        Element productionArbiter = bean(ARBITER_BEAN,
                "/_vfs/nop/orm/beans/orm-defaults.beans.xml");
        Element productionStartup = bean(STARTUP_BEAN,
                "/_vfs/nop/db-migration/beans/default.beans.xml");

        List<String> before = split(productionArbiter.getAttribute("ioc:before"));
        assertTrue(before.contains(ORM_INIT_BEAN), "production arbiter orders itself before ORM init: " + before);
        assertTrue(before.contains(DBTOOL_UPGRADE_BEAN), "production arbiter orders itself before dbtool: " + before);

        List<String> after = split(productionStartup.getAttribute("ioc:after"));
        assertTrue(after.containsAll(List.of(ARBITER_BEAN, ORM_INIT_BEAN, DBTOOL_UPGRADE_BEAN)),
                "production startup entry runs after the arbiter and both initializers: " + after);

        // the probe file declares the arbiter and both initializer probes under the
        // production ids (the startup bean is imported from the module beans)
        Document matrix = parse("/_vfs" + BEANS);
        for (String id : List.of(ARBITER_BEAN, ORM_INIT_BEAN, DBTOOL_UPGRADE_BEAN)) {
            assertNotNull(findBean(matrix, id), "the probe container declares the production id: " + id);
        }
    }

    private static Element bean(String id, String resource) throws Exception {
        Element bean = findBean(parse(resource), id);
        assertNotNull(bean, "bean not declared: " + id + " in " + resource);
        return bean;
    }

    private static Element findBean(Document document, String id) {
        NodeList beans = document.getElementsByTagName("bean");
        for (int i = 0; i < beans.getLength(); i++) {
            Element bean = (Element) beans.item(i);
            if (id.equals(bean.getAttribute("id"))) {
                return bean;
            }
        }
        return null;
    }

    private static Document parse(String resource) throws Exception {
        try (InputStream in = TestDbMigrationContainerMatrix.class.getResourceAsStream(resource)) {
            assertNotNull(in, "resource not on the test classpath: " + resource);
            return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
        }
    }

    private static List<String> split(String value) {
        return Arrays.stream(value.split(","))
                .map(String::trim).filter(entry -> !entry.isEmpty()).collect(Collectors.toList());
    }

    /**
     * The full chain {@code owner arbiter -> ORM init -> dbtool -> startup} cannot be started
     * in one container: the owner conflict is by design when multiple paths are enabled, and
     * the startup entry additionally requires owner=migrate. The probe therefore asserts the
     * declared edges on the container topology of an all-enabled configuration, and proves
     * at runtime that the arbiter is the first bean of that chain.
     */
    @Test
    void testDeclaredOrderIsArbiterThenOrmInitThenDbtoolThenStartup() {
        assign(INIT_SWITCH, true);
        assign(AUTO_UPGRADE_SWITCH, true);
        assign(MIGRATE_SWITCH, true);
        assign(STARTUP_SWITCH, true);

        IBeanContainerImplementor built = buildContainer();

        int arbiter = topoIndex(built, ARBITER_BEAN);
        int ormInit = topoIndex(built, ORM_INIT_BEAN);
        int dbtool = topoIndex(built, DBTOOL_UPGRADE_BEAN);
        int startup = topoIndex(built, STARTUP_BEAN);

        assertTrue(arbiter < ormInit, "owner arbiter before ORM init: " + arbiter + " < " + ormInit);
        assertTrue(arbiter < dbtool, "owner arbiter before dbtool upgrade");
        assertTrue(ormInit < dbtool, "dbtool upgrade after ORM init (its declared ioc:after)");
        assertTrue(dbtool < startup, "startup migration last");
        assertTrue(arbiter < startup, "owner arbiter before startup migration");

        NopException error = assertThrows(NopException.class, built::start,
                "the all-enabled configuration is a conflict by design; it is never started");
        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), error.getErrorCode(),
                "the failure of the all-enabled topology is the owner conflict");
        assertTrue(EntryOrderProbe.created().isEmpty(),
                "the arbiter fails before either initializer is created");
        built.stop();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void startContainer() {
        container = buildContainer();
        container.start();
    }

    private IBeanContainerImplementor buildContainer() {
        return new AppBeanContainerLoader().loadFromResource("phase6",
                VirtualFileSystem.instance().getResource(BEANS));
    }

    private static int topoIndex(IBeanContainerImplementor container, String beanId) {
        BeanDefinition definition = (BeanDefinition) container.getBeanDefinition(beanId);
        assertNotNull(definition, "bean not in the container: " + beanId);
        return definition.getBeanTopoIndex();
    }

    private static Object field(Object bean, String name) {
        try {
            java.lang.reflect.Field field = bean.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(bean);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void assign(String key, Object value) {
        if (!priorValues.containsKey(key)) {
            priorValues.put(key, AppConfig.getConfigProvider().getConfigValue(key, null));
        }
        AppConfig.getConfigProvider().assignConfigValue(key, value);
    }
}
