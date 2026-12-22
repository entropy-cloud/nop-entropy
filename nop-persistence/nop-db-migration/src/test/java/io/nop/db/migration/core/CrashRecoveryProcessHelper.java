/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.type.StdSqlType;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.model.ColumnDefinition;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;

/**
 * Child-JVM process of {@code TestCrashRecoveryTwoProcess} (WI7 Phase 4, D11/F14): it is the
 * only place that opens the H2 file database, so the test JVM never touches it.
 *
 * <p>Three roles: {@code CRASH} runs a real two-change migration and blocks at one kill point
 * until the parent kills it; {@code RECOVER} runs the ordinary {@code migrate} command again,
 * which must go through the recovery preamble of the engine (never a direct classifier call);
 * {@code VERIFY} asserts the final ledger state and the probe table effect in its own process.
 * Markers are atomically written files in the work directory; every wait is bounded.</p>
 */
public final class CrashRecoveryProcessHelper {

    /** The recovery command ended in the typed {@code MIGRATION_DIRTY} error (asserted by the parent). */
    public static final int EXIT_TYPED_DIRTY = 45;
    /** The recovery command unexpectedly succeeded where the protocol requires {@code DIRTY}. */
    public static final int EXIT_UNEXPECTED_SUCCESS = 43;
    /** The verifier's assertions failed. */
    public static final int EXIT_VERIFY_FAILED = 44;

    public static final String VERSION = "1.0.0";
    public static final String PROBE_TABLE = "crash_probe";
    public static final String QUERY_SPACE = "default";

    /** The second change of the migration: a probe insert or an invalid statement. */
    public static final String SECOND_INSERT = "insert";
    public static final String SECOND_INVALID = "invalid";

    private static final long BLOCK_TIMEOUT_MILLIS = 120_000L;
    private static final long RELEASE_WAIT_MILLIS = 200L;

    private CrashRecoveryProcessHelper() {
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

        System.out.println("ROLE:" + role + " db=" + dbPath + " work=" + workDir);
        System.out.flush();

        CoreInitialization.initialize();
        HikariDataSource dataSource = openDataSource(dbPath);
        try {
            IJdbcTemplate jdbcTemplate = newJdbcTemplate(dataSource);
            switch (role) {
                case "CRASH":
                    return runCrash(jdbcTemplate, workDir, options);
                case "RECOVER":
                    return runRecover(jdbcTemplate, options);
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
     * Runs the migration with the crash-injecting engine. The engine blocks at the requested
     * kill point until the parent kills the process; reaching the end is a protocol failure.
     */
    private static int runCrash(IJdbcTemplate jdbcTemplate, Path workDir, Map<String, String> options)
            throws Exception {
        String killPoint = require(options, "kill-point");
        String secondChange = options.getOrDefault("second-change", SECOND_INSERT);
        MigrationEngine engine = new CrashInjectingMigrationEngine(workDir, killPoint);
        configure(engine, options);
        engine.migrate(context(jdbcTemplate, secondChange));
        System.out.println("CRASH:NOT_REACHED " + killPoint);
        return 1;
    }

    /**
     * The ordinary {@code migrate} entry: recovery must be the engine's own preamble. The
     * recording engine only observes that the residual scan ran; it does not call a classifier
     * or an action directly.
     */
    private static int runRecover(IJdbcTemplate jdbcTemplate, Map<String, String> options) throws Exception {
        String secondChange = options.getOrDefault("second-change", SECOND_INSERT);
        MigrationEngine engine = new WiringRecordingMigrationEngine();
        configure(engine, options);
        try {
            engine.migrate(context(jdbcTemplate, secondChange));
            System.out.println("RECOVER:SUCCEEDED");
            return 0;
        } catch (NopException e) {
            if (ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode().equals(e.getErrorCode())) {
                System.out.println("TYPED_DIRTY version=" + e.getParam(ARG_VERSION)
                        + " attempt=" + e.getParam(ARG_ATTEMPT)
                        + " state=" + e.getParam(ARG_STATE)
                        + " changeId=" + e.getParam(ARG_CHANGE_ID)
                        + " repairOptions=" + e.getParam(ARG_REPAIR_OPTIONS));
                return EXIT_TYPED_DIRTY;
            }
            e.printStackTrace();
            return 1;
        }
    }

    /**
     * Final assertions run in their own process (the test JVM never opens the database). It
     * fails on any state outside the expected one; an unrecognized residue can not pass.
     */
    private static int runVerify(IJdbcTemplate jdbcTemplate, Map<String, String> options) throws Exception {
        String version = options.getOrDefault("version", VERSION);
        String expectedState = require(options, "expect-state");
        int expectedAttempt = Integer.parseInt(options.getOrDefault("expect-attempt", "1"));
        String expectedChanges = require(options, "expect-changes");
        String expectedTable = require(options, "expect-table");
        int expectedRows = Integer.parseInt(require(options, "expect-rows"));

        MigrationLedgerStore store = new MigrationLedgerStore(jdbcTemplate, QUERY_SPACE);
        List<String> failures = new ArrayList<>();

        NopDbMigrationHistory history = store.loadHistory(version);
        if (history == null) {
            failures.add("no history row for " + version);
        } else {
            if (!expectedState.equals(history.getState())) {
                failures.add("history state must be " + expectedState + " but is " + history.getState());
            }
            if (history.getAttempt() == null || history.getAttempt() != expectedAttempt) {
                failures.add("history attempt must be " + expectedAttempt + " but is " + history.getAttempt());
            }
        }

        boolean tableExists = jdbcTemplate.existsTable(QUERY_SPACE, PROBE_TABLE);
        if ("present".equals(expectedTable) && !tableExists) {
            failures.add("probe table " + PROBE_TABLE + " must exist");
        }
        if ("absent".equals(expectedTable) && tableExists) {
            failures.add("probe table " + PROBE_TABLE + " must not exist");
        }
        int rows = tableExists ? queryInt(jdbcTemplate, "SELECT COUNT(*) FROM " + PROBE_TABLE) : 0;
        if (rows != expectedRows) {
            failures.add("probe table " + PROBE_TABLE + " must have " + expectedRows
                    + " row(s) but has " + rows);
        }

        List<String> changeStates = new ArrayList<>();
        if (history != null) {
            List<NopDbMigrationChange> changes = store.loadChanges(version, expectedAttempt);
            changes.sort((left, right) -> Integer.compare(
                    left.getChangeOrder() == null ? 0 : left.getChangeOrder(),
                    right.getChangeOrder() == null ? 0 : right.getChangeOrder()));
            for (NopDbMigrationChange change : changes) {
                changeStates.add(change.getState());
            }
        }
        String actualChanges = String.join(",", changeStates);
        if (!expectedChanges.equals(actualChanges)) {
            failures.add("change states must be [" + expectedChanges + "] but are [" + actualChanges + "]");
        }

        if (failures.isEmpty()) {
            System.out.println("VERIFY:OK version=" + version + " state=" + expectedState
                    + " attempt=" + expectedAttempt + " changes=" + actualChanges
                    + " probe=" + (tableExists ? "present" : "absent") + " rows=" + rows);
            return 0;
        }
        System.out.println("VERIFY:FAILED " + String.join("; ", failures));
        return EXIT_VERIFY_FAILED;
    }

    // ------------------------------------------------------------------ engine seams

    /**
     * The crash seam of F14: a test subclass overrides {@link MigrationEngine#executeChange}
     * and the {@link MigrationEngine#newHistoryManager} factory. No production branch exists
     * for the test; the marker is written before the process blocks.
     */
    private static final class CrashInjectingMigrationEngine extends MigrationEngine {
        private final Path workDir;
        private final String killPoint;
        private final AtomicBoolean fired = new AtomicBoolean();

        CrashInjectingMigrationEngine(Path workDir, String killPoint) {
            this.workDir = workDir;
            this.killPoint = killPoint;
        }

        @Override
        protected void executeChange(DbChangeModel change, MigrationContext context,
                                     IMigrationRenderer renderer, String version, int changeOrder) {
            crashPoint("after-intent-" + changeOrder);
            super.executeChange(change, context, renderer, version, changeOrder);
            crashPoint("after-execute-" + changeOrder);
        }

        @Override
        protected MigrationHistoryManager newHistoryManager(MigrationContext context) {
            MigrationHistoryManager base = super.newHistoryManager(context);
            MigrationLedgerStore markerStore = new MarkerLedgerStore(context.getJdbcTemplate(),
                    context.getQuerySpace(), base.getLedgerModel(), this::crashPoint);
            MigrationHistoryManager markerManager = new MarkerHistoryManager(
                    context.getJdbcTemplate(), context.getQuerySpace(), markerStore);
            markerManager.setLeaseRegistry(base.getLeaseRegistry());
            return markerManager;
        }

        private void crashPoint(String point) {
            if (!point.equals(killPoint) || !fired.compareAndSet(false, true)) {
                return;
            }
            writeMarker(workDir.resolve(point));
            awaitRelease(workDir.resolve("release"));
        }
    }

    /**
     * Ledger write seam: observes the intent row insert (C1/C6), the result row boundary and
     * the history terminal write (C8/C11) without changing any ledger behaviour.
     */
    private static final class MarkerLedgerStore extends MigrationLedgerStore {
        private final Consumer<String> crashPoint;

        MarkerLedgerStore(IJdbcTemplate jdbcTemplate, String querySpace,
                          MigrationLedgerModel ledgerModel, Consumer<String> crashPoint) {
            super(jdbcTemplate, querySpace, ledgerModel);
            this.crashPoint = crashPoint;
        }

        @Override
        public void insertChange(NopDbMigrationChange row) {
            if (LedgerRunKind.APPLY.name().equals(row.getRunKind())
                    && LedgerStates.RUNNING.equals(row.getState())) {
                crashPoint.accept("before-intent-" + row.getChangeOrder());
            }
            super.insertChange(row);
        }

        @Override
        public void finishApply(String version, int attempt, String terminalState, long executionTime,
                                String errorCode, String errorMessage) {
            crashPoint.accept("before-history-" + terminalState);
            super.finishApply(version, attempt, terminalState, executionTime, errorCode, errorMessage);
        }
    }

    /**
     * Wires the marker store into the engine through the documented history-manager factory
     * seam; every other history behaviour is the production one.
     */
    private static final class MarkerHistoryManager extends MigrationHistoryManager {
        private final MigrationLedgerStore markerStore;

        MarkerHistoryManager(IJdbcTemplate jdbcTemplate, String querySpace,
                             MigrationLedgerStore markerStore) {
            super(jdbcTemplate, querySpace, markerStore.getLedgerModel());
            this.markerStore = markerStore;
        }

        @Override
        public MigrationLedgerStore getLedgerStore() {
            return markerStore;
        }
    }

    /**
     * Recovery wiring observation: prints the residual scan result so the parent can assert
     * that the recovery ran as the {@code migrate} preamble. It never invokes a classifier or
     * an action directly.
     */
    private static final class WiringRecordingMigrationEngine extends MigrationEngine {
        @Override
        protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore store) {
            return new MigrationRecoveryGate(store, getHandlerRegistry()) {
                @Override
                public MigrationRecoveryScan scan() {
                    MigrationRecoveryScan scan = super.scan();
                    System.out.println("RECOVERY:PREAMBLE residues=" + scan.getResidues().size()
                            + " dirty=" + scan.getLedgerScan().hasDirty());
                    System.out.flush();
                    return scan;
                }
            };
        }
    }

    // ------------------------------------------------------------------ engine / model

    private static void configure(MigrationEngine engine, Map<String, String> options) {
        engine.setLockProvider(MigrationLockProvider.GUARD_TABLE.configName());
        engine.setLockWaitTimeout(options.getOrDefault("wait", "30000") + "ms");
        engine.setLockLeaseTime(options.getOrDefault("lease", "3000") + "ms");
        engine.init();
    }

    private static MigrationContext context(IJdbcTemplate jdbcTemplate, String secondChange) {
        MigrationContext context = new MigrationContext();
        // the probe deliberately uses the <sql> escape hatch
        context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(DialectManager.instance().getDialect("h2"));
        context.setQuerySpace(QUERY_SPACE);
        context.setInstalledBy("crash-recovery-helper");
        context.setMigrationPaths(new ArrayList<>());
        List<DbMigrationModel> migrations = new ArrayList<>();
        migrations.add(probeMigration(secondChange));
        context.setMigrations(migrations);
        return context;
    }

    private static DbMigrationModel probeMigration(String secondChange) {
        DbMigrationModel migration = new DbMigrationModel();
        migration.setVersion(VERSION);
        migration.setDescription("crash recovery probe");
        List<DbChangeModel> changes = new ArrayList<>();
        changes.add(createTableChange("c1", PROBE_TABLE));
        changes.add(secondChange(secondChange));
        migration.setChangeset(changes);
        return migration;
    }

    private static CreateTableChange createTableChange(String id, String tableName) {
        CreateTableChange change = new CreateTableChange();
        change.setId(id);
        change.setType("createTable");
        change.setName(tableName);
        ColumnDefinition column = new ColumnDefinition();
        column.setName("id");
        column.setType(StdSqlType.INTEGER);
        column.setPrimaryKey(true);
        column.setNullable(false);
        change.setColumns(Collections.singletonList(column));
        return change;
    }

    private static SqlChange secondChange(String kind) {
        if (SECOND_INVALID.equals(kind)) {
            return sqlChange("c2", "INSERT INTO " + PROBE_TABLE + "_missing (id) VALUES (1)");
        }
        if (!SECOND_INSERT.equals(kind)) {
            throw new IllegalArgumentException("unknown second change: " + kind);
        }
        return sqlChange("c2", "INSERT INTO " + PROBE_TABLE + " (id) VALUES (1)");
    }

    private static SqlChange sqlChange(String id, String body) {
        SqlChange change = new SqlChange();
        change.setId(id);
        change.setType("sql");
        change.setReason("crash recovery protocol probe");
        change.setBody(body);
        return change;
    }

    // ------------------------------------------------------------------ database

    /**
     * H2 file database with a bounded reconnect: after a killed process the H2 server may
     * have to be taken over, which can take a few seconds. The whole window is bounded and
     * every reconnect attempt is printed with its reason.
     */
    private static HikariDataSource openDataSource(Path dbPath) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        Exception last = null;
        int attempt = 0;
        while (System.nanoTime() < deadline) {
            attempt++;
            HikariDataSource dataSource = new HikariDataSource();
            // WRITE_DELAY=0: the process is killed with SIGKILL, so a committed ledger write must
            // already be flushed. H2's default 500ms write delay keeps it in memory and the kill
            // would silently discard the very residue this test needs.
            dataSource.setJdbcUrl("jdbc:h2:file:" + dbPath + ";AUTO_SERVER=TRUE;WRITE_DELAY=0");
            dataSource.setDriverClassName("org.h2.Driver");
            dataSource.setUsername("sa");
            dataSource.setPassword("");
            dataSource.setMaximumPoolSize(4);
            dataSource.setMinimumIdle(0);
            dataSource.setConnectionTimeout(3_000L);
            dataSource.setInitializationFailTimeout(-1);
            dataSource.setPoolName("crash-recovery-" + attempt);
            try (Connection ignored = dataSource.getConnection()) {
                if (attempt > 1) {
                    System.out.println("AUTO_SERVER:RECONNECTED attempt=" + attempt
                            + " reason=" + last);
                    System.out.flush();
                }
                return dataSource;
            } catch (Exception e) {
                last = e;
                dataSource.close();
                Thread.sleep(250L);
            }
        }
        throw new IllegalStateException("could not open " + dbPath
                + " within 15s (bounded AUTO_SERVER reconnect, attempts=" + attempt + ")", last);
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

    /**
     * The parent kills the process at this point, so the release marker is only a bounded
     * escape for a parent that fails to do so: no unbounded wait exists.
     */
    private static void awaitRelease(Path release) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BLOCK_TIMEOUT_MILLIS);
        while (System.nanoTime() < deadline) {
            if (Files.exists(release)) {
                return;
            }
            try {
                Thread.sleep(RELEASE_WAIT_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for the parent kill", e);
            }
        }
        throw new IllegalStateException("the parent did not kill the process within "
                + BLOCK_TIMEOUT_MILLIS + "ms");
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
