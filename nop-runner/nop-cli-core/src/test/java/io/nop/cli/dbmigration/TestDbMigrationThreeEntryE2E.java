/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.dbmigration;

import io.nop.api.core.config.AppConfig;
import io.nop.cli.commands.CliDbMigrationMigrateCommand;
import io.nop.cli.commands.MainCommand;
import io.nop.cli.commands.NopDbMigrationCommandFactory;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.ioc.api.IBeanContainerImplementor;
import io.nop.ioc.loader.AppBeanContainerLoader;
import io.nop.orm.OrmConfigs;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 6 three-entry same-origin proof: the same migration set is applied once through
 * the startup bean, once through the CLI ({@code new CommandLine(new MainCommand(), factory)}
 * with the production picocli factory) and once through the programmatic API
 * ({@code IMigrationEngine}), each on a fresh H2 database state. The resulting ledger
 * history/change fingerprint must be identical, and the container must prove that all
 * three entries use the same {@code IMigrationEngine} bean instance.
 */
class TestDbMigrationThreeEntryE2E {

    private static final String BEANS = "/nop/cli/db-migration/beans/entry-matrix.beans.xml";
    private static final String E2E_LOCATION = "/nop/cli/db-migration/e2e";
    private static final String UNIFIED_INSTALLED_BY = "wi9-phase6-e2e";

    private final Map<String, Object> priorValues = new LinkedHashMap<>();
    private IBeanContainerImplementor container;
    private TestJdbcSupport jdbc;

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
        assign(OrmConfigs.CFG_INIT_DATABASE_SCHEMA.getName(), false);
        assign(OrmConfigs.CFG_DB_DIFFER_AUTO_UPGRADE_DATABASE.getName(), false);
        assign(OrmConfigs.CFG_DB_MIGRATION_ENABLED.getName(), true);
        assign("nop.orm.schema-owner", "");
        assign("nop.db.migration.startup.enabled", true);
        assign("nop.db.migration.startup-fail-policy", "fail");
        assign("nop.db.migration.locations", E2E_LOCATION);
        assign("nop.db.migration.fail-fast", true);
        assign("nop.application.name", UNIFIED_INSTALLED_BY);

        container = new AppBeanContainerLoader().loadFromResource("phase6-e2e",
                VirtualFileSystem.instance().getResource(BEANS));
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

    @Test
    void testStartupCliAndApiProduceTheSameLedgerFingerprint() throws Exception {
        // leg 1: the startup bean runs during the container start
        container.start();
        jdbc = container.getBeanByType(TestJdbcSupport.class);
        String startupPrint = fingerprint();
        assertFalse(startupPrint.isEmpty(), "the startup leg applied the migration");
        assertTrue(startupPrint.contains(LedgerStates.SUCCEEDED));

        // leg 2: the CLI through the production factory on a fresh database state
        jdbc.reset();
        NopDbMigrationCommandFactory factory = new NopDbMigrationCommandFactory(
                CommandLine.defaultFactory(), container);
        int exitCode = new CommandLine(new MainCommand(), factory)
                .execute("db-migration", "migrate");
        assertEquals(0, exitCode, "the CLI leg succeeded");
        String cliPrint = fingerprint();

        // leg 3: the programmatic API on a fresh database state
        jdbc.reset();
        IMigrationEngine engine = container.getBeanByType(IMigrationEngine.class);
        MigrationContextFactory contextFactory = container.getBeanByType(MigrationContextFactory.class);
        MigrationContext context = contextFactory.create("default", jdbc.getJdbcTemplate());
        MigrationResult result = engine.migrate(context);
        assertTrue(result != null && result.isSuccess(), "the API leg succeeded");
        String apiPrint = fingerprint();

        assertEquals(startupPrint, cliPrint,
                "startup and CLI must produce the same ledger fingerprint");
        assertEquals(startupPrint, apiPrint,
                "startup and API must produce the same ledger fingerprint");

        // the three entries use the same facade bean instance of the same container
        Object startupBean = container.getBean("nopDbMigrationStartupInitializer");
        IMigrationEngine containerFacade = container.getBeanByType(IMigrationEngine.class);
        assertSame(containerFacade, field(startupBean, "migrationEngine"),
                "the startup entry consumes the container's facade");
        CliDbMigrationMigrateCommand command = factory.create(CliDbMigrationMigrateCommand.class);
        assertSame(containerFacade, command.getMigrationEngine(),
                "the CLI command consumes the same facade instance");
        assertSame(containerFacade, engine, "the API entry is the same facade instance");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /**
     * The deterministic part of the ledger: version, state, checksum, type, attempt and
     * run kind of history and change rows. Timestamps and generated ids are excluded; the
     * installedBy value is unified by the application name and asserted to be that value.
     */
    private String fingerprint() {
        MigrationLedgerStore store = new MigrationLedgerStore(jdbc.getJdbcTemplate(), "default");
        List<String> lines = new ArrayList<>();
        for (NopDbMigrationHistory history : store.loadAllHistory()) {
            assertEquals(UNIFIED_INSTALLED_BY, history.getInstalledBy(),
                    "installedBy is unified across the three entries");
            lines.add("H|" + history.getVersion() + "|" + history.getState() + "|"
                    + history.getChecksum() + "|" + history.getType() + "|"
                    + history.getAttempt() + "|" + history.getAttemptKind());
        }
        for (NopDbMigrationChange change : store.loadAllChanges()) {
            lines.add("C|" + change.getVersion() + "|" + change.getChangeId() + "|"
                    + change.getState() + "|" + change.getChecksum() + "|"
                    + change.getChangeType() + "|" + change.getAttempt() + "|"
                    + change.getRunKind() + "|" + change.getChangeOrder());
        }
        lines.sort(String::compareTo);
        return String.join("\n", lines);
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
