/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code db-migration migrate --dry-run} CLI surface (plan Phase 3): the command
 * delegates to the {@code migrateDryRun} COMMAND entry once per querySpace, prints the
 * plan lines (and the verbatim SQL with {@code --sql}) and maps the exit codes. The
 * end-to-end case goes from {@code MainCommand} through the real engine: the dry-run
 * leaves the database untouched (no ledger bootstrap, no business DDL) and the following
 * real {@code migrate} executes exactly the pending work.
 */
class TestCliDbMigrationMigrateDryRunCommand {

    private HikariDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private ITransactionTemplate transactionTemplate;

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
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        dataSource.setMaximumPoolSize(4);
        JdbcFactory factory = new JdbcFactory();
        transactionTemplate = factory.newTransactionTemplate(dataSource);
        jdbcTemplate = factory.newJdbcTemplate(transactionTemplate);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (dataSource != null) {
            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("DROP ALL OBJECTS");
            } catch (SQLException ignored) {
                // an empty database has nothing to drop
            }
            dataSource.close();
        }
    }

    @Test
    void testDryRunEndToEndLeavesTheDatabaseUntouchedAndMigrateExecutesAfterwards() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of("/nop/cli/db-migration/e2e"));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        DryRunContextFactory contextFactory = new DryRunContextFactory(entryConfig);
        contextFactory.migrations = List.of(model("V1.0.0__create"), model("V2.0.0__create2"));
        Harness harness = harness(new MigrationEngine(), contextFactory);

        // the dry-run runs on an empty database: it must not bootstrap the ledger
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate", "--dry-run", "--sql"),
                harness.err());

        String out = harness.out();
        assertTrue(out.contains("migrate --dry-run"), out);
        assertTrue(out.contains("action=EXECUTE"), out);
        assertTrue(out.contains("-- db-migration dry-run: querySpace=default dialect=h2"), out);
        assertTrue(out.contains("CREATE TABLE"), out);
        assertFalse(tableExists("nop_db_migration_history"),
                "the dry-run never bootstraps the ledger");
        assertFalse(tableExists("t_v1"), "the dry-run executes no business DDL");

        // the real migrate on the same database executes the pending work
        assertEquals(0, harness.commandLine.execute("db-migration", "migrate"), harness.err());
        assertTrue(tableExists("nop_db_migration_history"));
        assertTrue(tableExists("t_v1"));
        assertTrue(tableExists("t_v2"));

        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        assertEquals(LedgerStates.SUCCEEDED, stateOf(store, "V1.0.0__create"));
        assertEquals(LedgerStates.SUCCEEDED, stateOf(store, "V2.0.0__create2"));
    }

    @Test
    void testDryRunDelegatesToTheEngineEntry() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        Harness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "migrate", "--dry-run"),
                harness.err());

        assertEquals(List.of("migrateDryRun"), engine.calls,
                "the CLI calls the lock-precise entry, it never derives a preview itself");
        assertTrue(engine.lastMigrateContext.isDryRun());
    }

    private String stateOf(MigrationLedgerStore store, String version) {
        NopDbMigrationHistory row = store.loadHistory(version);
        return row == null ? null : row.getState();
    }

    private boolean tableExists(String tableName) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            java.sql.ResultSet rs = statement.executeQuery(
                    "SELECT 1 FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = '"
                            + tableName.toUpperCase() + "'");
            boolean exists = rs.next();
            rs.close();
            return exists;
        } catch (SQLException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // harness
    // ------------------------------------------------------------------

    private MigrationContextFactory recordingFactory() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        return new RecordingContextFactory(entryConfig);
    }

    private Harness harness(IMigrationEngine engine, MigrationContextFactory contextFactory) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationMigrateCommand migrate = new CliDbMigrationMigrateCommand();
        migrate.setMigrationEngine(engine);
        migrate.setContextFactory(contextFactory);
        migrate.setJdbcTemplate(jdbcTemplate);
        migrate.setOut(out);
        migrate.setErr(err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);

        return new Harness(new CommandLine(new MainCommand(), factory), outBytes, errBytes);
    }

    static final class Harness {
        final CommandLine commandLine;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        Harness(CommandLine commandLine, ByteArrayOutputStream outBytes,
                ByteArrayOutputStream errBytes) {
            this.commandLine = commandLine;
            this.outBytes = outBytes;
            this.errBytes = errBytes;
        }

        String out() {
            return outBytes.toString(StandardCharsets.UTF_8);
        }

        String err() {
            return errBytes.toString(StandardCharsets.UTF_8);
        }
    }

    static final class MapFactory implements CommandLine.IFactory {
        final Map<Class<?>, Object> instances = new LinkedHashMap<>();

        @Override
        public <K> K create(Class<K> cls) throws Exception {
            Object instance = instances.get(cls);
            if (instance != null) {
                return cls.cast(instance);
            }
            return CommandLine.defaultFactory().create(cls);
        }
    }

    static class DryRunContextFactory extends MigrationContextFactory {
        List<DbMigrationModel> migrations;

        DryRunContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            MigrationContext context = super.create(querySpace, jdbcTemplate);
            if (migrations != null) {
                context.setMigrations(new ArrayList<>(migrations));
            }
            return context;
        }
    }

    static final class RecordingContextFactory extends DryRunContextFactory {
        RecordingContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            MigrationContext context = new MigrationContext();
            context.setQuerySpace(querySpace);
            context.setJdbcTemplate(jdbcTemplate);
            return context;
        }
    }

    private DbMigrationModel model(String version) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName(version.equals("V1.0.0__create") ? "t_v1" : "t_v2");
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(new ArrayList<>(List.of(column)));
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("migration " + version);
        migration.setChangeset(new ArrayList<>(List.of(change)));
        return migration;
    }
}
