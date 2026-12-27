package io.nop.db.migration.core;

import com.zaxxer.hikari.HikariDataSource;
import io.nop.api.core.time.CoreMetrics;
import io.nop.dao.dialect.DialectManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.impl.JdbcFactory;
import io.nop.dao.txn.impl.DefaultTransactionManager;
import io.nop.dao.txn.impl.TransactionTemplateImpl;
import io.nop.dao.utils.DaoHelper;
import io.nop.api.core.time.CoreMetrics;
import io.nop.commons.util.StringHelper;
import io.nop.core.lang.sql.SQL;
import io.nop.db.migration.AbstractMigrationTestCase;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.SqlChange;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Performance baseline evidence harness (plan 2684 WI22 Phase 4, H2-only, D1: measurement
 * only — never a CI gate). Three faces, all timed through the platform clock
 * {@link CoreMetrics#currentTimeMillis()} (no raw {@code System.currentTimeMillis()}):
 * <ol>
 * <li>ledger writes: each conditional update against the ledger table is timed and counted
 * through a recording wrapper over {@link IJdbcTemplate};</li>
 * <li>long migration: one migration with 500 changes end to end — the command completes and
 * the per-change duration distribution stays bounded (no runaway growth);</li>
 * <li>lock hold: hold duration vs command duration and lease-renewal counts with a short
 * lease, through the {@code newCommandLock} test seam.</li>
 * </ol>
 * The numbers are printed as {@code PERF-BASELINE} lines so the analysis report can quote
 * the surefire-captured output. This class is measurement evidence, not a correctness gate.
 */
class TestMigrationPerformanceBaseline extends AbstractMigrationTestCase {

    private static final String QUERY_SPACE = "default";

    /** Face 1: 5 migrations x 100 changes; every ledger write timed and counted. */
    @Test
    void testLedgerWriteBaselineMultiMigration() {
        int migrations = 5;
        int changesPerMigration = 100;
        List<DbMigrationModel> models = buildModels("1.0.", migrations, changesPerMigration,
                "perf_ledger");

        LedgerWriteRecording templateRecording = new LedgerWriteRecording();
        PerfEnv env = new PerfEnv("perf-ledger", models, templateRecording);
        try {
            long commandStart = CoreMetrics.currentTimeMillis();
            MigrationResult result = env.engine.migrate(env.newContext(null));
            long commandWallMillis = CoreMetrics.currentTimeMillis() - commandStart;

            long totalChanges = (long) migrations * changesPerMigration;
            assertEquals(totalChanges, env.changeSucceededCount,
                    "every change reports one CHANGE_SUCCEEDED");
            assertTrue(result.getRecords().stream()
                            .filter(r -> r.getVersion() != null)
                            .count() >= migrations,
                    "the command result covers the migrations");

            // every change performs at least two ledger writes (RUNNING intent + terminal state)
            assertTrue(templateRecording.writeCount.get() >= 2 * totalChanges,
                    "at least two conditional ledger writes per change, got "
                            + templateRecording.writeCount + " for " + totalChanges + " changes");

            long totalWriteMillis = templateRecording.totalWriteMillis.get();
            long maxWriteMillis = templateRecording.maxWriteMillis.get();
            long sumChangeMillis = env.changeDurationMillis.stream().mapToLong(Long::longValue).sum();
            double meanChangeMillis = (double) sumChangeMillis / totalChanges;

            System.out.println("PERF-BASELINE face=ledger migrations=" + migrations
                    + " changesPerMigration=" + changesPerMigration
                    + " totalChanges=" + totalChanges
                    + " commandWallMillis=" + commandWallMillis
                    + " ledgerWriteCount=" + templateRecording.writeCount.get()
                    + " ledgerWriteTotalMillis=" + totalWriteMillis
                    + " ledgerWriteMaxMillis=" + maxWriteMillis
                    + " ledgerWriteMeanMicros="
                    + (totalWriteMillis * 1000.0 / templateRecording.writeCount.get())
                    + " changeDurationMeanMillis=" + meanChangeMillis
                    + " changeDurationSumMillis=" + sumChangeMillis
                    + " ledgerShareOfChangeTime="
                    + (totalChanges > 0 ? (100.0 * totalWriteMillis / sumChangeMillis) : 0.0));
        } finally {
            env.close();
        }
    }

    /**
     * Face 2 + 3: one migration with 500 changes end to end (boundedness), and the lock hold
     * with a short lease (renewal period = lease / 3) so a multi-second command forces real
     * lease renewals.
     */
    @Test
    void testLongMigrationBoundednessAndLockHoldBaseline() {
        int changes = 500;
        List<DbMigrationModel> models = buildModels("2.0.", 1, changes, "perf_long");

        TimedMigrationLock lock = new TimedMigrationLock(1_500L);
        PerfEnv env = new PerfEnv("perf-long", models, null, lock);
        try {
            long commandStart = CoreMetrics.currentTimeMillis();
            MigrationResult result = env.engine.migrate(env.newContext(null));
            long commandWallMillis = CoreMetrics.currentTimeMillis() - commandStart;

            assertEquals(changes, env.changeSucceededCount, "all 500 changes succeed");
            assertTrue(lock.acquired && lock.released, "the command lock was acquired and released");

            // boundedness: the tail of the run must not blow up relative to the head
            double headMean = meanOf(env.changeDurationMillis.subList(0, 100));
            double tailMean = meanOf(env.changeDurationMillis.subList(changes - 100, changes));
            double tailHeadRatio = headMean > 0 ? tailMean / headMean : 1.0;
            assertTrue(tailHeadRatio < 10.0,
                    "no runaway growth: tail/head mean change duration ratio " + tailHeadRatio);

            long holdMillis = lock.holdMillis;
            int renewals = lock.renewCount.get();
            long expectedRenewalPeriod = lock.leaseTimeMillis / 3;
            assertTrue(holdMillis > lock.leaseTimeMillis,
                    "the command outlives one lease period so renewal really ran");
            assertTrue(renewals >= 1, "at least one lease renewal happened, got " + renewals);

            System.out.println("PERF-BASELINE face=long-migration changes=" + changes
                    + " commandWallMillis=" + commandWallMillis
                    + " changeDurationMeanMillis=" + meanOf(env.changeDurationMillis)
                    + " changeDurationMaxMillis="
                    + env.changeDurationMillis.stream().mapToLong(Long::longValue).max().orElse(0)
                    + " head100MeanMillis=" + headMean
                    + " tail100MeanMillis=" + tailMean
                    + " tailHeadRatio=" + tailHeadRatio);
            System.out.println("PERF-BASELINE face=lock-hold leaseMillis=" + lock.leaseTimeMillis
                    + " renewalPeriodMillis=" + expectedRenewalPeriod
                    + " holdMillis=" + holdMillis
                    + " renewals=" + renewals
                    + " holdVsCommandDeltaMillis=" + (holdMillis - commandWallMillis)
                    + " holdEqualsCommandWithinJoinBound="
                    + (Math.abs(holdMillis - commandWallMillis) <= 5_000L));
        } finally {
            env.close();
        }
    }

    static double meanOf(List<Long> values) {
        return values.isEmpty() ? 0.0 : values.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    List<DbMigrationModel> buildModels(String versionPrefix, int migrations, int changesPer,
                                       String tablePrefix) {
        List<DbMigrationModel> models = new ArrayList<>();
        for (int m = 0; m < migrations; m++) {
            List<DbChangeModel> changes = new ArrayList<>();
            for (int c = 0; c < changesPer; c++) {
                int n = m * changesPer + c;
                SqlChange change = new SqlChange();
                change.setId(tablePrefix + "-c" + n);
                boolean pause = c % 50 == 25;
                change.setType(pause ? "pause" : "sql");
                change.setReason("wi22 phase 4 performance baseline");
                if (!pause) {
                    change.setBody("CREATE TABLE " + tablePrefix + "_t" + n + " (id INT)");
                }
                changes.add(change);
            }
            DbMigrationModel model = new DbMigrationModel();
            model.setVersion(versionPrefix + m);
            model.setDescription("wi22 phase 4 baseline " + tablePrefix + " #" + m);
            model.setChangeset(changes);
            models.add(model);
        }
        return models;
    }

    /**
     * One isolated H2 environment per test: own database (random suffix, fork safe), own
     * transaction manager, own engine. The jdbc template handed to the engine may be wrapped
     * by a {@link LedgerWriteRecording} proxy; the raw template stays available for probes.
     */
    final class PerfEnv {
        final String querySpace;
        final HikariDataSource dataSource;
        final IJdbcTemplate rawTemplate;
        final IJdbcTemplate engineTemplate;
        final IDialect dialect;
        final List<MigrationEvent> events = Collections.synchronizedList(new ArrayList<>());
        final List<Long> changeDurationMillis = Collections.synchronizedList(new ArrayList<>());
        final MigrationEngine engine;
        volatile int changeSucceededCount;

        PerfEnv(String name, List<DbMigrationModel> models, LedgerWriteRecording recording) {
            this(name, models, recording, null);
        }

        PerfEnv(String name, List<DbMigrationModel> models, LedgerWriteRecording recording,
                IMigrationLock commandLock) {
            this.querySpace = name;
            this.dataSource = new HikariDataSource();
            this.dataSource.setJdbcUrl("jdbc:h2:mem:" + name + "-" + StringHelper.generateUUID()
                    + ";DB_CLOSE_DELAY=-1");
            this.dataSource.setDriverClassName("org.h2.Driver");
            this.dataSource.setUsername("sa");
            this.dataSource.setPassword("");
            this.dataSource.setMaximumPoolSize(4);
            JdbcFactory factory = new JdbcFactory();
            DefaultTransactionManager txnManager = new DefaultTransactionManager();
            txnManager.setDefaultFactory(new io.nop.dao.jdbc.txn.JdbcTransactionFactory(dataSource));
            if (!DaoHelper.isDefaultQuerySpace(querySpace)) {
                txnManager.addQuerySpace(querySpace, dataSource);
            }
            TransactionTemplateImpl txnTemplate =
                    (TransactionTemplateImpl) factory.newTransactionTemplate(dataSource);
            txnTemplate.setTransactionManager(txnManager);
            this.rawTemplate = factory.newJdbcTemplate(txnTemplate);
            this.engineTemplate = recording == null ? rawTemplate : recording.wrap(rawTemplate);
            this.dialect = DialectManager.instance().getDialect("h2");
            // workload pacing (not measurement): every 50th change is a pause change; with a
            // short-lease lock this keeps the command alive past one lease period so the
            // lease renewer really renews
            MigrationEngine base = new MigrationEngine();
            base.registerExecutor("pause", (change, context, dialect) -> {
                try {
                    Thread.sleep(200L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            if (commandLock != null) {
                base = new MigrationEngine() {
                    @Override
                    protected IMigrationLock newCommandLock(MigrationContext context) {
                        return commandLock;
                    }
                };
                base.registerExecutor("pause", (change, context, dialect) -> {
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            base.addMigrationEventListener(this::record);
            this.engine = base;
            this.models = models;
        }

        final List<DbMigrationModel> models;

        MigrationContext newContext(Object ignored) {
            MigrationContext context = new MigrationContext();
            context.setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy.ALLOW);
            context.setJdbcTemplate(engineTemplate);
            context.setDialect(dialect);
            context.setQuerySpace(querySpace);
            context.setInstalledBy("perf-baseline");
            context.setMigrationPaths(Collections.emptyList());
            context.setMigrations(models);
            context.setLockWaitTimeoutMillis(30_000L);
            context.setLockLeaseTimeMillis(30_000L);
            return context;
        }

        synchronized void record(MigrationEvent event) {
            events.add(event);
            if (event.getType() == MigrationEventType.CHANGE_SUCCEEDED) {
                changeSucceededCount++;
                Long duration = event.getDurationMs();
                if (duration != null) {
                    changeDurationMillis.add(duration);
                }
            }
        }

        void close() {
            dataSource.close();
        }
    }

    /**
     * Recording wrapper over {@link IJdbcTemplate}: counts and times every executed statement
     * that targets the ledger history table (the conditional ledger writes).
     */
    static final class LedgerWriteRecording {
        final AtomicInteger writeCount = new AtomicInteger();
        final AtomicLong totalWriteMillis = new AtomicLong();
        final AtomicLong maxWriteMillis = new AtomicLong();

        IJdbcTemplate wrap(IJdbcTemplate delegate) {
            return (IJdbcTemplate) Proxy.newProxyInstance(IJdbcTemplate.class.getClassLoader(),
                    new Class<?>[]{IJdbcTemplate.class}, (proxy, method, args) -> {
                        SQL sql = findSql(args);
                        boolean ledgerWrite = sql != null
                                && sql.getText() != null
                                && containsLedgerTable(sql.getText());
                        if (!ledgerWrite) {
                            return invoke(delegate, method, args);
                        }
                        long start = CoreMetrics.currentTimeMillis();
                        try {
                            return invoke(delegate, method, args);
                        } finally {
                            long took = CoreMetrics.currentTimeMillis() - start;
                            writeCount.incrementAndGet();
                            totalWriteMillis.addAndGet(took);
                            maxWriteMillis.accumulateAndGet(took, Math::max);
                        }
                    });
        }

        static boolean containsLedgerTable(String text) {
            String lower = text.toLowerCase();
            return lower.contains(MigrationLedgerModel.HISTORY_TABLE_NAME)
                    || lower.contains(MigrationLedgerModel.CHANGE_TABLE_NAME);
        }

        private SQL findSql(Object[] args) {
            if (args == null) {
                return null;
            }
            for (Object arg : args) {
                if (arg instanceof SQL) {
                    return (SQL) arg;
                }
            }
            return null;
        }

        private Object invoke(IJdbcTemplate delegate, java.lang.reflect.Method method, Object[] args) {
            try {
                return method.invoke(delegate, args);
            } catch (ReflectiveOperationException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                throw new IllegalStateException("template call failed: " + method, cause);
            }
        }
    }

    /**
     * Command lock test double that times the hold window and counts lease renewals, all on
     * the platform clock. The handle registers in the lease registry exactly like the real
     * {@link ResourceLockMigrationLock} so the renewer thread renews it.
     */
    static final class TimedMigrationLock implements IMigrationLock {
        final long leaseTimeMillis;
        final MigrationLeaseRegistry registry = new MigrationLeaseRegistry();
        final AtomicInteger renewCount = new AtomicInteger();
        volatile boolean acquired;
        volatile boolean released;
        volatile long holdMillis;

        TimedMigrationLock(long leaseTimeMillis) {
            this.leaseTimeMillis = leaseTimeMillis;
        }

        @Override
        public MigrationLockProvider getProvider() {
            return MigrationLockProvider.RESOURCE_LOCK;
        }

        @Override
        public MigrationLeaseRegistry getLeaseRegistry() {
            return registry;
        }

        @Override
        public long getLeaseTimeMillis() {
            return leaseTimeMillis;
        }

        @Override
        public IMigrationLockHandle acquire(String querySpace) {
            acquired = true;
            long acquireAt = CoreMetrics.currentTimeMillis();
            IMigrationLockHandle handle = new IMigrationLockHandle() {
                @Override
                public String getResourceId() {
                    return IMigrationLock.resourceId(querySpace);
                }

                @Override
                public String getHolderId() {
                    return "perf-baseline-holder";
                }

                @Override
                public boolean isHeld() {
                    return acquired && !released;
                }

                @Override
                public boolean isHoldingLock() {
                    return isHeld();
                }

                @Override
                public boolean renew() {
                    renewCount.incrementAndGet();
                    return true;
                }

                @Override
                public void release() {
                    holdMillis = CoreMetrics.currentTimeMillis() - acquireAt;
                    released = true;
                }
            };
            registry.register(handle);
            return handle;
        }
    }
}
