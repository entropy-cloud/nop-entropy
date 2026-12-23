/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.commons.concurrent.lock.impl.LocalResourceLockManager;
import io.nop.core.initialize.CoreInitialization;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Scenario D of plan Phase 7 (exit codes and residues), table driven: one parameter
 * combination per documented row, each one running the real {@code MainCommand} -&gt; engine
 * -&gt; H2 ledger chain on a fresh database.
 *
 * <p>The rows are the D10 exit-code table for the commands of this work item:
 * {@code DIRTY} -&gt; 3 for validate, {@code RUNNING}/{@code FAILED} -&gt; 1, any residue
 * (including {@code ROLLING_BACK}) -&gt; 3 for baseline and fake, another precondition
 * rejection -&gt; 1, a usage error -&gt; 2.</p>
 */
class TestCliDbMigrationExitCodeScenarios {

    private static final String LOCATION = "/nop/cli/db-migration/precheck";
    private static final String V1 = "1.0.0";

    private HikariDataSource dataSource;
    private IJdbcTemplate jdbcTemplate;
    private ITransactionTemplate transactionTemplate;
    private MigrationLedgerStore store;

    enum Setup {
        NONE,
        DIRTY_ROW,
        RUNNING_ROW,
        FAILED_ROW,
        ROLLING_BACK_RESIDUE,
        APPLIED_VERSION
    }

    record Row(String name, Setup setup, List<String> args, int expectedExit) {
        @Override
        public String toString() {
            return name;
        }
    }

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
        store = new MigrationLedgerStore(jdbcTemplate, "default");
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

    static Stream<Row> scenarioRows() {
        return Stream.of(
                new Row("validate: DIRTY row -> 3", Setup.DIRTY_ROW,
                        List.of("db-migration", "validate"), 3),
                new Row("validate: RUNNING row -> 1", Setup.RUNNING_ROW,
                        List.of("db-migration", "validate"), 1),
                new Row("validate: FAILED row -> 1", Setup.FAILED_ROW,
                        List.of("db-migration", "validate"), 1),
                new Row("baseline: ROLLING_BACK residue -> 3", Setup.ROLLING_BACK_RESIDUE,
                        List.of("db-migration", "baseline", "--version", V1), 3),
                new Row("migrate --fake: ROLLING_BACK residue -> 3", Setup.ROLLING_BACK_RESIDUE,
                        List.of("db-migration", "migrate", "--fake", "--version", V1), 3),
                new Row("baseline: already applied row -> 1", Setup.APPLIED_VERSION,
                        List.of("db-migration", "baseline", "--version", V1), 1),
                new Row("migrate --fake without --version -> 2", Setup.NONE,
                        List.of("db-migration", "migrate", "--fake"), 2)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarioRows")
    void testScenarioDRow(Row row) {
        Harness harness = harness();
        arrange(harness, row.setup());

        int exit = harness.commandLine.execute(row.args().toArray(new String[0]));

        assertEquals(row.expectedExit(), exit,
                row.name() + " (out=" + harness.out() + ", err=" + harness.err() + ")");
    }

    private void arrange(Harness harness, Setup setup) {
        switch (setup) {
            case NONE:
                break;
            case DIRTY_ROW:
                seedHistory(V1, LedgerStates.DIRTY);
                break;
            case RUNNING_ROW:
                seedHistory(V1, LedgerStates.RUNNING);
                break;
            case FAILED_ROW:
                seedHistory(V1, LedgerStates.FAILED);
                break;
            case ROLLING_BACK_RESIDUE:
                seedHistory("2.0.0", LedgerStates.ROLLING_BACK);
                break;
            case APPLIED_VERSION:
                assertEquals(0, harness.commandLine.execute("db-migration", "migrate",
                        "--installed-by", "cli-test"), harness.err());
                break;
            default:
                throw new IllegalStateException("unhandled setup " + setup);
        }
    }

    private void seedHistory(String version, String state) {
        new io.nop.db.migration.core.MigrationHistoryManager(jdbcTemplate, "default")
                .ensureHistoryTableExists(null);
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(state);
        row.setAttempt(1);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(1);
        row.setDescription("constructed " + state);
        row.setType("VERSIONED");
        row.setChecksumVersion(MigrationChecksumAlgorithms.currentVersion());
        row.setInstalledBy("cli-test");
        row.setInstalledOn(LocalDateTime.now());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        store.insertHistoryIfAbsent(row);
    }

    // ------------------------------------------------------------------
    // harness: MainCommand with the real commands and the real engine
    // ------------------------------------------------------------------

    private Harness harness() {
        MigrationEntryConfig entryConfig = new MigrationEntryConfig();
        entryConfig.setEnabled(true);
        entryConfig.setLocations(List.of(LOCATION));
        entryConfig.setQuerySpaces(List.of("default"));
        entryConfig.setFailFast(true);
        MigrationContextFactory contextFactory = new MigrationContextFactory(entryConfig);
        MigrationEngine engine = new MigrationEngine();
        engine.setResourceLockManager(new LocalResourceLockManager());

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        CliDbMigrationMigrateCommand migrate = configure(new CliDbMigrationMigrateCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationValidateCommand validate = configure(new CliDbMigrationValidateCommand(),
                engine, contextFactory, jdbcTemplate, out, err);
        CliDbMigrationBaselineCommand baseline = configure(new CliDbMigrationBaselineCommand(),
                engine, contextFactory, jdbcTemplate, out, err);

        MapFactory factory = new MapFactory();
        factory.instances.put(CliDbMigrationMigrateCommand.class, migrate);
        factory.instances.put(CliDbMigrationValidateCommand.class, validate);
        factory.instances.put(CliDbMigrationBaselineCommand.class, baseline);
        return new Harness(new CommandLine(new MainCommand(), factory), outBytes, errBytes);
    }

    private static <T extends AbstractDbMigrationCommand> T configure(T command,
                                                                     MigrationEngine engine,
                                                                     MigrationContextFactory contextFactory,
                                                                     IJdbcTemplate jdbcTemplate,
                                                                     PrintStream out, PrintStream err) {
        command.setMigrationEngine(engine);
        command.setContextFactory(contextFactory);
        command.setJdbcTemplate(jdbcTemplate);
        command.setOut(out);
        command.setErr(err);
        return command;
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
}
