/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.db.migration.SqlEscapeHatchPolicy;
import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.executor.SqlExecutor;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_CLOCK;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPIRE_AT_UNIT;
import static io.nop.db.migration.DbMigrationErrors.ARG_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_REASON;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUESTER_HOLDER_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_WAIT_TIME;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;

/**
 * Child-JVM process of {@code TestMigrationLockTwoProcess} (D16): it is the only place that
 * opens the H2 file database, so the test JVM never touches it.
 *
 * <p>Every role uses the guard-table carrier (a standalone process has no
 * {@code IResourceLockManager} bean) and the real {@link MigrationEngine} / {@link IMigrationLock}
 * code paths. Markers are files in the work directory; the parent coordinates the processes
 * only through them and through the process exit codes.</p>
 */
public final class TwoProcessMigrationHelper {

    /** The lock wait expired with the typed {@code LOCK_TIMEOUT} error (asserted by the parent). */
    public static final int EXIT_LOCK_TIMEOUT = 42;
    /** The command unexpectedly succeeded where the protocol requires a timeout. */
    public static final int EXIT_UNEXPECTED_SUCCESS = 43;
    /** The verifier's assertions failed. */
    public static final int EXIT_VERIFY_FAILED = 44;

    public static final String PROBE_TABLE_CONCURRENT = "two_process_probe";
    public static final String PROBE_TABLE_KILL = "killed_holder_probe";
    public static final String VERSION = "1.0.0";

    private static final String CHANGE_CREATE = "create-probe";
    private static final String CHANGE_INSERT = "insert-probe";

    private static final String MARKER_A_CHANGE_STARTED = "A-change-started";
    private static final String MARKER_RELEASE_A = "release-A";
    private static final String MARKER_B_STARTED = "B-started";
    private static final String MARKER_HOLDING = "holding";
    private static final String MARKER_B1_STARTED = "B1-started";
    private static final String MARKER_B2_STARTED = "B2-started";

    private static final long RELEASE_A_TIMEOUT_MILLIS = 30_000L;
    private static final long HOLD_DURATION_MILLIS = 120_000L;

    private TwoProcessMigrationHelper() {
    }

    public static void main(String[] args) {
        int exitCode;
        try {
            exitCode = run(parseArgs(args));
        } catch (Throwable e) {
            e.printStackTrace();
            exitCode = 1;
        }
        try {
            CoreInitialization.destroy();
        } catch (Throwable ignored) {
            // the process is ending; a shutdown failure never changes the exit code
        }
        System.exit(exitCode);
    }

    private static int run(Map<String, String> options) throws Exception {
        String role = require(options, "role");
        Path dbPath = Path.of(require(options, "db")).toAbsolutePath();
        Path workDir = Path.of(require(options, "work")).toAbsolutePath();
        long waitMillis = Long.parseLong(options.getOrDefault("wait", "30000"));
        long leaseMillis = Long.parseLong(options.getOrDefault("lease", "10000"));

        System.out.println("ROLE:" + role + " db=" + dbPath + " work=" + workDir
                + " wait=" + waitMillis + " lease=" + leaseMillis);
        System.out.flush();

        CoreInitialization.initialize();
        HikariDataSource dataSource = openDataSource(dbPath);
        try {
            IJdbcTemplate jdbcTemplate = newJdbcTemplate(dataSource);
            switch (role) {
                case "A":
                    return runA(jdbcTemplate, workDir, waitMillis, leaseMillis);
                case "B":
                    return runPlainMigrate(jdbcTemplate, workDir, waitMillis, leaseMillis,
                            MARKER_B_STARTED, PROBE_TABLE_CONCURRENT);
                case "HOLD":
                    return runHold(jdbcTemplate, workDir, waitMillis, leaseMillis);
                case "B1":
                    return runB1(jdbcTemplate, workDir, waitMillis, leaseMillis);
                case "B2":
                    return runPlainMigrate(jdbcTemplate, workDir, waitMillis, leaseMillis,
                            MARKER_B2_STARTED, PROBE_TABLE_KILL);
                case "VERIFY":
                    return runVerify(jdbcTemplate, options);
                default:
                    throw new IllegalArgumentException("unknown role: " + role);
            }
        } finally {
            dataSource.close();
        }
    }

    // ------------------------------------------------------------------ roles

    /**
     * Concurrent-migrate holder: inside the first apply it writes {@code A-change-started} and
     * waits (bounded) for the parent's {@code release-A} marker, so the second process really
     * contends for the command lock while the ledger row is RUNNING.
     */
    private static int runA(IJdbcTemplate jdbcTemplate, Path workDir, long waitMillis, long leaseMillis)
            throws Exception {
        MigrationEngine engine = newEngine(waitMillis, leaseMillis);
        engine.registerExecutor("sql", (change, context, dialect) -> {
            DbChangeModel model = (DbChangeModel) change;
            if (CHANGE_INSERT.equals(model.getId())) {
                writeMarker(workDir.resolve(MARKER_A_CHANGE_STARTED));
                awaitMarker(workDir.resolve(MARKER_RELEASE_A), RELEASE_A_TIMEOUT_MILLIS);
            }
            new SqlExecutor().execute(change, context, dialect);
        });
        engine.migrate(newContext(jdbcTemplate, concurrentMigration()));
        return 0;
    }

    /**
     * Ordinary migrate of the probe migration. The start marker is written after the database
     * is open and immediately before the command, so the parent knows the process is about to
     * contend for the lock.
     */
    private static int runPlainMigrate(IJdbcTemplate jdbcTemplate, Path workDir, long waitMillis,
                                       long leaseMillis, String startMarker, String probeTable)
            throws Exception {
        writeMarker(workDir.resolve(startMarker));
        MigrationEngine engine = newEngine(waitMillis, leaseMillis);
        engine.migrate(newContext(jdbcTemplate, probeMigration(probeTable)));
        System.out.println("MIGRATE:DONE " + startMarker);
        return 0;
    }

    /**
     * Lease holder of the kill case: it acquires the command lock, writes {@code holding} and
     * keeps the lease renewed until the parent kills the process.
     */
    private static int runHold(IJdbcTemplate jdbcTemplate, Path workDir, long waitMillis, long leaseMillis) {
        MigrationLockConfig config = MigrationLockConfig.resolve(
                MigrationLockProvider.GUARD_TABLE, false, waitMillis, leaseMillis);
        MigrationLockFactory factory = new MigrationLockFactory(config, null, jdbcTemplate);
        IMigrationLock lock = factory.newCommandLock();
        lock.withLock("default", () -> {
            writeMarker(workDir.resolve(MARKER_HOLDING));
            sleepQuietly(HOLD_DURATION_MILLIS);
        });
        return 0;
    }

    /**
     * Short-wait contender: it must fail with the typed {@code LOCK_TIMEOUT} while the holder
     * is alive. The holder information of the error is printed for the parent.
     */
    private static int runB1(IJdbcTemplate jdbcTemplate, Path workDir, long waitMillis, long leaseMillis)
            throws Exception {
        writeMarker(workDir.resolve(MARKER_B1_STARTED));
        MigrationEngine engine = newEngine(waitMillis, leaseMillis);
        try {
            engine.migrate(newContext(jdbcTemplate, probeMigration(PROBE_TABLE_KILL)));
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode().equals(e.getErrorCode())) {
                System.out.println("TYPED_LOCK_TIMEOUT lockName=" + e.getParam(ARG_LOCK_NAME)
                        + " querySpace=" + e.getParam(ARG_QUERY_SPACE)
                        + " holderId=" + e.getParam(ARG_HOLDER_ID)
                        + " requesterHolderId=" + e.getParam(ARG_REQUESTER_HOLDER_ID)
                        + " lockReason=" + e.getParam(ARG_LOCK_REASON)
                        + " expireAt=" + e.getParam(ARG_EXPIRE_AT)
                        + " expireAtUnit=" + e.getParam(ARG_EXPIRE_AT_UNIT)
                        + " expireAtClock=" + e.getParam(ARG_EXPIRE_AT_CLOCK)
                        + " waitTime=" + e.getParam(ARG_WAIT_TIME));
                System.out.flush();
                return EXIT_LOCK_TIMEOUT;
            }
            throw e;
        }
        System.out.println("UNEXPECTED:MIGRATE_SUCCEEDED");
        return EXIT_UNEXPECTED_SUCCESS;
    }

    /**
     * Final assertions run in their own process (the test JVM never opens the database).
     */
    private static int runVerify(IJdbcTemplate jdbcTemplate, Map<String, String> options) throws Exception {
        String version = options.getOrDefault("version", VERSION);
        String probeTable = require(options, "probe");
        List<String> failures = new ArrayList<>();

        int probeRows = queryInt(jdbcTemplate, "SELECT COUNT(*) FROM " + probeTable);
        if (probeRows != 1) {
            failures.add("probe table " + probeTable + " must have exactly 1 row but has " + probeRows);
        }

        List<String> states = new ArrayList<>();
        List<Integer> attempts = new ArrayList<>();
        SQL historyQuery = SQL.begin()
                .append("SELECT state, attempt FROM nop_db_migration_history WHERE version = '")
                .append(version).append("'").end();
        jdbcTemplate.runWithConnection(historyQuery, conn -> {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(historyQuery.getText())) {
                while (rs.next()) {
                    states.add(rs.getString(1));
                    attempts.add(rs.getInt(2));
                }
                return null;
            } catch (Exception e) {
                throw new IllegalStateException("history query failed", e);
            }
        });
        if (states.size() != 1) {
            failures.add("history for " + version + " must have exactly 1 row but has " + states.size());
        } else {
            if (!"SUCCEEDED".equals(states.get(0))) {
                failures.add("history state must be SUCCEEDED but is " + states.get(0));
            }
            if (attempts.get(0) != 1) {
                failures.add("history attempt must be 1 but is " + attempts.get(0));
            }
        }

        if (failures.isEmpty()) {
            System.out.println("VERIFY:OK probe=" + probeTable + " probeRows=" + probeRows
                    + " history=" + states + " attempt=" + attempts);
            return 0;
        }
        System.out.println("VERIFY:FAILED " + String.join("; ", failures));
        return EXIT_VERIFY_FAILED;
    }

    // ------------------------------------------------------------------ engine / model

    private static MigrationEngine newEngine(long waitMillis, long leaseMillis) {
        MigrationEngine engine = new MigrationEngine();
        engine.setLockProvider(MigrationLockProvider.GUARD_TABLE.configName());
        engine.setLockWaitTimeout(waitMillis + "ms");
        engine.setLockLeaseTime(leaseMillis + "ms");
        engine.init();
        return engine;
    }

    private static MigrationContext newContext(IJdbcTemplate jdbcTemplate, DbMigrationModel migration) {
        MigrationContext context = new MigrationContext();
        // this test deliberately uses the <sql> escape hatch / legacy SQL
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(DialectManager.instance().getDialect("h2"));
        context.setQuerySpace("default");
        context.setInstalledBy("two-process-helper");
        context.setMigrationPaths(new ArrayList<>());
        List<DbMigrationModel> migrations = new ArrayList<>();
        migrations.add(migration);
        context.setMigrations(migrations);
        return context;
    }

    private static DbMigrationModel concurrentMigration() {
        return probeMigration(PROBE_TABLE_CONCURRENT);
    }

    private static DbMigrationModel probeMigration(String probeTable) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(VERSION);
        migration.setDescription("two-process probe " + probeTable);
        List<DbChangeModel> changes = new ArrayList<>();
        changes.add(sqlChange(CHANGE_CREATE, "CREATE TABLE " + probeTable + " (id INT)"));
        changes.add(sqlChange(CHANGE_INSERT, "INSERT INTO " + probeTable + "(id) VALUES (1)"));
        migration.setChangeset(changes);
        return migration;
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("two-process protocol probe");
        change.setBody(body);
        return change;
    }

    // ------------------------------------------------------------------ database

    /**
     * Opens the H2 file database with a bounded reconnect (D16 item 5): after the holder process
     * was killed the H2 server may have to be taken over, which can take a few seconds. The
     * whole retry window is bounded, and a failure carries the last cause.
     */
    private static HikariDataSource openDataSource(Path dbPath) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        Exception last = null;
        int attempt = 0;
        while (System.nanoTime() < deadline) {
            attempt++;
            HikariDataSource dataSource = new HikariDataSource();
            dataSource.setJdbcUrl("jdbc:h2:file:" + dbPath + ";AUTO_SERVER=TRUE");
            dataSource.setDriverClassName("org.h2.Driver");
            dataSource.setUsername("sa");
            dataSource.setPassword("");
            dataSource.setMaximumPoolSize(4);
            dataSource.setMinimumIdle(0);
            dataSource.setConnectionTimeout(3_000L);
            dataSource.setInitializationFailTimeout(-1);
            dataSource.setPoolName("two-process-" + attempt);
            try (Connection ignored = dataSource.getConnection()) {
                return dataSource;
            } catch (Exception e) {
                last = e;
                dataSource.close();
                Thread.sleep(250L);
            }
        }
        throw new IllegalStateException("could not open " + dbPath
                + " within 15s (bounded AUTO_SERVER reconnect)", last);
    }

    private static IJdbcTemplate newJdbcTemplate(HikariDataSource dataSource) {
        JdbcFactory factory = new JdbcFactory();
        ITransactionTemplate transactionTemplate = factory.newTransactionTemplate(dataSource);
        return factory.newJdbcTemplate(transactionTemplate);
    }

    private static int queryInt(IJdbcTemplate jdbcTemplate, String sql) throws Exception {
        Long value = jdbcTemplate.findLong(SQL.begin().append(sql).end(), 0L);
        return value == null ? 0 : value.intValue();
    }

    // ------------------------------------------------------------------ markers / args

    private static void writeMarker(Path marker) {
        try {
            Path parent = marker.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = marker.resolveSibling(marker.getFileName() + ".tmp");
            Files.write(tmp, "1".getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, marker, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            throw new IllegalStateException("could not write marker " + marker, e);
        }
    }

    private static void awaitMarker(Path marker, long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (Files.exists(marker)) {
                return;
            }
            sleepQuietly(50L);
        }
        throw new IllegalStateException("marker " + marker + " was not written within "
                + timeoutMillis + "ms");
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (String arg : args) {
            if (!arg.startsWith("--") || arg.indexOf('=') < 0) {
                throw new IllegalArgumentException("expected --key=value but got: " + arg);
            }
            int pos = arg.indexOf('=');
            options.put(arg.substring(2, pos), arg.substring(pos + 1));
        }
        return options;
    }

    private static String require(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null) {
            throw new IllegalArgumentException("missing required option --" + key);
        }
        return value;
    }
}
