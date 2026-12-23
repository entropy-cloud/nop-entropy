/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.json.JsonTool;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationHistoryManager;
import io.nop.db.migration.core.MigrationInfoEntry;
import io.nop.db.migration.core.MigrationInfoResult;
import io.nop.db.migration.core.MigrationInfoState;
import io.nop.db.migration.core.MigrationQuerySpaceOrder;
import io.nop.db.migration.core.RepairOption;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.commons.type.StdSqlType;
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

import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code db-migration info} CLI surface (plan D4/D10): the command delegates to the
 * facade exactly once per querySpace, maps a read failure to exit code 1 and prints either
 * the aligned table or the JSON array. The end-to-end case goes from {@code MainCommand}
 * through the real engine to a mixed H2 ledger (applied + pending + marked-ran + baseline +
 * missing) and checks the derived line of each row.
 */
class TestCliDbMigrationInfoCommand {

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

    // ------------------------------------------------------------------
    // delegation, output shapes and exit codes
    // ------------------------------------------------------------------

    @Test
    void testInfoDelegatesToTheFacade() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        InfoHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "info"));

        assertEquals(List.of("info"), engine.calls,
                "the CLI calls the facade, it never derives a state itself");
    }

    @Test
    void testReadFailureExitsOne() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.infoFailure = new NopException(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE);
        InfoHarness harness = harness(engine, recordingFactory());

        assertEquals(1, harness.commandLine.execute("db-migration", "info"),
                "an unknown ledger token is a read/consistency failure");
        assertTrue(harness.err().contains(ERR_DB_MIGRATION_UNKNOWN_LEDGER_STATE.getErrorCode()),
                harness.err());
    }

    @Test
    void testTextOutputIsTheAlignedTable() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.infoResult = new MigrationInfoResult("default", List.of(
                new MigrationInfoEntry("V1.0.0__create_user", MigrationInfoEntry.Type.VERSIONED,
                        MigrationInfoState.APPLIED, null, List.of(), null, "migration V1",
                        List.of())));
        InfoHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "info"));

        String out = harness.out();
        assertTrue(out.contains("querySpace=default info"), out);
        assertTrue(out.contains("V1.0.0__create_user"), out);
        assertTrue(out.contains("APPLIED"), out);
    }

    @Test
    void testJsonOutputIsTheStructuredModel() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        engine.infoResult = new MigrationInfoResult("default", List.of(
                new MigrationInfoEntry("V1.0.0__create_user", MigrationInfoEntry.Type.VERSIONED,
                        MigrationInfoState.FAILED, null, List.of(), null, "migration V1",
                        List.of(RepairOption.Kind.RESUME))));
        InfoHarness harness = harness(engine, recordingFactory());

        assertEquals(0, harness.commandLine.execute("db-migration", "info", "--json"));

        List<?> json = (List<?>) JsonTool.parse(harness.out().trim());
        assertEquals(1, json.size());
        Map<?, ?> entry = (Map<?, ?>) json.get(0);
        assertEquals("V1.0.0__create_user", entry.get("version"));
        assertEquals("FAILED", entry.get("state"));
        assertNull(entry.get("ledgerState"));
        assertEquals(List.of("RESUME"), entry.get("repairActions"));
    }

    @Test
    void testUnknownOptionIsAUsageError() {
        TestCliDbMigrationCommand.RecordingMigrationEngine engine =
                new TestCliDbMigrationCommand.RecordingMigrationEngine();
        InfoHarness harness = harness(engine, recordingFactory());

        assertEquals(2, harness.commandLine.execute("db-migration", "info", "--no-such-option"));
        assertTrue(engine.calls.isEmpty(), "a usage error never reaches the engine");
    }

    // ------------------------------------------------------------------
    // end to end: MainCommand -> engine -> mixed ledger -> derived rows
    // ------------------------------------------------------------------

    @Test
    void testInfoEndToEndOnAMixedLedger() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        // the factory validates the configured location even when the context carries the
        // resolved models; the models of this test come from InfoContextFactory
        entryConfig.setLocations(List.of("/nop/cli/db-migration/e2e"));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        InfoContextFactory contextFactory = new InfoContextFactory(entryConfig);
        contextFactory.migrations = List.of(
                model("V1.0.0__applied"), model("V2.0.0__pending"),
                model("V1.5.0__marked_ran"), model("V5.0.0__highest"));
        MigrationEngine engine = new MigrationEngine();
        InfoHarness harness = harness(engine, contextFactory);

        new MigrationHistoryManager(jdbcTemplate, "default").ensureHistoryTableExists(null);
        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, "default");
        seed(store, "V0.75.0__baseline", LedgerStates.MARKED_RAN, Boolean.TRUE, "BASELINE");
        seed(store, "V0.5.0__missing_file", LedgerStates.SUCCEEDED, null, null);
        seed(store, "V1.0.0__applied", LedgerStates.SUCCEEDED, null, null);
        seed(store, "V2.0.0__pending", LedgerStates.PENDING, null, null);
        seed(store, "V1.5.0__marked_ran", LedgerStates.MARKED_RAN, null, null);

        assertEquals(0, harness.commandLine.execute("db-migration", "info"), harness.err());

        String out = harness.out();
        assertEquals(MigrationInfoState.BASELINE, stateOf(out, "V0.75.0__baseline"));
        assertEquals(MigrationInfoState.MISSING, stateOf(out, "V0.5.0__missing_file"));
        assertEquals(MigrationInfoState.APPLIED, stateOf(out, "V1.0.0__applied"));
        assertEquals(MigrationInfoState.PENDING, stateOf(out, "V2.0.0__pending"));
        assertEquals(MigrationInfoState.MARKED_RAN, stateOf(out, "V1.5.0__marked_ran"));
        assertEquals(MigrationInfoState.PENDING, stateOf(out, "V5.0.0__highest"));
    }

    private static MigrationInfoState stateOf(String output, String version) {
        for (String line : output.split("\n")) {
            if (!line.contains(version)) {
                continue;
            }
            for (MigrationInfoState state : MigrationInfoState.values()) {
                if (line.contains(" " + state.name() + " ")) {
                    return state;
                }
            }
        }
        throw new AssertionError("no line for " + version + " in:\n" + output);
    }

    private void seed(MigrationLedgerStore store, String version, String state, Boolean baseline,
                      String type) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription("constructed " + version);
        row.setType(type == null ? "VERSIONED" : type);
        row.setBaseline(baseline);
        row.setInstalledBy("cli-test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    private DbMigrationModel model(String version) {
        CreateTableChange change = new CreateTableChange();
        change.setId("c-" + version);
        change.setType("createTable");
        change.setName("t_" + version.replaceAll("[^A-Za-z0-9]", "_"));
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

    // ------------------------------------------------------------------
    // harness
    // ------------------------------------------------------------------

    private MigrationContextFactory recordingFactory() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        return new RecordingContextFactory(entryConfig);
    }

    private InfoHarness harness(IMigrationEngine engine, MigrationContextFactory contextFactory) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationInfoCommand info = new CliDbMigrationInfoCommand();
        info.setMigrationEngine(engine);
        info.setContextFactory(contextFactory);
        info.setJdbcTemplate(jdbcTemplate);
        info.setOut(out);
        info.setErr(err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationInfoCommand.class, info);

        return new InfoHarness(new CommandLine(new MainCommand(), factory), outBytes, errBytes);
    }

    static final class InfoHarness {
        final CommandLine commandLine;
        final ByteArrayOutputStream outBytes;
        final ByteArrayOutputStream errBytes;

        InfoHarness(CommandLine commandLine, ByteArrayOutputStream outBytes,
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

    /**
     * The recording context factory of the delegation tests (no database access), and the
     * model-providing factory of the end-to-end test: a non-null {@link #migrations} is put
     * on the context instead of scanning a location.
     */
    static class InfoContextFactory extends MigrationContextFactory {
        List<DbMigrationModel> migrations;

        InfoContextFactory(MigrationEntryConfig entryConfig) {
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

    /** The no-database factory of the recording tests: it only records the querySpace. */
    static final class RecordingContextFactory extends InfoContextFactory {
        final List<String> created = new ArrayList<>();

        RecordingContextFactory(MigrationEntryConfig entryConfig) {
            super(entryConfig);
        }

        @Override
        public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
            String normalized = MigrationQuerySpaceOrder.normalize(querySpace);
            created.add(normalized);
            MigrationContext context = new MigrationContext();
            context.setQuerySpace(normalized);
            context.setJdbcTemplate(jdbcTemplate);
            return context;
        }
    }
}
