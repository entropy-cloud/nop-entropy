/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical-entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.datasource.ReadWriteHint;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.executor.AddColumnExecutor;
import io.nop.db.migration.executor.AlterColumnExecutor;
import io.nop.db.migration.executor.CreateIndexExecutor;
import io.nop.db.migration.executor.CreateTableExecutor;
import io.nop.db.migration.executor.CreateViewExecutor;
import io.nop.db.migration.executor.CustomChangeExecutor;
import io.nop.db.migration.executor.DbTypeFilterExecutor;
import io.nop.db.migration.executor.DeleteDataExecutor;
import io.nop.db.migration.executor.DropColumnExecutor;
import io.nop.db.migration.executor.DropIndexExecutor;
import io.nop.db.migration.executor.DropTableExecutor;
import io.nop.db.migration.executor.DropViewExecutor;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.executor.InsertDataExecutor;
import io.nop.db.migration.executor.RenameTableExecutor;
import io.nop.db.migration.executor.SqlExecutor;
import io.nop.db.migration.executor.UpdateDataExecutor;
import io.nop.db.migration.model.ColumnExistsPrecondition;
import io.nop.db.migration.model.CustomConditionPrecondition;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.ForeignKeyExistsPrecondition;
import io.nop.db.migration.model.IndexExistsPrecondition;
import io.nop.db.migration.model.TableExistsPrecondition;
import io.nop.db.migration.precondition.ColumnExistsChecker;
import io.nop.db.migration.precondition.CustomConditionChecker;
import io.nop.db.migration.precondition.ForeignKeyExistsChecker;
import io.nop.db.migration.precondition.IPreconditionChecker;
import io.nop.db.migration.precondition.IndexExistsChecker;
import io.nop.db.migration.precondition.TableExistsChecker;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_CHECKSUM;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DUPLICATE_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE;

public class MigrationEngine {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationEngine.class);

    private final MigrationFileScanner scanner = new MigrationFileScanner();
    private final MigrationExecutor executor = new MigrationExecutor();
    // 2.5-C1-002（plan 2554 裁定 F）：注册面并发化——裸 HashMap 在并发 registerExecutor 下
    // 有丢失更新/结构损坏风险，改用 ConcurrentHashMap（构造后配置期调用契约见 registerExecutor）
    private final Map<String, IChangeExecutor> changeExecutors = new ConcurrentHashMap<>();
    private final Map<Class<?>, IPreconditionChecker> preconditionCheckers = new ConcurrentHashMap<>();
    private DbTypeFilterExecutor dbTypeFilterExecutor;

    /**
     * Optional platform lock manager (the default bean is {@code nopSysDaoResourceLockManager} when
     * nop-sys-dao is present). Injected optionally: a standalone process without it uses the
     * guard-table fallback (D17).
     */
    @Inject
    @Nullable
    protected IResourceLockManager resourceLockManager;

    @InjectValue("@cfg:" + MigrationLockConfig.CONFIG_LOCK_PROVIDER + "|auto")
    protected String lockProvider = MigrationLockProvider.AUTO.configName();

    @InjectValue("@cfg:" + MigrationLockConfig.CONFIG_LOCK_WAIT_TIMEOUT + "|30s")
    protected String lockWaitTimeout = "30s";

    @InjectValue("@cfg:" + MigrationLockConfig.CONFIG_LOCK_LEASE_TIME + "|60s")
    protected String lockLeaseTime = "60s";

    /** Resolved exactly once; {@code null} until then (D17: never re-resolved, never switched). */
    private volatile MigrationLockConfig resolvedLockConfig;
    private volatile IResourceLockManager resolvedLockManager;

    public void setResourceLockManager(IResourceLockManager resourceLockManager) {
        this.resourceLockManager = resourceLockManager;
    }

    public void setLockProvider(String lockProvider) {
        this.lockProvider = lockProvider;
    }

    public void setLockWaitTimeout(String lockWaitTimeout) {
        this.lockWaitTimeout = lockWaitTimeout;
    }

    public void setLockLeaseTime(String lockLeaseTime) {
        this.lockLeaseTime = lockLeaseTime;
    }

    public MigrationEngine() {
        registerDefaultExecutors();
        registerDefaultPreconditionCheckers();
    }

    protected void registerDefaultExecutors() {
        registerExecutor(CreateTableExecutor.CHANGE_TYPE, new CreateTableExecutor());
        registerExecutor(DropTableExecutor.CHANGE_TYPE, new DropTableExecutor());
        registerExecutor(RenameTableExecutor.CHANGE_TYPE, new RenameTableExecutor());
        registerExecutor(AddColumnExecutor.CHANGE_TYPE, new AddColumnExecutor());
        registerExecutor(DropColumnExecutor.CHANGE_TYPE, new DropColumnExecutor());
        registerExecutor(AlterColumnExecutor.CHANGE_TYPE, new AlterColumnExecutor());
        registerExecutor(CreateIndexExecutor.CHANGE_TYPE, new CreateIndexExecutor());
        registerExecutor(DropIndexExecutor.CHANGE_TYPE, new DropIndexExecutor());
        registerExecutor(CreateViewExecutor.CHANGE_TYPE, new CreateViewExecutor());
        registerExecutor(DropViewExecutor.CHANGE_TYPE, new DropViewExecutor());
        registerExecutor(SqlExecutor.CHANGE_TYPE, new SqlExecutor());
        registerExecutor(InsertDataExecutor.CHANGE_TYPE, new InsertDataExecutor());
        registerExecutor(UpdateDataExecutor.CHANGE_TYPE, new UpdateDataExecutor());
        registerExecutor(DeleteDataExecutor.CHANGE_TYPE, new DeleteDataExecutor());
        registerExecutor(CustomChangeExecutor.CHANGE_TYPE, new CustomChangeExecutor());

        dbTypeFilterExecutor = new DbTypeFilterExecutor();
        for (Map.Entry<String, IChangeExecutor> entry : changeExecutors.entrySet()) {
            dbTypeFilterExecutor.registerExecutor(entry.getKey(), entry.getValue());
        }
        registerExecutor(DbTypeFilterExecutor.CHANGE_TYPE, dbTypeFilterExecutor);
    }

    protected void registerDefaultPreconditionCheckers() {
        registerPreconditionChecker(TableExistsPrecondition.class, new TableExistsChecker());
        registerPreconditionChecker(ColumnExistsPrecondition.class, new ColumnExistsChecker());
        registerPreconditionChecker(IndexExistsPrecondition.class, new IndexExistsChecker());
        registerPreconditionChecker(ForeignKeyExistsPrecondition.class, new ForeignKeyExistsChecker());
        registerPreconditionChecker(CustomConditionPrecondition.class, new CustomConditionChecker());
    }

    public void registerPreconditionChecker(Class<?> preconditionClass, IPreconditionChecker checker) {
        preconditionCheckers.put(preconditionClass, checker);
    }

    /**
     * 2.5-C1-002（plan 2554 裁定 F）：构造后配置期调用契约——本方法仅在引擎构造/初始化阶段
     * 注册变更执行器，不得与 migrate/rollback 执行期并发调用。注册面本身为 ConcurrentHashMap，
     * 并发注册不丢失，但执行期变更注册不属于受支持契约。
     */
    public void registerExecutor(String changeType, IChangeExecutor executor) {
        changeExecutors.put(changeType, executor);
        this.executor.registerExecutor(changeType, executor);
        // dbTypeFilter dispatches nested changes through its own executor table,
        // so executors registered after construction must be visible there too
        if (dbTypeFilterExecutor != null) {
            dbTypeFilterExecutor.registerExecutor(changeType, executor);
        }
    }

    // ------------------------------------------------------------------
    // command lock (D1/D2/D8/D10/D17)
    // ------------------------------------------------------------------

    /**
     * Bean lifecycle: resolves the lock carrier once at engine initialization (D17).
     */
    @PostConstruct
    public void init() {
        resolveLockConfig(null);
    }

    /**
     * Resolves the command-lock carrier exactly once per engine instance. Bean initialization
     * calls it without a context; a programmatic engine that was never initialized resolves on
     * its first command with that context's lock manager. Afterwards the carrier is frozen: a
     * later manager or provider value is ignored, never switched.
     */
    protected MigrationLockConfig resolveLockConfig(MigrationContext context) {
        MigrationLockConfig config = resolvedLockConfig;
        if (config != null) {
            return config;
        }
        synchronized (this) {
            if (resolvedLockConfig == null) {
                IResourceLockManager manager = context == null ? null : context.getLockManager();
                if (manager == null) {
                    manager = resourceLockManager;
                }
                MigrationLockProvider configured = context != null && context.getLockProvider() != null
                        ? context.getLockProvider() : MigrationLockProvider.parse(lockProvider);
                long waitTimeMillis = MigrationLockConfig.parseMillis(lockWaitTimeout,
                        MigrationLockConfig.CONFIG_LOCK_WAIT_TIMEOUT);
                long leaseTimeMillis = MigrationLockConfig.parseMillis(lockLeaseTime,
                        MigrationLockConfig.CONFIG_LOCK_LEASE_TIME);
                MigrationLockConfig resolved = MigrationLockConfig.resolve(configured, manager != null,
                        waitTimeMillis, leaseTimeMillis);
                resolvedLockManager = manager;
                resolvedLockConfig = resolved;
                // D15: the carrier selection is logged with the querySpace it applies to
                String querySpace = context == null || context.getQuerySpace() == null
                        ? "default" : context.getQuerySpace();
                LOG.info("nop.db.migration.lock-provider-resolved: querySpace={}, configured={}, provider={}, "
                                + "lockManager={}, waitTimeMillis={}, leaseTimeMillis={}",
                        querySpace, configured.configName(), resolved.getProvider().configName(),
                        manager == null ? "none" : manager.getClass().getName(),
                        waitTimeMillis, leaseTimeMillis);
                // D7: the lease guarantee is conditional on this explicit assumption
                LOG.info("nop.db.migration.lock-lease-assumption: the lease ({}ms, renewal every {}ms) is "
                                + "assumed to exceed the longest stop-the-world pause and the longest single "
                                + "statement, and the renewal must be able to obtain CPU and a database "
                                + "connection before the lease expires",
                        leaseTimeMillis, Math.max(1L, leaseTimeMillis / 3));
            }
            return resolvedLockConfig;
        }
    }

    /**
     * Effective lock configuration of one command: the frozen carrier plus the optional
     * per-command wait/lease overrides of the context (D13). The resolved values are published
     * into the context, which only carries them for downstream components.
     */
    protected MigrationLockConfig lockConfig(MigrationContext context) {
        MigrationLockConfig config = resolveLockConfig(context);
        MigrationLockConfig effective = config.withTimings(context.getLockWaitTimeoutMillis(),
                context.getLockLeaseTimeMillis());
        context.setLockProvider(effective.getProvider());
        if (context.getLockManager() == null) {
            context.setLockManager(resolvedLockManager);
        }
        return effective;
    }

    /**
     * The lock factory shared by every writing entry (migrate / rollback / upgrade-ledger, D8).
     */
    protected MigrationLockFactory newLockFactory(MigrationContext context) {
        return new MigrationLockFactory(lockConfig(context), resolvedLockManager, context.getJdbcTemplate());
    }

    /**
     * The command lock of one command (test seam).
     */
    protected IMigrationLock newCommandLock(MigrationContext context) {
        return newLockFactory(context).newCommandLock();
    }

    /**
     * Command envelope (D10): the lock is acquired before any bootstrap/marker gate, scanning,
     * execution or ledger write and released in {@code finally}; the whole segment runs with
     * the primary read/write hint.
     */
    protected <T> T withCommandLock(MigrationContext context, Supplier<T> task) {
        String querySpace = context.getQuerySpace();
        IMigrationLock lock = newCommandLock(context);
        LOG.info("nop.db.migration.command-lock: querySpace={}, provider={}, resource={}",
                querySpace, lock.getProvider().configName(), IMigrationLock.resourceId(querySpace));
        return ReadWriteHint.runWithPrimary(() -> {
            return lock.withLock(querySpace, task);
        });
    }

    public MigrationResult migrate(MigrationContext context) {
        return withCommandLock(context, () -> doMigrate(context));
    }

    private MigrationResult doMigrate(MigrationContext context) {
        MigrationHistoryManager historyManager = newHistoryManager(context);

        historyManager.ensureHistoryTableExists(context.getDialect());

        List<DbMigrationModel> migrations;
        if (context.getMigrations() != null && !context.getMigrations().isEmpty()) {
            migrations = context.getMigrations();
        } else {
            migrations = scanner.scan(context.getMigrationPaths(), context.getParseMode());
        }

        // never sort the caller's list in place: an immutable list (List.of)
        // would throw UnsupportedOperationException, and a mutable one must
        // not have its order mutated as a side effect
        migrations = new ArrayList<>(migrations);
        Collections.sort(migrations, MigrationVersionComparator.INSTANCE);

        MigrationResult result = new MigrationResult();

        for (DbMigrationModel migration : migrations) {
            if (migration.isIgnore()) {
                continue;
            }
            if (migration.getRunOn() == RunOnChange.NEVER) {
                continue;
            }
            if (!context.matchesContext(migration.getContexts())) {
                continue;
            }
            if (!matchesLabels(context, migration)) {
                continue;
            }
            migrateOne(migration, context, historyManager, result);
        }

        return result;
    }

    /**
     * State-machine driven migrate of one migration (D10).
     *
     * <p>The first attempt of a version is created with insert-if-absent; a lost
     * race exits typed without executing anything. The attempt number is
     * allocated by a single conditional update, so exactly one caller can turn
     * PENDING (or a repeatable SUCCEEDED) into RUNNING.</p>
     */
    private void migrateOne(DbMigrationModel migration, MigrationContext context,
                            MigrationHistoryManager historyManager, MigrationResult result) {
        // D6: change boundary - a lost command lease aborts before any ledger write
        MigrationLockSession.checkBoundary();
        String version = migration.getVersion();
        boolean repeatable = MigrationVersionComparator.isRepeatable(version);
        MigrationLedgerStore store = historyManager.getLedgerStore();

        NopDbMigrationHistory row = store.loadHistory(version);
        if (row == null) {
            store.insertHistoryIfAbsent(newPendingRow(store, migration, context));
            row = store.loadHistory(version);
            if (row == null) {
                throw new NopException(ERR_DB_MIGRATION_HISTORY_QUERY_FAILED)
                        .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                        .param(ARG_QUERY_SPACE, context.getQuerySpace());
            }
        }

        String state = row.getState();
        LedgerStateMachine.requireKnownHistoryState(state, MigrationLedgerModel.HISTORY_TABLE_NAME);

        if (LedgerStates.isApplied(state)) {
            if (MigrationChecksumAlgorithms.isLegacy(row.getChecksumVersion())) {
                // D8: a legacy checksum was computed over the pre-v2 model
                // serialization and can not be reproduced. Warn and continue
                // without comparing; never fall back to another algorithm.
                warnLegacyChecksum(version, row.getChecksumVersion());
                return;
            }
            // recompute with the STORED version, not with the latest
            // algorithm; an unregistered version fails typed here even
            // when the stored checksum value is missing
            String newChecksum = calculateChecksum(row.getChecksumVersion(), migration);
            if (row.getChecksum() != null && !row.getChecksum().equals(newChecksum)) {
                if (!repeatable) {
                    if (context.isValidateChecksum()) {
                        throw new NopException(ERR_DB_MIGRATION_CHECKSUM_MISMATCH)
                                .param(ARG_VERSION, version)
                                .param(ARG_CHECKSUM_VERSION, row.getChecksumVersion())
                                .param(ARG_EXPECTED_CHECKSUM, row.getChecksum())
                                .param(ARG_CHECKSUM, newChecksum);
                    }
                    return;
                }
                // repeatable migrations re-run when their content changed
                // (Flyway semantics): SUCCEEDED -> RUNNING with a new attempt
                runApply(migration, context, store, result, row, true);
            }
            return;
        }

        if (LedgerStates.ROLLED_BACK.equals(state)) {
            store.resetToPending(version, requireAttempt(row));
            row = store.loadHistory(version);
        }

        if (LedgerStates.PENDING.equals(row.getState())) {
            runApply(migration, context, store, result, row, repeatable);
            return;
        }

        if (LedgerStates.RUNNING.equals(row.getState())) {
            // a RUNNING row means another execution (or a crash residue) owns the
            // version; never continue it implicitly
            throw concurrentModification(version, LedgerStates.PENDING, requireAttempt(row),
                    row.getState(), row.getAttempt());
        }

        // FAILED / DIRTY / ROLLING_BACK: the state machine classifies the edge.
        // FAILED/DIRTY repair edges are UNSUPPORTED in WI2 (typed error), never
        // a silent skip.
        LedgerStateMachine.requireHistoryTransition(version, row.getState(), LedgerStates.RUNNING, repeatable);
    }

    /**
     * Observability seam for the D8 legacy-checksum skip: the warning is the
     * only signal that a stored checksum is no longer protected, so tests
     * override this method to assert it was emitted.
     */
    protected void warnLegacyChecksum(String version, String checksumVersion) {
        LOG.warn("nop.db-migration.legacy-checksum: version={}, checksumVersion={}, "
                + "stored checksum is not compared",
            version, checksumVersion);
    }

    /**
     * Allocates a new APPLY attempt and executes the migration inside it. The
     * change ledger is written change-by-change (intent first, result second);
     * the history state is written last and is the commit point.
     */
    private void runApply(DbMigrationModel migration, MigrationContext context, MigrationLedgerStore store,
                          MigrationResult result, NopDbMigrationHistory row, boolean repeatable) {
        String version = migration.getVersion();
        int expectedAttempt = requireAttempt(row);
        List<PreparedChange> prepared = prepareChanges(version, migration.getChangeset());

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("description", migration.getDescription());
        metadata.put("type", repeatable ? "REPEATABLE" : "VERSIONED");
        metadata.put("scriptLocation", migration.getLocation() == null ? null : migration.getLocation().getPath());
        String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
        metadata.put("checksum", calculateChecksum(checksumVersion, migration));
        metadata.put("checksumVersion", checksumVersion);
        metadata.put("installedBy", context.getInstalledBy());
        metadata.put("installedOn", now());
        metadata.put("errorCode", null);
        metadata.put("errorMessage", null);

        MigrationLockSession.checkBoundary();
        int attempt = store.beginApply(version, row.getState(), expectedAttempt, repeatable, metadata);
        executeApply(migration, context, store, result, attempt, prepared);
    }

    private void executeApply(DbMigrationModel migration, MigrationContext context, MigrationLedgerStore store,
                              MigrationResult result, int attempt, List<PreparedChange> prepared) {
        String version = migration.getVersion();
        long start = CoreMetrics.currentTimeMillis();
        int succeeded = 0;
        Exception failure = null;

        MigrationLockSession.checkBoundary();
        try {
            checkPreconditions(migration, context);
        } catch (Exception e) {
            failure = e;
        }

        if (failure == null) {
            for (int i = 0; i < prepared.size(); i++) {
                // D6: boundary before the change's intent row and its DDL
                MigrationLockSession.checkBoundary();
                PreparedChange pc = prepared.get(i);
                NopDbMigrationChange changeRow = newChangeRow(store, version, attempt, attempt,
                        LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
                store.insertChange(changeRow);
                long changeStart = CoreMetrics.currentTimeMillis();
                try {
                    executeChange(pc.getChange(), context);
                } catch (Exception e) {
                    if (MigrationLockSession.isLockLost(e)) {
                        // blocking: no result row, no skip marking, no failFast/failOnError skip
                        throw NopException.adapt(e);
                    }
                    store.finishChange(changeRow, LedgerStates.FAILED,
                            CoreMetrics.currentTimeMillis() - changeStart, errorCode(e), errorMessage(e));
                    insertSkipped(store, version, attempt, attempt, LedgerRunKind.APPLY, prepared, i + 1);
                    failure = e;
                    break;
                }
                // D6: a lease lost during the change is detected before its result is recorded
                MigrationLockSession.checkBoundary();
                store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                        CoreMetrics.currentTimeMillis() - changeStart, null, null);
                succeeded++;
            }
        }

        long executionTime = CoreMetrics.currentTimeMillis() - start;

        if (failure != null) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            // a successful prefix means the database may be partially changed:
            // DIRTY, not FAILED. The complete recovery decision table is WI7.
            String terminalState = succeeded > 0 ? LedgerStates.DIRTY : LedgerStates.FAILED;
            store.finishApply(version, attempt, terminalState, executionTime,
                    errorCode(failure), errorMessage(failure));
            result.addRecord(newRecord(migration, attempt, terminalState, executionTime, failure));

            if (context.isFailFast() && migration.isFailOnError()) {
                throw NopException.adapt(failure);
            }
            return;
        }

        // D6: the commit point is a boundary too; a lost lease never writes SUCCEEDED
        MigrationLockSession.checkBoundary();
        store.finishApply(version, attempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        result.addRecord(newRecord(migration, attempt, LedgerStates.SUCCEEDED, executionTime, null));
    }

    /**
     * Validates the change identities and computes the per-change checksums
     * before any state is allocated: a model-level error must not leave a
     * RUNNING attempt behind.
     */
    private List<PreparedChange> prepareChanges(String version, List<DbChangeModel> changeset) {
        List<PreparedChange> prepared = new ArrayList<>();
        if (changeset == null) {
            return prepared;
        }
        String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
        Set<String> changeIds = new HashSet<>();
        for (DbChangeModel change : changeset) {
            String checksum = MigrationChecksumAlgorithms.changeChecksum(checksumVersion, change);
            String changeId = change.getId();
            if (!changeIds.add(changeId)) {
                throw new NopException(ERR_DB_MIGRATION_DUPLICATE_CHANGE_ID)
                        .param(ARG_VERSION, version)
                        .param(ARG_CHANGE_ID, changeId);
            }
            prepared.add(new PreparedChange(change, changeId, checksum, checksumVersion));
        }
        return prepared;
    }

    private void insertSkipped(MigrationLedgerStore store, String version, int attempt, int applyAttempt,
                               LedgerRunKind runKind, List<PreparedChange> prepared, int fromIndex) {
        for (int i = fromIndex; i < prepared.size(); i++) {
            store.insertChange(newChangeRow(store, version, attempt, applyAttempt, runKind, i,
                    prepared.get(i), LedgerStates.SKIPPED));
        }
    }

    private NopDbMigrationChange newChangeRow(MigrationLedgerStore store, String version, int attempt,
                                              int applyAttempt, LedgerRunKind runKind, int changeOrder,
                                              PreparedChange pc, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(pc.getChangeId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(changeOrder);
        row.setChangeType(pc.getChange().getType());
        row.setState(state);
        row.setChecksum(pc.getChecksum());
        row.setChecksumVersion(pc.getChecksumVersion());
        row.setInstalledOn(now());
        return row;
    }

    /**
     * Labels filter: when the context declares labels, a migration declaring
     * labels must share at least one of them. Migrations without labels always
     * run.
     */
    private boolean matchesLabels(MigrationContext context, DbMigrationModel migration) {
        List<String> contextLabels = context.getLabels();
        if (contextLabels == null || contextLabels.isEmpty() || StringHelper.isBlank(migration.getLabels())) {
            return true;
        }
        return ContextExpression.parse(migration.getLabels()).matches(new HashSet<>(contextLabels));
    }

    /**
     * Preconditions declared on the migration must all pass before the
     * changeset executes. The list is traversed as plain objects because the
     * concrete precondition classes only extend DbPreconditionModel after the
     * _gen models are regenerated from the current migration.xdef.
     */
    protected void checkPreconditions(DbMigrationModel migration, MigrationContext context) {
        List<?> preconditions = migration.getPreconditions();
        if (preconditions == null || preconditions.isEmpty()) {
            return;
        }
        for (Object precondition : preconditions) {
            IPreconditionChecker checker = preconditionCheckers.get(precondition.getClass());
            if (checker == null) {
                continue;
            }
            boolean passed = checker.check((AbstractComponentModel) precondition, context);
            if (!passed) {
                throw new NopException(ERR_DB_MIGRATION_PRECONDITION_FAILED)
                    .param(ARG_PRECONDITION_TYPE, checker.getPreconditionType())
                    .param(ARG_VERSION, migration.getVersion());
            }
        }
    }

    protected void executeChange(DbChangeModel change, MigrationContext context) {
        String changeType = change.getType();
        if (changeType == null || changeType.isEmpty()) {
            return;
        }

        IChangeExecutor executor = changeExecutors.get(changeType);
        if (executor == null) {
            throw new NopException(ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE)
                .param(ARG_CHANGE_TYPE, changeType);
        }

        IDialect dialect = context.getDialect();
        executor.execute(change, context, dialect);
    }

    protected String calculateChecksum(DbMigrationModel migration) {
        return calculateChecksum(MigrationChecksumAlgorithms.currentVersion(), migration);
    }

    /**
     * Semantic checksum through the algorithm registry (D8). The version is
     * explicit: validation recomputes with the version stored in the ledger, so
     * an algorithm upgrade never silently changes the meaning of old rows.
     * Unregistered versions fail with a typed error; there is no latest-algorithm
     * fallback.
     */
    protected String calculateChecksum(String checksumVersion, DbMigrationModel migration) {
        return MigrationChecksumAlgorithms.checksum(checksumVersion, migration);
    }

    /**
     * Rollback of one applied migration (design 01 §5.3, design 04 §6.3, D10).
     *
     * <p>A rollback is its own run: it allocates a new attempt with
     * {@code attempt_kind=ROLLBACK}, keeps the compensated forward
     * {@code apply_attempt}, writes one change row per inverse operation and marks
     * the corresponding forward change rows {@code COMPENSATED}. The forward rows
     * are never overwritten or deleted.</p>
     *
     * <p>Pairing is by stable reverse position: the k-th inverse operation always
     * corresponds to forward row {@code n-1-k} (n = forward rows of the rolled-back
     * attempt, ordered by changeset position). Skips never re-pair the list.</p>
     */
    public MigrationResult rollback(DbMigrationModel migration, MigrationContext context) {
        return withCommandLock(context, () -> doRollback(migration, context));
    }

    private MigrationResult doRollback(DbMigrationModel migration, MigrationContext context) {
        long startTime = CoreMetrics.currentTimeMillis();

        MigrationHistoryManager historyManager = newHistoryManager(context);

        MigrationResult result = new MigrationResult();

        if (migration.getRollback() == null || migration.getRollback().getChanges() == null) {
            throw rollbackImpossible(migration.getVersion(),
                    "no explicit rollback changeset is defined and no inverse registry is available");
        }

        if (Boolean.TRUE.equals(migration.getRollback().isImpossible())) {
            throw rollbackImpossible(migration.getVersion(),
                    "the migration marks its rollback as impossible");
        }

        // rollback writes the ledger too, so it must pass the same bootstrap /
        // upgrade rejection as migrate (a v1 ledger is never touched implicitly)
        historyManager.ensureHistoryTableExists(context.getDialect());

        MigrationLedgerStore store = historyManager.getLedgerStore();
        String version = migration.getVersion();

        NopDbMigrationHistory historyRow = store.loadHistory(version);
        if (historyRow == null) {
            throw new NopException(ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT)
                    .param(ARG_VERSION, version);
        }

        // only an applied row can be rolled back; DIRTY / ROLLED_BACK / RUNNING are
        // typed rejections (the state machine classifies the edge), never a silent no-op
        LedgerStateMachine.requireHistoryTransition(version, historyRow.getState(),
                LedgerStates.ROLLING_BACK, false);

        int expectedAttempt = requireAttempt(historyRow);
        // a rollback never replaces the forward attempt it compensates
        int forwardAttempt = historyRow.getApplyAttempt() != null
                ? historyRow.getApplyAttempt() : expectedAttempt;

        // Reverse a copy: the parsed model may be cached and reused, so a
        // second rollback of the same model must observe the original order
        List<PreparedChange> inverse = prepareChanges(version,
                reverse(migration.getRollback().getChanges()));

        // the forward rows of exactly the rolled-back attempt; earlier attempts of
        // a repeatable migration are audit only and never compensated
        List<NopDbMigrationChange> forwardRows = new ArrayList<>(store.loadChanges(version, forwardAttempt));
        forwardRows.removeIf(row -> !LedgerRunKind.APPLY.name().equals(row.getRunKind()));
        forwardRows.sort(Comparator.comparingInt(
                row -> row.getChangeOrder() == null ? 0 : row.getChangeOrder()));

        // the pairing list is fixed by the forward attempt, never by the current row
        // state, so a re-entrant rollback pairs the same inverse with the same row
        if (forwardRows.size() != inverse.size()) {
            LOG.warn("nop.db-migration.rollback-pairing-count-mismatch: version={}, forwardAttempt={}, "
                            + "forwardRows={}, inverseChanges={}; unpaired forward rows stay uncompensated "
                            + "and unpaired inverse changes run without marking a forward row",
                    version, forwardAttempt, forwardRows.size(), inverse.size());
        }

        // An imported v1 row (D12) has no forward change rows: its rollback creates
        // its own ROLLBACK run + inverse change rows and never fabricates forward
        // rows or compensated_by_attempt values. The same code path handles it
        // because forwardRows is empty.

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("installedBy", context.getInstalledBy());
        metadata.put("installedOn", now());
        metadata.put("errorCode", null);
        metadata.put("errorMessage", null);

        MigrationLockSession.checkBoundary();
        int rollbackAttempt = store.beginRollback(version, expectedAttempt, metadata);

        int failedIndex = -1;
        Exception failure = null;

        for (int k = 0; k < inverse.size(); k++) {
            // D6: boundary before the inverse change's intent row and its DDL
            MigrationLockSession.checkBoundary();
            PreparedChange pc = inverse.get(k);
            // stable reverse position: never re-pair because of a skip
            NopDbMigrationChange forward = k < forwardRows.size()
                    ? forwardRows.get(forwardRows.size() - 1 - k) : null;

            // the inverse operation itself already succeeded in an earlier rollback
            // attempt: skip it (the forward row is handled by its own state)
            if (store.existsChange(version, forwardAttempt, pc.getChangeId(), LedgerRunKind.ROLLBACK.name(),
                    LedgerStates.SUCCEEDED)) {
                continue;
            }
            // already compensated by a previous rollback attempt: never execute twice
            if (forward != null && LedgerStates.COMPENSATED.equals(forward.getState())) {
                continue;
            }

            NopDbMigrationChange changeRow = newChangeRow(store, version, rollbackAttempt, forwardAttempt,
                    LedgerRunKind.ROLLBACK, k, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            long changeStart = CoreMetrics.currentTimeMillis();
            try {
                executeChange(pc.getChange(), context);
            } catch (Exception e) {
                if (MigrationLockSession.isLockLost(e)) {
                    // blocking: no result row, no compensation marking, no failFast skip
                    throw NopException.adapt(e);
                }
                store.finishChange(changeRow, LedgerStates.FAILED,
                        CoreMetrics.currentTimeMillis() - changeStart, errorCode(e), errorMessage(e));
                if (forward != null) {
                    // a failed compensation never writes compensated_by_attempt
                    store.markCompensationFailed(forward);
                }
                failure = e;
                failedIndex = k;
                break;
            }
            // D6: a lease lost during the inverse change is detected before its result is recorded
            MigrationLockSession.checkBoundary();
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
            if (forward != null) {
                store.markCompensated(forward, rollbackAttempt);
            }
        }

        long executionTime = CoreMetrics.currentTimeMillis() - startTime;

        if (failure != null) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            insertSkipped(store, version, rollbackAttempt, forwardAttempt, LedgerRunKind.ROLLBACK,
                    inverse, failedIndex + 1);
            store.finishRollback(version, rollbackAttempt, LedgerStates.DIRTY, executionTime,
                    errorCode(failure), errorMessage(failure));
            result.addRecord(rollbackRecord(migration, rollbackAttempt, forwardAttempt,
                    LedgerStates.DIRTY, executionTime, failure, context.getInstalledBy()));

            if (context.isFailFast()) {
                throw NopException.adapt(failure);
            }
            return result;
        }

        // D6: the commit point is a boundary too; a lost lease never writes ROLLED_BACK
        MigrationLockSession.checkBoundary();
        store.finishRollback(version, rollbackAttempt, LedgerStates.ROLLED_BACK, executionTime, null, null);
        result.addRecord(rollbackRecord(migration, rollbackAttempt, forwardAttempt,
                LedgerStates.ROLLED_BACK, executionTime, null, context.getInstalledBy()));
        // ROLLED_BACK is not an "applied" state, but the rollback run itself succeeded
        result.setSuccess(true);
        return result;
    }

    private static List<DbChangeModel> reverse(List<DbChangeModel> changes) {
        List<DbChangeModel> reversed = new ArrayList<>(changes);
        Collections.reverse(reversed);
        return reversed;
    }

    private static NopException rollbackImpossible(String version, String detail) {
        return new NopException(ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE)
                .param(ARG_VERSION, version)
                .param(ARG_DETAIL, detail);
    }

    private MigrationRecord rollbackRecord(DbMigrationModel migration, int attempt, int forwardAttempt,
                                           String state, long executionTime, Exception failure,
                                           String installedBy) {
        MigrationRecord record = new MigrationRecord();
        record.setVersion(migration.getVersion());
        record.setDescription((failure == null ? "Rollback: " : "Rollback failed: ") + migration.getDescription());
        record.setType("ROLLBACK");
        record.setState(state);
        record.setAttempt(attempt);
        record.setAttemptKind(LedgerRunKind.ROLLBACK.name());
        record.setApplyAttempt(forwardAttempt);
        record.setExecutionTime(executionTime);
        record.setInstalledBy(installedBy);
        if (failure != null) {
            record.setErrorCode(errorCode(failure));
            record.setErrorMessage(errorMessage(failure));
        }
        return record;
    }

    // ------------------------------------------------------------------
    // ledger helpers
    // ------------------------------------------------------------------

    /**
     * Test seam and wiring point of the shared renewal set: the history manager's inner guards
     * register their leases in the same {@link MigrationLeaseRegistry} as the command lock, so
     * the renewal thread renews the outer lock and every inner guard together (D6).
     */
    protected MigrationHistoryManager newHistoryManager(MigrationContext context) {
        MigrationHistoryManager historyManager =
                new MigrationHistoryManager(context.getJdbcTemplate(), context.getQuerySpace());
        MigrationLeaseRegistry registry = MigrationLockSession.currentRegistry();
        if (registry != null) {
            historyManager.setLeaseRegistry(registry);
        }
        return historyManager;
    }

    private NopDbMigrationHistory newPendingRow(MigrationLedgerStore store, DbMigrationModel migration,
                                                MigrationContext context) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(migration.getVersion());
        row.setState(LedgerStates.PENDING);
        // the attempt sequence starts at 0: the first allocation moves it to 1
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription(migration.getDescription());
        row.setType(MigrationVersionComparator.isRepeatable(migration.getVersion()) ? "REPEATABLE" : "VERSIONED");
        row.setScriptLocation(migration.getLocation() == null ? null : migration.getLocation().getPath());
        String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
        row.setChecksum(calculateChecksum(checksumVersion, migration));
        row.setChecksumVersion(checksumVersion);
        row.setInstalledBy(context.getInstalledBy());
        row.setInstalledOn(now());
        row.setCreateTime(now());
        row.setUpdateTime(now());
        return row;
    }

    private static int requireAttempt(NopDbMigrationHistory row) {
        if (row.getAttempt() == null) {
            throw new NopException(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION)
                    .param(ARG_VERSION, row.getVersion())
                    .param(ARG_EXPECTED_STATE, row.getState())
                    .param(ARG_EXPECTED_ATTEMPT, null)
                    .param(ARG_ACTUAL_STATE, row.getState())
                    .param(ARG_ACTUAL_ATTEMPT, null);
        }
        return row.getAttempt();
    }

    private MigrationRecord newRecord(DbMigrationModel migration, int attempt, String state,
                                      long executionTime, Exception failure) {
        MigrationRecord record = new MigrationRecord();
        record.setVersion(migration.getVersion());
        record.setDescription(migration.getDescription());
        record.setType(MigrationVersionComparator.isRepeatable(migration.getVersion()) ? "REPEATABLE" : "VERSIONED");
        record.setState(state);
        record.setAttempt(attempt);
        record.setAttemptKind(LedgerRunKind.APPLY.name());
        record.setApplyAttempt(attempt);
        record.setExecutionTime(executionTime);
        String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
        record.setChecksum(calculateChecksum(checksumVersion, migration));
        record.setChecksumVersion(checksumVersion);
        record.setScriptLocation(migration.getLocation() == null ? null : migration.getLocation().getPath());
        if (failure != null) {
            record.setErrorCode(errorCode(failure));
            record.setErrorMessage(errorMessage(failure));
        }
        return record;
    }

    private static NopException concurrentModification(String version, String expectedState,
                                                       int expectedAttempt, String actualState,
                                                       Integer actualAttempt) {
        return new NopException(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION)
                .param(ARG_VERSION, version)
                .param(ARG_EXPECTED_STATE, expectedState)
                .param(ARG_EXPECTED_ATTEMPT, expectedAttempt)
                .param(ARG_ACTUAL_STATE, actualState)
                .param(ARG_ACTUAL_ATTEMPT, actualAttempt);
    }

    private static Timestamp now() {
        return new Timestamp(CoreMetrics.currentTimeMillis());
    }

    /**
     * One change prepared before an attempt starts: identity and checksum are
     * fixed, so a model-level error can not leave a half-started attempt.
     */
    private static final class PreparedChange {
        private final DbChangeModel change;
        private final String changeId;
        private final String checksum;
        private final String checksumVersion;

        PreparedChange(DbChangeModel change, String changeId, String checksum, String checksumVersion) {
            this.change = change;
            this.changeId = changeId;
            this.checksum = checksum;
            this.checksumVersion = checksumVersion;
        }

        DbChangeModel getChange() {
            return change;
        }

        String getChangeId() {
            return changeId;
        }

        String getChecksum() {
            return checksum;
        }

        String getChecksumVersion() {
            return checksumVersion;
        }
    }

    /**
     * Some exceptions (e.g. NPE) carry a null message. The history record uses
     * a non-null error message to distinguish failed records from successful
     * ones, so fall back to the exception's toString() form.
     */
    static String errorMessage(Exception e) {
        return StringHelper.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
    }

    static String errorCode(Exception e) {
        if (e instanceof NopException) {
            return ((NopException) e).getErrorCode();
        }
        return e.getClass().getName();
    }
}
