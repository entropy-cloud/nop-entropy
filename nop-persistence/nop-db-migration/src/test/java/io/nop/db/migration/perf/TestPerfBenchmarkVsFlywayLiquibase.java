/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.perf;

import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEngine;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.RollbackSelection;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.db.migration.model.SqlChange;
import com.zaxxer.hikari.HikariDataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.DirectoryResourceAccessor;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WI23: real-measured performance benchmark of the nop-db-migration engine vs
 * Flyway (9.22.3) vs Liquibase (4.27.0) on the same H2 in-memory setup.
 *
 * <p>This class is NOT a regression gate: it is tagged {@code perf-benchmark} and
 * excluded from the default surefire run (module pom property
 * {@code nop.test.docker.excludedGroups} includes the tag by default). It exists
 * as a rerunnable harness. Every number it prints is measured, never
 * asserted against a threshold.</p>
 *
 * <p>Rerun command (plain Maven fallback allowed by the WI23 task order):</p>
 * <pre>
 * ./mvnw test -pl nop-persistence/nop-db-migration -DjacocoArgLine= \
 *   -Dtest=TestPerfBenchmarkVsFlywayLiquibase \
 *   -Dnop.test.docker.excluded-groups=db-migration-docker
 * </pre>
 *
 * <p>Fairness notes (also recorded in the analysis report): the three engines
 * have different feature sets (checksum algorithms, log verbosity, ledger
 * writes). This measures common-path throughput only, not quality.</p>
 */
@Tag("perf-benchmark")
class TestPerfBenchmarkVsFlywayLiquibase extends AbstractMigrationTestCase {

    private static final int WARMUP_ROUNDS = 1;
    private static final int MEASURED_ROUNDS = 3;
    private static final int S1_MIGRATIONS = 100;
    private static final int S2_RUNS = 10;
    private static final int S2_PER_RUN = 10;
    private static final int S3_CHANGES = 500;
    private static final int S4_CHANGES = 100;

    private final List<HikariDataSource> managedDataSources = new ArrayList<>();
    private Path workDir;

    @BeforeEach
    void setUpWorkDir() throws Exception {
        workDir = Path.of("target").resolve("perf-bench-" + UUID.randomUUID());
        Files.createDirectories(workDir);
    }

    @AfterEach
    void closeDataSources() {
        for (HikariDataSource ds : managedDataSources) {
            ds.close();
        }
        managedDataSources.clear();
    }

    // ==================================================================
    // S1: cold start - apply 100 migrations (1 createTable each) in one migrate
    // ==================================================================
    @Test
    void s1ColdStart100Migrations() throws Exception {
        for (int round = 0; round < WARMUP_ROUNDS + MEASURED_ROUNDS; round++) {
            String tablePrefix = "s1_" + round + "_";

            // --- nop engine ---
            List<DbMigrationModel> nops = new ArrayList<>();
            for (int i = 1; i <= S1_MIGRATIONS; i++) {
                nops.add(nopMigration(tablePrefix + i,
                        List.of(sqlChange("c1", createTableSql(tablePrefix + i))), null));
            }
            long nopMs = time(() -> runNopMigrate(nops));

            // --- flyway ---
            String fwUrl = freshUrl();
            Path fwDir = workDir.resolve("s1-fw-" + round);
            Files.createDirectories(fwDir);
            for (int i = 1; i <= S1_MIGRATIONS; i++) {
                write(fwDir.resolve("V" + i + "__init.sql"),
                        createTableSql(tablePrefix + i) + ";");
            }
            long fwMs = time(() -> newFlyway(fwUrl, fwDir).migrate());

            // --- liquibase ---
            String lbUrl = freshUrl();
            Path lbDir = writeLiquibaseChangelog("s1-lb-" + round, tablePrefix, S1_MIGRATIONS, false);
            long lbMs = time(() -> runLiquibaseUpdate(lbUrl, lbDir));

            record("S1-round" + round, nopMs, fwMs, lbMs, S1_MIGRATIONS);
        }
        reportMedian("S1 cold start: 100 migrations x (createTable, 6 cols), one migrate command",
                S1_MIGRATIONS);
    }

    // ==================================================================
    // S2: incremental - 10 migrate runs, each appending 10 new migrations
    // ==================================================================
    @Test
    void s2Incremental10RunsOf10() throws Exception {
        for (int round = 0; round < WARMUP_ROUNDS + MEASURED_ROUNDS; round++) {
            String tablePrefix = "s2_" + round + "_";
            MigrationEngine nopEngine = new MigrationEngine();
            IDialect dialect = DialectManager.instance().getDialect("h2");

            // nop: one persistent database over 10 runs
            HikariDataSource nopDs = newH2DataSource();
            IJdbcTemplate nopJdbc = newJdbcTemplate(nopDs);
            long nopTotal = 0;
            for (int run = 0; run < S2_RUNS; run++) {
                List<DbMigrationModel> batch = new ArrayList<>();
                for (int i = 1; i <= S2_PER_RUN; i++) {
                    String t = tablePrefix + run + "_" + i;
                    batch.add(nopMigration(String.format("%03d", run * S2_PER_RUN + i),
                            List.of(sqlChange("c1", createTableSql(t))), null));
                }
                long t0 = System.nanoTime();
                MigrationContext ctx = nopContext(nopJdbc, dialect, batch);
                assertTrue(nopEngine.migrate(ctx).isSuccess());
                nopTotal += elapsedMs(t0);
            }

            // flyway: same database, new files per run
            String fwUrl = freshUrl();
            Path fwDir = workDir.resolve("s2-fw-" + round);
            Files.createDirectories(fwDir);
            Flyway fw = newFlyway(fwUrl, fwDir);
            long fwTotal = 0;
            for (int run = 0; run < S2_RUNS; run++) {
                for (int i = 1; i <= S2_PER_RUN; i++) {
                    String t = tablePrefix + run + "_" + i;
                    write(fwDir.resolve("V" + (run * S2_PER_RUN + i) + "__step.sql"),
                            createTableSql(t) + ";");
                }
                long t0 = System.nanoTime();
                fw.migrate();
                fwTotal += elapsedMs(t0);
            }

            // liquibase: same database, new changelog content per run
            String lbUrl = freshUrl();
            Path lbDir = workDir.resolve("s2-lb-" + round);
            Files.createDirectories(lbDir);
            Database db = newLiquibaseDatabase(lbUrl);
            Liquibase lb = new Liquibase("changelog.xml",
                    new DirectoryResourceAccessor(lbDir), db);
            long lbTotal = 0;
            try {
                for (int run = 0; run < S2_RUNS; run++) {
                    StringBuilder xml = new StringBuilder(changelogHeader());
                    for (int i = 1; i <= S2_PER_RUN; i++) {
                        String t = tablePrefix + run + "_" + i;
                        xml.append(changesetXml("cs_" + run + "_" + i, t));
                    }
                    xml.append("</databaseChangeLog>");
                    write(lbDir.resolve("changelog.xml"), xml.toString());
                    long t0 = System.nanoTime();
                    lb.update(new Contexts());
                    lbTotal += elapsedMs(t0);
                }
            } finally {
                db.close();
            }

            record("S2-round" + round, nopTotal, fwTotal, lbTotal, S2_RUNS * S2_PER_RUN);
        }
        reportMedian("S2 incremental: 10 migrate runs x 10 new migrations each (cumulative DB)",
                S2_RUNS * S2_PER_RUN);
    }

    // ==================================================================
    // S3: one long migration file with 500 changes (createTable/insert mix)
    // ==================================================================
    @Test
    void s3LongMigration500Changes() throws Exception {
        for (int round = 0; round < WARMUP_ROUNDS + MEASURED_ROUNDS; round++) {
            final int r = round;
            String tablePrefix = "s3_" + round + "_";

            // nop: single migration model, 500 changes (250 create + 250 insert)
            List<DbChangeModel> changes = new ArrayList<>();
            for (int i = 1; i <= S3_CHANGES / 2; i++) {
                String t = tablePrefix + i;
                changes.add(sqlChange("mk_" + i, createTableSql(t)));
                changes.add(sqlChange("ins_" + i, insertSql(t)));
            }
            long nopMs = time(() -> runNopMigrate(
                    List.of(nopMigration("s3_long_" + r, changes, null))));

            // flyway: one SQL file with the same 500 statements
            String fwUrl = freshUrl();
            Path fwDir = workDir.resolve("s3-fw-" + round);
            Files.createDirectories(fwDir);
            write(fwDir.resolve("V1__long.sql"), sqlFileBody(tablePrefix) + ";");
            long fwMs = time(() -> newFlyway(fwUrl, fwDir).migrate());

            // liquibase: one changelog, 500 changesets (1 change each, same sequence);
            // Liquibase's unit of change is the changeset, so 500 changes = 500 changesets.
            String lbUrl = freshUrl();
            Path lbDir = workDir.resolve("s3-lb-" + round);
            Files.createDirectories(lbDir);
            StringBuilder xml = new StringBuilder(changelogHeader());
            for (int i = 1; i <= S3_CHANGES / 2; i++) {
                String t = tablePrefix + i;
                xml.append(changesetXml("mk_" + i, t));
                xml.append("<changeSet id=\"ins_").append(i).append("\" author=\"bench\">")
                        .append("<sql>").append(insertSql(t)).append("</sql></changeSet>");
            }
            xml.append("</databaseChangeLog>");
            write(lbDir.resolve("changelog.xml"), xml.toString());
            long lbMs = time(() -> runLiquibaseUpdate(lbUrl, lbDir));

            record("S3-round" + round, nopMs, fwMs, lbMs, S3_CHANGES);
        }
        reportMedian("S3 long migration: 1 file, 500 changes (250 createTable + 250 insert)",
                S3_CHANGES);
    }

    // ==================================================================
    // S4: rollback of 100 applied changes (nop vs liquibase only; Flyway
    // community has no rollback)
    // ==================================================================
    @Test
    void s4Rollback100Changes() throws Exception {
        for (int round = 0; round < WARMUP_ROUNDS + MEASURED_ROUNDS; round++) {
            String tablePrefix = "s4_" + round + "_";

            // nop: apply 100 migrations then bulk-rollback with COUNT selection
            List<DbMigrationModel> nops = new ArrayList<>();
            for (int i = 1; i <= S4_CHANGES; i++) {
                String t = tablePrefix + i;
                nops.add(nopMigration(t, List.of(sqlChange("c1", createTableSql(t))),
                        List.of(sqlChange("drop", "DROP TABLE " + t))));
            }
            MigrationEngine nopEngine = new MigrationEngine();
            AtomicLong nopCommandMs = new AtomicLong();
            nopEngine.addMigrationEventListener(new CommandTimer(nopCommandMs));
            IDialect dialect = DialectManager.instance().getDialect("h2");
            HikariDataSource nopDs = newH2DataSource();
            IJdbcTemplate nopJdbc = newJdbcTemplate(nopDs);
            long nopApplyMs;
            long nopRollbackMs;
            try {
                assertTrue(nopEngine.migrate(nopContext(nopJdbc, dialect, nops)).isSuccess());
                long t0 = System.nanoTime();
                MigrationResult rb = nopEngine.rollback(RollbackSelection.count(S4_CHANGES),
                        nopContext(nopJdbc, dialect, nops));
                nopRollbackMs = elapsedMs(t0);
                assertTrue(rb.isSuccess());
                nopApplyMs = -1; // apply time not the S4 metric; rollback only
            } finally {
                nopDs.close();
            }
            long nopCmdMs = nopCommandMs.get(); // command-level event envelope (S5-style cross-check)

            // liquibase: changelog of 100 changesets with rollback blocks
            String lbUrl = freshUrl();
            Path lbDir = workDir.resolve("s4-lb-" + round);
            Files.createDirectories(lbDir);
            StringBuilder xml = new StringBuilder(changelogHeader());
            for (int i = 1; i <= S4_CHANGES; i++) {
                xml.append(changesetWithRollbackXml("cs_" + i, tablePrefix + i));
            }
            xml.append("</databaseChangeLog>");
            write(lbDir.resolve("changelog.xml"), xml.toString());
            Database db = newLiquibaseDatabase(lbUrl);
            Liquibase lb = new Liquibase("changelog.xml",
                    new DirectoryResourceAccessor(lbDir), db);
            long lbRollbackMs;
            try {
                lb.update(new Contexts());
                long t0 = System.nanoTime();
                lb.rollback(S4_CHANGES, (String) null);
                lbRollbackMs = elapsedMs(t0);
            } finally {
                db.close();
            }

            record("S4-round" + round + " nopRollbackMs=" + nopRollbackMs
                            + " nopCmdEventMs=" + nopCmdMs,
                    nopRollbackMs, -1, lbRollbackMs, S4_CHANGES);
        }
        reportMedian("S4 rollback: 100 changes fully rolled back (nop vs liquibase; Flyway community: N/A)",
                S4_CHANGES);
    }

    // ==================================================================
    // S5: lock-held envelope of one full migrate (wrapper timing for all
    // three engines; nop cross-checked via COMMAND_STARTED/FINISHED events)
    // ==================================================================
    @Test
    void s5LockHoldEnvelope() throws Exception {
        for (int round = 0; round < WARMUP_ROUNDS + MEASURED_ROUNDS; round++) {
            String tablePrefix = "s5_" + round + "_";
            int count = 50;

            // nop: wrapper wall time + command-level event pair
            List<DbMigrationModel> nops = new ArrayList<>();
            for (int i = 1; i <= count; i++) {
                nops.add(nopMigration(tablePrefix + i,
                        List.of(sqlChange("c1", createTableSql(tablePrefix + i))), null));
            }
            MigrationEngine nopEngine = new MigrationEngine();
            AtomicLong cmdMs = new AtomicLong();
            nopEngine.addMigrationEventListener(new CommandTimer(cmdMs));
            IDialect dialect = DialectManager.instance().getDialect("h2");
            HikariDataSource nopDs = newH2DataSource();
            long nopMs;
            try {
                long t0 = System.nanoTime();
                assertTrue(nopEngine.migrate(nopContext(newJdbcTemplate(nopDs), dialect, nops))
                        .isSuccess());
                nopMs = elapsedMs(t0);
            } finally {
                nopDs.close();
            }
            // note: COMMAND_FINISHED is published slightly before migrate() returns
            // (result assembly tail is outside the event envelope), so the event pair
            // is reported side by side rather than asserted equal.
            System.out.println("S5 nop command-event envelope=" + cmdMs.get()
                    + "ms vs wrapper=" + nopMs + "ms");

            // flyway / liquibase: wrapper wall time of the whole migrate command
            String fwUrl = freshUrl();
            Path fwDir = workDir.resolve("s5-fw-" + round);
            Files.createDirectories(fwDir);
            for (int i = 1; i <= count; i++) {
                write(fwDir.resolve("V" + i + "__init.sql"),
                        createTableSql(tablePrefix + i) + ";");
            }
            long fwMs = time(() -> newFlyway(fwUrl, fwDir).migrate());

            String lbUrl = freshUrl();
            Path lbDir = writeLiquibaseChangelog("s5-lb-" + round, tablePrefix, count, false);
            long lbMs = time(() -> runLiquibaseUpdate(lbUrl, lbDir));

            record("S5-round" + round + " nopCmdEventMs=" + cmdMs.get(), nopMs, fwMs, lbMs, count);
        }
        reportMedian("S5 migrate lock envelope: whole migrate command wall time (wrapper timing, all engines)",
                50);
    }

    // ==================================================================
    // workload builders (identical SQL across engines)
    // ==================================================================

    private static String createTableSql(String table) {
        return "CREATE TABLE " + table + " (id BIGINT PRIMARY KEY, name VARCHAR(64), "
                + "amount DECIMAL(18,2), status VARCHAR(16), created_ts TIMESTAMP, "
                + "note VARCHAR(255))";
    }

    private static String insertSql(String table) {
        return "INSERT INTO " + table + " VALUES (1, 'x', 1.0, 'OK', "
                + "CURRENT_TIMESTAMP, 'n')";
    }

    private static String sqlFileBody(String tablePrefix) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 250; i++) {
            String t = tablePrefix + i;
            sb.append(createTableSql(t)).append(";\n").append(insertSql(t)).append(";\n");
        }
        return sb.toString();
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setBody(body);
        return change;
    }

    private static DbMigrationModel nopMigration(String version, List<DbChangeModel> changes,
                                                 List<DbChangeModel> rollbackChanges) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(version);
        migration.setDescription("bench");
        migration.setChangeset(new ArrayList<>(changes));
        if (rollbackChanges != null) {
            RollbackDefinition rollback = new RollbackDefinition();
            rollback.setChanges(new ArrayList<>(rollbackChanges));
            migration.setRollback(rollback);
        }
        return migration;
    }

    private MigrationContext nopContext(IJdbcTemplate jdbc, IDialect dialect,
                                        List<DbMigrationModel> migrations) {
        MigrationContext context = new MigrationContext();
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbc);
        context.setDialect(dialect);
        context.setQuerySpace("default");
        context.setInstalledBy("perf-bench");
        context.setMigrationPaths(new ArrayList<>());
        context.setMigrations(new ArrayList<>(migrations));
        context.setAllowDestructiveRollback(true);
        return context;
    }

    private void runNopMigrate(List<DbMigrationModel> migrations) {
        IDialect dialect = DialectManager.instance().getDialect("h2");
        HikariDataSource ds = newH2DataSource();
        managedDataSources.add(ds);
        MigrationEngine engine = new MigrationEngine();
        MigrationResult result = engine.migrate(nopContext(newJdbcTemplate(ds), dialect, migrations));
        assertTrue(result.isSuccess());
    }

    // ==================================================================
    // H2 / JDBC helpers
    // ==================================================================

    private static String freshUrl() {
        return "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    }

    private HikariDataSource newH2DataSource() {
        HikariDataSource ds = new HikariDataSource();
        ds.setJdbcUrl(freshUrl());
        ds.setDriverClassName("org.h2.Driver");
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setMaximumPoolSize(4);
        managedDataSources.add(ds);
        return ds;
    }

    private static IJdbcTemplate newJdbcTemplate(HikariDataSource ds) {
        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate txn = factory.newTransactionTemplate(ds);
        return factory.newJdbcTemplate(txn);
    }

    private static long time(Runnable r) {
        long t0 = System.nanoTime();
        r.run();
        return elapsedMs(t0);
    }

    private static long elapsedMs(long t0) {
        return (System.nanoTime() - t0) / 1_000_000L;
    }

    // ==================================================================
    // Flyway helpers (documented defaults, only dataSource + locations set)
    // ==================================================================

    private static Flyway newFlyway(String url, Path location) {
        return Flyway.configure()
                .dataSource(url, "sa", "")
                .locations("filesystem:" + location.toAbsolutePath())
                .load();
    }

    // ==================================================================
    // Liquibase helpers (documented defaults; changelog generated to disk)
    // ==================================================================

    private static String changelogHeader() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<databaseChangeLog xmlns=\"http://www.liquibase.org/xml/ns/dbchangelog\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
                + "xsi:schemaLocation=\"http://www.liquibase.org/xml/ns/dbchangelog "
                + "http://www.liquibase.org/xml/ns/dbchangelog/dbchangelog-latest.xsd\">\n";
    }

    private static String changesetXml(String id, String table) {
        return "<changeSet id=\"" + id + "\" author=\"bench\">"
                + "<createTable tableName=\"" + table + "\">"
                + "<column name=\"id\" type=\"BIGINT\"><constraints primaryKey=\"true\"/></column>"
                + "<column name=\"name\" type=\"VARCHAR(64)\"/>"
                + "<column name=\"amount\" type=\"DECIMAL(18,2)\"/>"
                + "<column name=\"status\" type=\"VARCHAR(16)\"/>"
                + "<column name=\"created_ts\" type=\"TIMESTAMP\"/>"
                + "<column name=\"note\" type=\"VARCHAR(255)\"/>"
                + "</createTable></changeSet>";
    }

    private static String changesetWithRollbackXml(String id, String table) {
        return "<changeSet id=\"" + id + "\" author=\"bench\">"
                + "<createTable tableName=\"" + table + "\">"
                + "<column name=\"id\" type=\"BIGINT\"><constraints primaryKey=\"true\"/></column>"
                + "<column name=\"name\" type=\"VARCHAR(64)\"/>"
                + "<column name=\"amount\" type=\"DECIMAL(18,2)\"/>"
                + "<column name=\"status\" type=\"VARCHAR(16)\"/>"
                + "<column name=\"created_ts\" type=\"TIMESTAMP\"/>"
                + "<column name=\"note\" type=\"VARCHAR(255)\"/>"
                + "</createTable>"
                + "<rollback><sql>DROP TABLE " + table + "</sql></rollback>"
                + "</changeSet>";
    }

    private Path writeLiquibaseChangelog(String dirName, String tablePrefix, int count,
                                         boolean withRollback) throws Exception {
        Path dir = workDir.resolve(dirName);
        Files.createDirectories(dir);
        StringBuilder xml = new StringBuilder(changelogHeader());
        for (int i = 1; i <= count; i++) {
            if (withRollback) {
                xml.append(changesetWithRollbackXml("cs_" + i, tablePrefix + i));
            } else {
                xml.append(changesetXml("cs_" + i, tablePrefix + i));
            }
        }
        xml.append("</databaseChangeLog>");
        write(dir.resolve("changelog.xml"), xml.toString());
        return dir;
    }

    private static Database newLiquibaseDatabase(String url) throws Exception {
        Connection conn = DriverManager.getConnection(url, "sa", "");
        return DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(conn));
    }

    private static void runLiquibaseUpdate(String url, Path dir) {
        try {
            Database db = newLiquibaseDatabase(url);
            try {
                new Liquibase("changelog.xml", new DirectoryResourceAccessor(dir), db)
                        .update(new Contexts());
            } finally {
                db.close();
            }
        } catch (Exception e) {
            throw new IllegalStateException("liquibase update failed", e);
        }
    }

    private static void write(Path file, String content) {
        try {
            Files.writeString(file, content);
        } catch (Exception e) {
            throw new IllegalStateException("write failed: " + file, e);
        }
    }

    // ==================================================================
    // measurement bookkeeping
    // ==================================================================

    private final Map<String, long[]> measurements = new LinkedHashMap<>();
    private final Map<String, int[]> changeCounts = new LinkedHashMap<>();

    private void record(String label, long nopMs, long flywayMs, long liquibaseMs, int changes) {
        measurements.computeIfAbsent(label, k -> new long[3])[0] = nopMs;
        measurements.computeIfAbsent(label, k -> new long[3])[1] = flywayMs;
        measurements.computeIfAbsent(label, k -> new long[3])[2] = liquibaseMs;
        changeCounts.computeIfAbsent(label, k -> new int[1])[0] = changes;
    }

    private void reportMedian(String title, int changes) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n==== WI23 BENCHMARK: ").append(title).append(" ====\n");
        for (Map.Entry<String, long[]> e : measurements.entrySet()) {
            sb.append(e.getKey()).append(" -> nop=").append(e.getValue()[0])
                    .append("ms flyway=").append(e.getValue()[1])
                    .append("ms liquibase=").append(e.getValue()[2]).append("ms\n");
        }
        long[] med = medianOfMeasured();
        sb.append(String.format(
                "MEDIAN(warmup excluded): nop=%dms (avg %.3f ms/change) flyway=%dms (avg %.3f ms/change) liquibase=%dms (avg %.3f ms/change) | %d changes%n",
                med[0], perChange(med[0], changes), med[1], perChange(med[1], changes),
                med[2], perChange(med[2], changes), changes));
        System.out.println(sb);
    }

    private double perChange(long ms, int changes) {
        return changes <= 0 ? 0 : (double) ms / changes;
    }

    /**
     * Median over the last MEASURED_ROUNDS entries (warmup round is the first).
     */
    private long[] medianOfMeasured() {
        List<long[]> tail = new ArrayList<>(measurements.values());
        while (tail.size() > MEASURED_ROUNDS) {
            tail.remove(0);
        }
        long[] out = new long[3];
        for (int col = 0; col < 3; col++) {
            long[] vals = new long[tail.size()];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = tail.get(i)[col];
            }
            Arrays.sort(vals);
            out[col] = vals[vals.length / 2];
        }
        return out;
    }

    /**
     * S5 helper: captures the COMMAND_STARTED..COMMAND_FINISHED envelope.
     */
    private static class CommandTimer implements IMigrationEventListener {
        private final AtomicLong total;
        private long startedAt;

        CommandTimer(AtomicLong total) {
            this.total = total;
        }

        @Override
        public void onMigrationEvent(MigrationEvent event) {
            if (event.getType() == MigrationEventType.COMMAND_STARTED) {
                startedAt = System.nanoTime();
            } else if (event.getType() == MigrationEventType.COMMAND_FINISHED) {
                total.addAndGet((System.nanoTime() - startedAt) / 1_000_000L);
            }
        }
    }
}
