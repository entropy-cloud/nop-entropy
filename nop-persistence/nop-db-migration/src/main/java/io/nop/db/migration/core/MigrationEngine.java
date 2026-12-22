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
import io.nop.dao.DaoErrors;
import io.nop.dao.api.QuerySpaceEnv;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.datasource.ReadWriteHint;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.executor.IChangeExecutor;
import io.nop.db.migration.executor.MigrationStatementExecutor;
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
import io.nop.db.migration.render.AddColumnHandler;
import io.nop.db.migration.render.AlterColumnHandler;
import io.nop.db.migration.render.CreateIndexHandler;
import io.nop.db.migration.render.CreateTableHandler;
import io.nop.db.migration.render.CreateViewHandler;
import io.nop.db.migration.render.CustomChangeHandler;
import io.nop.db.migration.render.DbTypeFilterHandler;
import io.nop.db.migration.render.DeleteDataHandler;
import io.nop.db.migration.render.DropColumnHandler;
import io.nop.db.migration.render.DropIndexHandler;
import io.nop.db.migration.render.DropTableHandler;
import io.nop.db.migration.render.DropViewHandler;
import io.nop.db.migration.render.EqlHandler;
import io.nop.db.migration.render.InsertDataHandler;
import io.nop.db.migration.render.MigrationRenderer;
import io.nop.db.migration.render.RenameColumnHandler;
import io.nop.db.migration.render.RenameTableHandler;
import io.nop.db.migration.render.SqlChangeHandler;
import io.nop.db.migration.render.ProbeHandler;
import io.nop.db.migration.render.UpdateDataHandler;
import io.nop.db.migration.entity.NopDbMigrationChange;
import io.nop.db.migration.entity.NopDbMigrationHistory;
import io.nop.db.migration.ledger.LedgerRunKind;
import io.nop.db.migration.ledger.LedgerStateMachine;
import io.nop.db.migration.ledger.LedgerStates;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_CHECKSUM;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COLUMN_EXISTS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DUPLICATE_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_GUARD_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TABLE_EXISTS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.RESUME;
import static io.nop.db.migration.core.RepairOption.Stage.LEDGER;

public class MigrationEngine {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationEngine.class);

    private final MigrationFileScanner scanner = new MigrationFileScanner();
    private final MigrationHandlerRegistry handlerRegistry = new MigrationHandlerRegistry();
    private final MigrationStatementExecutor statementExecutor = new MigrationStatementExecutor();
    private final Map<Class<?>, IPreconditionChecker> preconditionCheckers = new ConcurrentHashMap<>();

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
        registerDefaultHandlers();
        registerDefaultPreconditionCheckers();
    }

    /**
     * Registers the single handler table: all 18 change types as native
     * handlers (D1/F11). There is no transitional handler in the default
     * registry; the ratchet test pins the set to empty.
     */
    protected void registerDefaultHandlers() {
        handlerRegistry.register(new CreateTableHandler());
        handlerRegistry.register(new DropTableHandler());
        handlerRegistry.register(new RenameTableHandler());
        handlerRegistry.register(new RenameColumnHandler());
        handlerRegistry.register(new AddColumnHandler());
        handlerRegistry.register(new DropColumnHandler());
        handlerRegistry.register(new AlterColumnHandler());
        handlerRegistry.register(new CreateIndexHandler());
        handlerRegistry.register(new DropIndexHandler());
        handlerRegistry.register(new CreateViewHandler());
        handlerRegistry.register(new DropViewHandler());
        handlerRegistry.register(new SqlChangeHandler());
        handlerRegistry.register(new InsertDataHandler());
        handlerRegistry.register(new UpdateDataHandler());
        handlerRegistry.register(new DeleteDataHandler());
        handlerRegistry.register(new CustomChangeHandler());
        handlerRegistry.register(new EqlHandler());
        handlerRegistry.register(new DbTypeFilterHandler());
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
     * Registers a handler in the single dispatch table. Registration is a
     * configuration-time contract (never concurrent with a command); a duplicate
     * type is a typed failure.
     */
    public void registerHandler(IMigrationChangeHandler handler) {
        handlerRegistry.register(handler);
    }

    /**
     * Explicit replacement entry for tests and deliberate reconfiguration.
     */
    public void overrideHandler(IMigrationChangeHandler handler) {
        handlerRegistry.override(handler);
    }

    /**
     * Legacy test probe registration: wraps the executor as an execution-only
     * probe of the single registry (D7). It is not a second dispatch path.
     *
     * <p>Configuration-time contract: never concurrent with a command.</p>
     */
    public void registerExecutor(String changeType, IChangeExecutor executor) {
        handlerRegistry.override(new ProbeHandler(changeType, executor));
    }

    MigrationHandlerRegistry getHandlerRegistry() {
        return handlerRegistry;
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
     * Command envelope (D10, D9): the lock is acquired before any bootstrap/marker gate,
     * scanning, execution or ledger write and released after the last unit; the whole segment
     * runs with the primary read/write hint and under the effective querySpace.
     *
     * <p>The lock acquisition and release are each an independent
     * {@code runWithoutTransaction} scope (D9): the lock SQL never joins the caller's
     * transaction, while the command body between the scopes decides per unit whether it opens
     * a {@code REQUIRES_NEW} unit transaction or a suspended scope.</p>
     */
    protected <T> T withCommandLock(MigrationContext context,
                                    Function<MigrationTransactionCoordinator, T> task) {
        MigrationTransactionCoordinator coordinator = MigrationTransactionCoordinator.create(context);
        String querySpace = coordinator.getEffectiveQuerySpace();
        return ReadWriteHint.runWithPrimary(() -> QuerySpaceEnv.runWithQuerySpace(querySpace, () -> {
            // resolve the dialect inside the effective querySpace and before any lock SQL:
            // a dialect mismatch must be a typed rejection with zero database effect (M9)
            coordinator.getDialect();
            IMigrationLock lock = newCommandLock(context);
            LOG.info("nop.db.migration.command-lock: querySpace={}, provider={}, resource={}",
                    querySpace, lock.getProvider().configName(), IMigrationLock.resourceId(querySpace));
            return withCommandLockScopes(coordinator, lock, querySpace, () -> task.apply(coordinator));
        }));
    }

    /**
     * Acquire in its own suspended scope, run the command, release in its own suspended scope
     * (D9). The lease renewer runs between the scopes; it never participates in a transaction.
     */
    private <T> T withCommandLockScopes(MigrationTransactionCoordinator coordinator, IMigrationLock lock,
                                        String querySpace, Supplier<T> task) {
        IMigrationLockHandle handle = coordinator.runSuspended(() -> lock.acquire(querySpace));
        MigrationLeaseRegistry registry = lock.getLeaseRegistry();
        MigrationLeaseRenewer renewer = new MigrationLeaseRenewer(registry,
                lock.getRenewalPeriodMillis(), lock.getRenewalJoinTimeoutMillis());
        MigrationLockSession session = MigrationLockSession.open(handle, registry, renewer);
        boolean renewerStopped = false;
        try {
            renewer.start();
            T result = task.get();
            // last boundary: a lease lost during the command must not be reported as success
            renewer.checkHeld();
            renewerStopped = renewer.stop();
            // the release scope runs under the effective querySpace even when a rogue
            // executor remapped it: the lock must always be given back
            QuerySpaceEnv.runWithQuerySpace(querySpace, () -> coordinator.runSuspended(() -> {
                handle.release();
                return null;
            }));
            return result;
        } catch (RuntimeException | Error e) {
            if (!renewerStopped) {
                renewer.stop();
            }
            try {
                QuerySpaceEnv.runWithQuerySpace(querySpace, () -> coordinator.runSuspended(() -> {
                    handle.release();
                    return null;
                }));
            } catch (RuntimeException | Error releaseError) {
                e.addSuppressed(releaseError);
            }
            MigrationLeaseRenewer.LostLease lost = renewer.getLost();
            if (lost != null && !MigrationLockSession.isLockLost(e)) {
                e.addSuppressed(lost.toError());
            }
            throw e;
        } finally {
            MigrationLockSession.close(session);
        }
    }

    public MigrationResult migrate(MigrationContext context) {
        return withCommandLock(context, coordinator -> {
            IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
            return doMigrate(context, coordinator, renderer);
        });
    }

    private MigrationResult doMigrate(MigrationContext context, MigrationTransactionCoordinator coordinator,
                                      IMigrationRenderer renderer) {
        MigrationHistoryManager historyManager = newHistoryManager(context);

        // bootstrap is a database effect outside every unit: its own suspended scope (D9)
        coordinator.runSuspended(() -> {
            historyManager.ensureHistoryTableExists(coordinator.getDialect());
            return null;
        });

        // D1 step 4: the residual scan runs under the command lock, after the
        // bootstrap/upgrade gate and before any migration is planned, attempted or
        // executed. It is read-only: it never creates the ledger and never writes DIRTY.
        MigrationLedgerStore store = historyManager.getLedgerStore();
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store);
        MigrationRecoveryScan recoveryScan = coordinator.runSuspended(recoveryGate::scan);

        List<DbMigrationModel> migrations = null;
        RuntimeException modelScanFailure = null;
        try {
            migrations = resolveMigrations(context);
        } catch (RuntimeException e) {
            if (!recoveryScan.hasResidues()) {
                throw e;
            }
            // a read-only model scan failure never weakens the blocking conclusion (F2)
            modelScanFailure = e;
        }

        MigrationResult result = new MigrationResult();
        if (recoveryScan.hasResidues()) {
            if (modelScanFailure != null) {
                recoveryScan.recordEnrichmentFailure(modelScanFailure);
                throw recoveryGate.blockingError(recoveryScan);
            }
            if (recoveryScan.getLedgerScan().hasDirty()) {
                // D1 step 5: an existing DIRTY row blocks globally. Zero-write read-only
                // enrichment, then the typed blocking error: no attempt is allocated, no
                // change row is written and no migration executes.
                List<DbMigrationModel> resolved = migrations;
                coordinator.runSuspended(() -> {
                    recoveryGate.enrich(recoveryScan, resolved, context);
                    return null;
                });
                throw recoveryGate.blockingError(recoveryScan);
            }
            // D1 steps 6-8: classify every RUNNING / ROLLING_BACK residue and execute the
            // action of the decision table under the same lock. An unsafe decision marks the
            // row DIRTY and stops the command; R14a finalizes the rollback and ends it.
            List<DbMigrationModel> resolved = migrations;
            boolean ended = coordinator.runSuspended(() -> recoverResidues(recoveryScan, resolved,
                    context, coordinator, recoveryGate, store, renderer, result));
            if (ended) {
                return result;
            }
        }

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
            migrateOne(migration, context, coordinator, historyManager, result, renderer);
        }

        return result;
    }

    private List<DbMigrationModel> resolveMigrations(MigrationContext context) {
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
        return migrations;
    }

    // ------------------------------------------------------------------
    // recovery execution (plan Phase 3; D1/D2/D5, F1/F3/F8/F9/F10/F19)
    // ------------------------------------------------------------------

    /**
     * Whether the recovery of one residual row lets the command continue or ends it.
     * {@code R14a} is the only ending action: it finishes a provably complete rollback as
     * {@code ROLLED_BACK} and the command stops (F19).
     */
    private enum RecoveryOutcome {
        CONTINUE,
        END_COMMAND
    }

    /**
     * The recovery execution of one command (D1 steps 6-8, F1/F8/F10). The residual rows are
     * processed in migration-version order; each one is classified by the pure decision table
     * and its action is executed in place:
     *
     * <ul>
     *   <li>{@code R2}/{@code R13}: the <b>resume unit</b> continues the existing attempt (same
     *       attempt number, no new attempt, no history back to {@code PENDING}, no deletion)
     *       and finishes it with {@code finishApply};</li>
     *   <li>{@code R3}: the single {@code RUNNING} change is marked {@code ALREADY_SATISFIED}
     *       without executing a statement, then the residue is classified again;</li>
     *   <li>{@code R12}: the attempt is finalized as {@code SUCCEEDED};</li>
     *   <li>{@code R14a}: the rollback is finalized as {@code ROLLED_BACK} and the command
     *       ends;</li>
     *   <li>every unsafe row: the history row is conditionally marked {@code DIRTY}
     *       immediately (never later) and the typed blocking error is thrown, so no further
     *       residue and no migration is processed.</li>
     * </ul>
     *
     * @return {@code true} when the command must end (R14a), {@code false} when the normal
     * migration loop may continue
     */
    private boolean recoverResidues(MigrationRecoveryScan scan, List<DbMigrationModel> migrations,
                                    MigrationContext context, MigrationTransactionCoordinator coordinator,
                                    MigrationRecoveryGate recoveryGate, MigrationLedgerStore store,
                                    IMigrationRenderer renderer, MigrationResult result) {
        Map<String, DbMigrationModel> byVersion = new LinkedHashMap<>();
        for (DbMigrationModel migration : migrations) {
            byVersion.put(migration.getVersion(), migration);
        }
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            MigrationLockSession.checkBoundary();
            DbMigrationModel migration = byVersion.get(residue.getVersion());
            if (resolveResidue(residue, migration, context, coordinator, recoveryGate, store,
                    renderer, result) == RecoveryOutcome.END_COMMAND) {
                return true;
            }
        }
        return false;
    }

    /**
     * Classifies one residue and executes exactly one action. A ledger-only action
     * ({@code ALREADY_SATISFIED}) changes the in-memory row and loops, so the next decision is
     * made on the updated evidence; an execution or finalization action ends the processing of
     * this residue. There is no retry loop: a failed resume ends the command.
     */
    private RecoveryOutcome resolveResidue(MigrationLedgerResidue residue, DbMigrationModel migration,
                                           MigrationContext context,
                                           MigrationTransactionCoordinator coordinator,
                                           MigrationRecoveryGate recoveryGate, MigrationLedgerStore store,
                                           IMigrationRenderer renderer, MigrationResult result) {
        long start = CoreMetrics.currentTimeMillis();
        while (true) {
            MigrationLockSession.checkBoundary();
            MigrationRecoveryDecision decision = classifyResidue(residue, migration, context, coordinator);
            LOG.info("nop.db-migration.recovery-decision: version={}, attempt={}, state={}, rule={}, "
                            + "verdict={}, action={}", residue.getVersion(), residue.getAttempt(),
                    residue.getState(), decision.getRule(), decision.getVerdict(), decision.getAction());
            switch (decision.getAction()) {
                case MARK_ALREADY_SATISFIED:
                    markAlreadySatisfied(residue, store);
                    break;
                case START_RESUME_UNIT:
                    runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                            renderer, 0, result);
                    return RecoveryOutcome.CONTINUE;
                case CONTINUE_NEXT_CHANGE:
                    runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                            renderer, residue.getAttemptChanges().size(), result);
                    return RecoveryOutcome.CONTINUE;
                case FINALIZE_APPLY_SUCCEEDED:
                    finalizeApplySucceeded(residue, migration, store, result, elapsed(start));
                    return RecoveryOutcome.CONTINUE;
                case FINALIZE_ROLLBACK_ROLLED_BACK:
                    finalizeRollbackRolledBack(residue, migration, store, result, context, elapsed(start));
                    return RecoveryOutcome.END_COMMAND;
                case MARK_APPLY_DIRTY:
                case MARK_ROLLBACK_DIRTY:
                    throw markDirty(residue, decision, recoveryGate, store, elapsed(start));
                case THROW_INCONSISTENT:
                    throw inconsistent(residue, decision, null);
                case BLOCK:
                    throw blockingError(residue, decision, recoveryGate.ledgerOptions(residue),
                            residue.getState());
                default:
                    throw new IllegalStateException(
                            "unclassified recovery action: " + decision.getAction());
            }
        }
    }

    /**
     * Classifies one residue with the pure decision table. The live guard is evaluated only for
     * the single {@code RUNNING} change of an {@code APPLY} attempt; database / permission / IO
     * errors propagate unchanged (D7), never as a {@code DIRTY} conclusion.
     */
    private MigrationRecoveryDecision classifyResidue(MigrationLedgerResidue residue,
                                                      DbMigrationModel migration,
                                                      MigrationContext context,
                                                      MigrationTransactionCoordinator coordinator) {
        return MigrationRecoveryClassifier.classify(residue, migration, handlerRegistry,
                (change, handler) -> evaluateRecoveryGuard(change, handler, context, residue.getVersion()),
                coordinator.isDdlTransactionSupported(),
                MigrationRecoveryGate.matchesCommandFilters(context, migration),
                recoveryChecksum(residue, migration));
    }

    private GuardOutcome evaluateRecoveryGuard(DbChangeModel change, IMigrationChangeHandler handler,
                                               MigrationContext context, String version) {
        if (context == null || context.getJdbcTemplate() == null) {
            return null;
        }
        return MigrationGuardEvaluator.evaluate(handler, change,
                new GuardEvaluationContext(context.getJdbcTemplate(), context.getQuerySpace(),
                        version, change.getId(), change.getType()));
    }

    /**
     * The migration checksum recomputed with the algorithm version stored in the history row
     * (P1), or {@code null} when it can not be computed. The classifier turns {@code null} into
     * a not-comparable {@code DIRTY}, never into an assumed match.
     */
    private static String recoveryChecksum(MigrationLedgerResidue residue, DbMigrationModel migration) {
        if (migration == null) {
            return null;
        }
        String checksumVersion = residue.getHistory().getChecksumVersion();
        if (!MigrationChecksumAlgorithms.isRegistered(checksumVersion)) {
            return null;
        }
        return MigrationChecksumAlgorithms.checksum(checksumVersion, migration);
    }

    /**
     * R3: records the exit already proved by the guard. It executes no business statement and
     * writes only the change row ({@code RUNNING -> ALREADY_SATISFIED}).
     */
    private void markAlreadySatisfied(MigrationLedgerResidue residue, MigrationLedgerStore store) {
        NopDbMigrationChange row = residue.getRunningChanges().get(0);
        MigrationLockSession.checkBoundary();
        store.finishChange(row, LedgerStates.ALREADY_SATISFIED, 0L, null, null);
        LOG.info("nop.db-migration.recovery-already-satisfied: version={}, attempt={}, changeId={}",
                residue.getVersion(), residue.getAttempt(), row.getChangeId());
    }

    /**
     * The <b>resume unit</b> (F1): it continues the existing attempt of a residual history row.
     * It never allocates an attempt ({@code beginApply} is not called), never resets the history
     * row to {@code PENDING} and never deletes a ledger row. It writes the missing intent/result
     * rows of the same attempt, executes the changes with the normal transaction rules (one
     * suspended scope, no unit transaction on a non-DDL-transaction dialect) and ends with
     * {@code finishApply}.
     *
     * <p>On a real execution failure the change row is {@code FAILED}, the remaining changes are
     * {@code SKIPPED} and the history row is {@code DIRTY} (F10); the history row is never written
     * {@code FAILED} by recovery. A typed duplicate-object failure whose guard now proves the
     * effect is recorded as {@code ALREADY_SATISFIED} instead (F9).</p>
     */
    private void runResumeUnit(MigrationLedgerResidue residue, DbMigrationModel migration,
                               MigrationContext context, MigrationTransactionCoordinator coordinator,
                               MigrationRecoveryGate recoveryGate, MigrationLedgerStore store,
                               IMigrationRenderer renderer, int fromIndex, MigrationResult result) {
        String version = migration.getVersion();
        int attempt = requireAttempt(residue.getHistory());
        long start = CoreMetrics.currentTimeMillis();

        List<PreparedChange> prepared;
        try {
            prepared = prepareChanges(version, migration.getChangeset());
        } catch (RuntimeException modelFailure) {
            if (MigrationLockSession.isLockLost(modelFailure)) {
                throw NopException.adapt(modelFailure);
            }
            MigrationLockSession.checkBoundary();
            store.finishApply(version, attempt, LedgerStates.DIRTY, elapsed(start),
                    errorCode(modelFailure), errorMessage(modelFailure));
            throw resumeUnitFailed(residue, null, modelFailure, recoveryGate);
        }

        try {
            checkPreconditions(migration, context);
        } catch (RuntimeException preconditionFailure) {
            if (MigrationLockSession.isLockLost(preconditionFailure)) {
                throw NopException.adapt(preconditionFailure);
            }
            MigrationLockSession.checkBoundary();
            store.finishApply(version, attempt, LedgerStates.DIRTY, elapsed(start),
                    errorCode(preconditionFailure), errorMessage(preconditionFailure));
            throw resumeUnitFailed(residue, null, preconditionFailure, recoveryGate);
        }

        int startIndex = Math.min(fromIndex, prepared.size());
        for (int i = startIndex; i < prepared.size(); i++) {
            MigrationLockSession.checkBoundary();
            PreparedChange pc = prepared.get(i);
            NopDbMigrationChange changeRow = newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            long changeStart = CoreMetrics.currentTimeMillis();
            try {
                GuardOutcome guard = evaluateGuard(pc.getChange(), context, version, i);
                if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
                    coordinator.assertQuerySpaceIdentity();
                    MigrationLockSession.checkBoundary();
                    store.finishChange(changeRow, LedgerStates.ALREADY_SATISFIED,
                            CoreMetrics.currentTimeMillis() - changeStart, null, null);
                    continue;
                }
                executeChange(pc.getChange(), context, renderer, version, i);
            } catch (Exception failure) {
                if (MigrationLockSession.isLockLost(failure)) {
                    throw NopException.adapt(failure);
                }
                long changeTime = CoreMetrics.currentTimeMillis() - changeStart;
                if (isDuplicateObjectError(failure)
                        && guardProvesSatisfied(pc.getChange(), context, version, i)) {
                    // F9: the object already exists and the guard proves the effect. Record the
                    // outcome instead of a failure; no new SPI is needed for the classification.
                    store.finishChange(changeRow, LedgerStates.ALREADY_SATISFIED, changeTime,
                            errorCode(failure), errorMessage(failure));
                    continue;
                }
                store.finishChange(changeRow, LedgerStates.FAILED, changeTime,
                        errorCode(failure), errorMessage(failure));
                insertSkipped(store, version, attempt, attempt, LedgerRunKind.APPLY, prepared, i + 1);
                MigrationLockSession.checkBoundary();
                store.finishApply(version, attempt, LedgerStates.DIRTY, elapsed(start),
                        errorCode(failure), errorMessage(failure));
                throw resumeUnitFailed(residue, pc, failure, recoveryGate);
            }
            coordinator.assertQuerySpaceIdentity();
            MigrationLockSession.checkBoundary();
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
        }

        MigrationLockSession.checkBoundary();
        long executionTime = elapsed(start);
        store.finishApply(version, attempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        result.addRecord(newRecord(migration, attempt, LedgerStates.SUCCEEDED, executionTime, null));
        LOG.info("nop.db-migration.recovery-resume-succeeded: version={}, attempt={}, from={}",
                version, attempt, startIndex);
    }

    /**
     * R12: the attempt is provably complete, only the history commit point is missing. The row is
     * conditionally moved {@code RUNNING -> SUCCEEDED} with the attempt as fencing predicate.
     */
    private void finalizeApplySucceeded(MigrationLedgerResidue residue, DbMigrationModel migration,
                                        MigrationLedgerStore store, MigrationResult result,
                                        long executionTime) {
        int attempt = requireAttempt(residue.getHistory());
        MigrationLockSession.checkBoundary();
        store.finishApply(residue.getVersion(), attempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        LOG.info("nop.db-migration.recovery-finalized-succeeded: version={}, attempt={}",
                residue.getVersion(), attempt);
        if (migration != null) {
            result.addRecord(newRecord(migration, attempt, LedgerStates.SUCCEEDED, executionTime, null));
        }
    }

    /**
     * R14a: the rollback is provably complete (every inverse row matches the reversed rollback
     * changeset and succeeded, every forward row is compensated). Recovery only verifies and
     * finalizes: it executes no inverse operation, writes no {@code compensated_by_attempt} and
     * ends the command afterwards (D13/F19).
     */
    private void finalizeRollbackRolledBack(MigrationLedgerResidue residue, DbMigrationModel migration,
                                            MigrationLedgerStore store, MigrationResult result,
                                            MigrationContext context, long executionTime) {
        int attempt = requireAttempt(residue.getHistory());
        int forwardAttempt = residue.getApplyAttempt() == null ? attempt : residue.getApplyAttempt();
        MigrationLockSession.checkBoundary();
        store.finishRollback(residue.getVersion(), attempt, LedgerStates.ROLLED_BACK,
                executionTime, null, null);
        LOG.info("nop.db-migration.recovery-finalized-rolled-back: version={}, attempt={}, "
                + "applyAttempt={}", residue.getVersion(), attempt, forwardAttempt);
        if (migration != null) {
            result.addRecord(rollbackRecord(migration, attempt, forwardAttempt,
                    LedgerStates.ROLLED_BACK, executionTime, null, context.getInstalledBy()));
        }
    }

    /**
     * Marks the residual history row {@code DIRTY} immediately (F8) and returns the typed
     * blocking error that must be thrown. The conditional update (state + attempt) is the
     * fencing predicate: zero rows is a loud concurrency conflict, never a retry.
     */
    private NopException markDirty(MigrationLedgerResidue residue, MigrationRecoveryDecision decision,
                                   MigrationRecoveryGate recoveryGate, MigrationLedgerStore store,
                                   long executionTime) {
        Integer attempt = residue.getHistory().getAttempt();
        String detail = "the recovery decision " + decision.getRule() + "/" + decision.getVerdict()
                + " blocks the command: " + decision.getDetail();
        MigrationLockSession.checkBoundary();
        if (attempt == null || attempt <= 0) {
            // R1: a known state with a missing/non-positive attempt is malformed, but it must
            // still become DIRTY. The state plus the observed attempt (or its absence) is the
            // fencing predicate of this conditional update.
            store.finishMalformedRun(residue.getVersion(), attempt, residue.getState(),
                    LedgerStates.DIRTY, executionTime,
                    ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), detail);
        } else if (residue.isRollbackResidue()) {
            store.finishRollback(residue.getVersion(), attempt, LedgerStates.DIRTY, executionTime,
                    ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), detail);
        } else {
            store.finishApply(residue.getVersion(), attempt, LedgerStates.DIRTY, executionTime,
                    ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), detail);
        }
        LOG.warn("nop.db-migration.recovery-dirty: version={}, attempt={}, previousState={}, rule={}, "
                        + "verdict={}, detail={}", residue.getVersion(), attempt, residue.getState(),
                decision.getRule(), decision.getVerdict(), decision.getDetail());

        RepairOptions options = recoveryGate.ledgerOptions(residue);
        options.put(new RepairOption(RESUME, UNAVAILABLE, LEDGER,
                "the recovery decision " + decision.getRule() + " is not a safe resume"));
        return blockingError(residue, decision, options, LedgerStates.DIRTY);
    }

    private NopException blockingError(MigrationLedgerResidue residue,
                                       MigrationRecoveryDecision decision, RepairOptions options,
                                       String state) {
        NopDbMigrationChange change = firstRelevantChange(residue);
        return new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY)
                .param(ARG_VERSION, residue.getVersion())
                .param(ARG_ATTEMPT, residue.getAttempt())
                .param(ARG_STATE, state)
                .param(ARG_CHANGE_ID, change == null ? "<none>" : change.getChangeId())
                .param(ARG_CHANGE_TYPE, change == null ? "<none>" : change.getChangeType())
                .param(ARG_DETAIL, "the recovery decision " + decision.getRule() + "/"
                        + decision.getVerdict() + " (residual state " + residue.getState() + "): "
                        + decision.getDetail())
                .param(ARG_REPAIR_OPTIONS, options == null ? "" : options.toParam());
    }

    private NopException inconsistent(MigrationLedgerResidue residue,
                                      MigrationRecoveryDecision decision, RepairOptions options) {
        NopDbMigrationChange change = firstRelevantChange(residue);
        NopException error = new NopException(ERR_DB_MIGRATION_LEDGER_INCONSISTENT)
                .param(ARG_VERSION, residue.getVersion())
                .param(ARG_ATTEMPT, residue.getAttempt())
                .param(ARG_CHANGE_ID, change == null ? null : change.getChangeId())
                .param(ARG_STATE, residue.getState())
                .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                .param(ARG_DETAIL, "the recovery decision " + decision.getRule() + "/"
                        + decision.getVerdict() + ": " + decision.getDetail());
        if (options != null) {
            error.param(ARG_REPAIR_OPTIONS, options.toParam());
        }
        return error;
    }

    /**
     * The failure of a resume unit: the history row is already {@code DIRTY}, so the error is the
     * typed blocking error with repair options (never a plain retryable exception).
     */
    private NopException resumeUnitFailed(MigrationLedgerResidue residue, PreparedChange failedChange,
                                          Throwable failure, MigrationRecoveryGate recoveryGate) {
        RepairOptions options = recoveryGate.ledgerOptions(residue);
        options.put(new RepairOption(RESUME, UNAVAILABLE, LEDGER,
                "the resume unit failed at "
                        + (failedChange == null ? "the unit start" : "change " + failedChange.getChangeId())
                        + "; retry and compensation belong to the repair entry point"));
        return new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY, failure)
                .param(ARG_VERSION, residue.getVersion())
                .param(ARG_ATTEMPT, residue.getAttempt())
                .param(ARG_STATE, LedgerStates.DIRTY)
                .param(ARG_CHANGE_ID, failedChange == null ? "<none>" : failedChange.getChangeId())
                .param(ARG_CHANGE_TYPE, failedChange == null ? "<none>" : failedChange.getChange().getType())
                .param(ARG_DETAIL, "the resume unit failed and the history row was marked DIRTY: "
                        + errorMessage(failure))
                .param(ARG_REPAIR_OPTIONS, options.toParam());
    }

    private static NopDbMigrationChange firstRelevantChange(MigrationLedgerResidue residue) {
        if (!residue.getRunningChanges().isEmpty()) {
            return residue.getRunningChanges().get(0);
        }
        NopDbMigrationChange nonSuccess = residue.getFirstNonSuccessChange();
        if (nonSuccess != null) {
            return nonSuccess;
        }
        return residue.getAttemptChanges().isEmpty() ? null : residue.getAttemptChanges().get(0);
    }

    private static long elapsed(long start) {
        return CoreMetrics.currentTimeMillis() - start;
    }

    /**
     * The guard re-evaluation after a failed change: {@code SATISFIED} only when the guard is
     * decisive. A guard error during failure classification never masks the original failure.
     */
    private boolean guardProvesSatisfied(DbChangeModel change, MigrationContext context,
                                         String version, int changeOrder) {
        try {
            GuardOutcome outcome = evaluateGuard(change, context, version, changeOrder);
            return outcome != null && outcome.getResult() == GuardResult.SATISFIED;
        } catch (RuntimeException guardFailure) {
            return false;
        }
    }

    /**
     * Whether the failure is a typed "object already exists" error. The classification uses
     * error codes and the SQLState carried by the translated JDBC error; it never matches the
     * error text (F9). An unclassified error is an ordinary failure.
     */
    private static boolean isDuplicateObjectError(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException) {
                NopException nop = (NopException) current;
                String errorCode = nop.getErrorCode();
                if (DaoErrors.ERR_SQL_DUPLICATE_KEY.getErrorCode().equals(errorCode)
                        || ERR_DB_MIGRATION_TABLE_EXISTS.getErrorCode().equals(errorCode)
                        || ERR_DB_MIGRATION_COLUMN_EXISTS.getErrorCode().equals(errorCode)) {
                    return true;
                }
                Object sqlState = nop.getParam(DaoErrors.ARG_SQL_STATE);
                if (sqlState != null && isDuplicateObjectSqlState(String.valueOf(sqlState))) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * SQLState mapping of "the object already exists" (a state mapping, not a message match):
     * H2 {@code 42S01}/{@code 42S11}/{@code 42S21} (and the vendor-style
     * {@code 42101}/{@code 42111}/{@code 42121}), DB2/Oracle {@code 42710}/{@code 42701},
     * PostgreSQL {@code 42P07}/{@code 42P06}, unique violation {@code 23505}.
     */
    private static boolean isDuplicateObjectSqlState(String sqlState) {
        switch (sqlState) {
            case "42S01":
            case "42S11":
            case "42S21":
            case "42101":
            case "42111":
            case "42121":
            case "42710":
            case "42701":
            case "42P07":
            case "42P06":
            case "23505":
                return true;
            default:
                return false;
        }
    }

    /**
     * State-machine driven migrate of one migration (D10, D4).
     *
     * <p>The first attempt of a version is created with insert-if-absent; a lost
     * race exits typed without executing anything. The attempt number is
     * allocated by a single conditional update, so exactly one caller can turn
     * PENDING (or a repeatable SUCCEEDED) into RUNNING.</p>
     *
     * <p>The ledger read/validation/plan and the seed row run in their own
     * suspended scope; the unit (from {@code beginApply} to the terminal
     * {@code finishApply}) runs separately (D4/D9).</p>
     */
    private void migrateOne(DbMigrationModel migration, MigrationContext context,
                            MigrationTransactionCoordinator coordinator,
                            MigrationHistoryManager historyManager, MigrationResult result,
                            IMigrationRenderer renderer) {
        // D6: change boundary - a lost command lease aborts before any ledger write
        MigrationLockSession.checkBoundary();
        MigrationLedgerStore store = historyManager.getLedgerStore();
        boolean repeatable = MigrationVersionComparator.isRepeatable(migration.getVersion());

        UnitPreparation preparation = coordinator.runSuspended(
                () -> prepareUnit(migration, context, store, repeatable));
        if (preparation == null) {
            // applied version under runOn=ALWAYS still returns early: the runtime
            // re-execution semantics belong to the recovery work item (F5)
            return;
        }

        if (migration.getRunOn() == RunOnChange.ALWAYS) {
            requireReplayableForAlways(migration, preparation, coordinator);
        }

        if (coordinator.isDdlTransactionSupported()) {
            runTransactionalUnit(migration, context, coordinator, store, result, preparation, renderer);
        } else {
            runNonTransactionalUnit(migration, context, coordinator, store, result, preparation, renderer);
        }
    }

    /**
     * Plan-time {@code runOn=ALWAYS} gate (D6/R4): a non-replayable change is
     * rejected before any attempt is allocated and before any change row is
     * written. It runs after the applied early-return, so an already applied
     * version keeps its current (pinned) behavior.
     */
    private void requireReplayableForAlways(DbMigrationModel migration, UnitPreparation preparation,
                                            MigrationTransactionCoordinator coordinator) {
        boolean ddlTransactionSupported = coordinator.isDdlTransactionSupported();
        for (int i = 0; i < preparation.prepared.size(); i++) {
            PreparedChange pc = preparation.prepared.get(i);
            IMigrationChangeHandler handler = handlerRegistry.require(pc.getChange().getType(),
                    migration.getVersion(), i, pc.getChangeId());
            MigrationReplayPlanner.requireReplayable(migration.getVersion(), pc.getChange(), handler,
                    ddlTransactionSupported);
        }
    }

    /**
     * Pre-unit work (D4): ledger read, seed row, checksum/state validation and the plan of the
     * migration. Returns {@code null} when there is nothing to execute; a blocking state is a
     * typed error. It never allocates an attempt.
     */
    private UnitPreparation prepareUnit(DbMigrationModel migration, MigrationContext context,
                                        MigrationLedgerStore store, boolean repeatable) {
        String version = migration.getVersion();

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
                return null;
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
                    return null;
                }
                // repeatable migrations re-run when their content changed
                // (Flyway semantics): SUCCEEDED -> RUNNING with a new attempt
                return newUnitPreparation(migration, context, row, true);
            }
            return null;
        }

        if (LedgerStates.ROLLED_BACK.equals(state)) {
            store.resetToPending(version, requireAttempt(row));
            row = store.loadHistory(version);
            if (row == null) {
                throw new NopException(ERR_DB_MIGRATION_HISTORY_QUERY_FAILED)
                        .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                        .param(ARG_QUERY_SPACE, context.getQuerySpace());
            }
        }

        if (LedgerStates.PENDING.equals(row.getState())) {
            return newUnitPreparation(migration, context, row, repeatable);
        }

        if (LedgerStates.RUNNING.equals(row.getState())) {
            // a RUNNING row means another execution (or a crash residue) owns the
            // version; never continue it implicitly
            throw concurrentModification(version, LedgerStates.PENDING, requireAttempt(row),
                    row.getState(), row.getAttempt());
        }

        // FAILED / DIRTY / ROLLING_BACK: the state machine classifies the edge.
        // FAILED/DIRTY repair edges are UNSUPPORTED (typed error), never a silent skip.
        LedgerStateMachine.requireHistoryTransition(version, row.getState(), LedgerStates.RUNNING, repeatable);
        throw concurrentModification(version, LedgerStates.PENDING, requireAttempt(row),
                row.getState(), row.getAttempt());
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
     * Fixes the unit plan before any attempt is allocated: a model-level error (duplicate
     * change id, unregistered checksum version) can not leave a half-started attempt behind.
     */
    private UnitPreparation newUnitPreparation(DbMigrationModel migration, MigrationContext context,
                                               NopDbMigrationHistory row, boolean repeatable) {
        String version = migration.getVersion();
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

        return new UnitPreparation(row, requireAttempt(row), repeatable, prepared, metadata);
    }

    /**
     * Non-transactional unit (design 04 §4.2): one suspended scope, no unit transaction. The
     * checkpoint write order and the failure summary inside the scope are the downgrade
     * protocol owned by a later phase.
     */
    private void runNonTransactionalUnit(DbMigrationModel migration, MigrationContext context,
                                         MigrationTransactionCoordinator coordinator,
                                         MigrationLedgerStore store, MigrationResult result,
                                         UnitPreparation preparation, IMigrationRenderer renderer) {
        String version = migration.getVersion();
        coordinator.runSuspended(() -> {
            MigrationLockSession.checkBoundary();
            int attempt = store.beginApply(version, preparation.row.getState(),
                    preparation.expectedAttempt, preparation.repeatable, preparation.metadata);
            executeApply(migration, context, coordinator, store, result, attempt, preparation.prepared,
                    renderer);
            return null;
        });
    }

    /**
     * Transactional unit (D4/D6): one {@code REQUIRES_NEW} transaction from {@code beginApply}
     * to the terminal {@code finishApply}. Any failure is thrown out of the unit (M1) after the
     * coordinator forced a rollback; the ledger is then reconciled outside the unit (D7/D8).
     */
    private void runTransactionalUnit(DbMigrationModel migration, MigrationContext context,
                                      MigrationTransactionCoordinator coordinator,
                                      MigrationLedgerStore store, MigrationResult result,
                                      UnitPreparation preparation, IMigrationRenderer renderer) {
        String version = migration.getVersion();
        boolean[] began = {false};
        boolean[] completed = {false};
        int[] attempt = {0};
        long start = CoreMetrics.currentTimeMillis();
        try {
            long executionTime = coordinator.runUnit(version, () -> {
                MigrationLockSession.checkBoundary();
                attempt[0] = store.beginApply(version, preparation.row.getState(),
                        preparation.expectedAttempt, preparation.repeatable, preparation.metadata);
                began[0] = true;
                long unitStart = CoreMetrics.currentTimeMillis();
                applyChangesInUnit(migration, context, coordinator, store, version, attempt[0],
                        preparation.prepared, renderer);
                MigrationLockSession.checkBoundary();
                long unitExecutionTime = CoreMetrics.currentTimeMillis() - unitStart;
                store.finishApply(version, attempt[0], LedgerStates.SUCCEEDED, unitExecutionTime, null, null);
                completed[0] = true;
                return unitExecutionTime;
            });
            result.addRecord(newRecord(migration, attempt[0], LedgerStates.SUCCEEDED, executionTime, null));
        } catch (RuntimeException | Error failure) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            long executionTime = CoreMetrics.currentTimeMillis() - start;
            if (completed[0]) {
                handleCommitOutcomeUnknown(migration, context, coordinator, store, result,
                        preparation, executionTime, failure);
            } else {
                handleUnitFailure(migration, context, coordinator, store, result,
                        preparation, began[0], executionTime, failure);
            }
        }
    }

    /**
     * The changes of one unit. There is no catch: a failure must leave the unit so the
     * transaction rolls back (M1). Whether to continue with the next migration is decided
     * outside the unit only.
     */
    private void applyChangesInUnit(DbMigrationModel migration, MigrationContext context,
                                    MigrationTransactionCoordinator coordinator,
                                    MigrationLedgerStore store, String version, int attempt,
                                    List<PreparedChange> prepared, IMigrationRenderer renderer) {
        checkPreconditions(migration, context);
        for (int i = 0; i < prepared.size(); i++) {
            // D6: boundary before the change's intent row and its DDL
            MigrationLockSession.checkBoundary();
            PreparedChange pc = prepared.get(i);
            NopDbMigrationChange changeRow = newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            long changeStart = CoreMetrics.currentTimeMillis();
            GuardOutcome guard = evaluateGuard(pc.getChange(), context, version, i);
            if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
                // the effect already exists: record it and execute no business statement
                coordinator.assertQuerySpaceIdentity();
                MigrationLockSession.checkBoundary();
                store.finishChange(changeRow, LedgerStates.ALREADY_SATISFIED,
                        CoreMetrics.currentTimeMillis() - changeStart, null, null);
                continue;
            }
            executeChange(pc.getChange(), context, renderer, version, i);
            // D5/M4: a change must not remap the dynamic querySpace: the result row would
            // otherwise be written to another database
            coordinator.assertQuerySpaceIdentity();
            // D6: a lease lost during the change is detected before its result is recorded
            MigrationLockSession.checkBoundary();
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
        }
    }

    /**
     * Reconciles a rolled-back unit (D7/M2): the history row is re-read on a fresh connection.
     * A still {@code RUNNING} row is never forced to a terminal state here (recovery owns it);
     * a repeatable migration that was applied before keeps its success; a clean {@code PENDING}
     * row gets its failure recorded in a new unit.
     */
    private void handleUnitFailure(DbMigrationModel migration, MigrationContext context,
                                   MigrationTransactionCoordinator coordinator, MigrationLedgerStore store,
                                   MigrationResult result, UnitPreparation preparation,
                                   boolean attemptAllocated, long executionTime, Throwable failure) {
        String version = migration.getVersion();
        NopDbMigrationHistory after = coordinator.runSuspended(() -> store.loadHistory(version));
        String state = after == null ? null : after.getState();

        if (LedgerStates.RUNNING.equals(state)) {
            throw txnOutcomeUnknown(version, state, failure, "the RUNNING row is left for recovery");
        }
        if (LedgerStates.isApplied(preparation.row.getState())) {
            // the unit was rolled back: a prior success must never be rewritten to FAILED
            throw NopException.adapt(failure);
        }
        if (!attemptAllocated || !LedgerStates.PENDING.equals(state)) {
            // a failure before beginApply keeps PENDING; any other state is not ours to rewrite
            throw NopException.adapt(failure);
        }

        FailedChange failedChange = failedGuardChange(failure, preparation);
        recordFailedUnit(migration, context, coordinator, store, result, preparation,
                executionTime, failure, failedChange);

        if (context.isFailFast() && migration.isFailOnError()) {
            throw NopException.adapt(failure);
        }
    }

    /**
     * Records {@code RUNNING -> FAILED} with the error summary in a new unit (D7): the failed
     * unit itself was rolled back, so its rows are gone and the record needs its own
     * transaction. A failure of this record unit is attached to the original failure and never
     * masks it.
     */
    private void recordFailedUnit(DbMigrationModel migration, MigrationContext context,
                                  MigrationTransactionCoordinator coordinator, MigrationLedgerStore store,
                                  MigrationResult result, UnitPreparation preparation,
                                  long executionTime, Throwable failure) {
        recordFailedUnit(migration, context, coordinator, store, result, preparation,
                executionTime, failure, null);
    }

    /**
     * Records {@code RUNNING -> FAILED} with the error summary in a new unit (D7). When the
     * failure was a guard CONFLICT the rolled-back unit also took its change intent row with
     * it, so this new unit writes the change row as {@code FAILED} too (D8/F3): the failure
     * stays auditable instead of vanishing with the rollback.
     */
    private void recordFailedUnit(DbMigrationModel migration, MigrationContext context,
                                  MigrationTransactionCoordinator coordinator, MigrationLedgerStore store,
                                  MigrationResult result, UnitPreparation preparation,
                                  long executionTime, Throwable failure, FailedChange failedChange) {
        String version = migration.getVersion();
        Map<String, Object> metadata = new LinkedHashMap<>(preparation.metadata);
        metadata.put("errorCode", errorCode(failure));
        metadata.put("errorMessage", errorMessage(failure));
        metadata.put("installedOn", now());
        int[] failedAttempt = {0};
        try {
            coordinator.runUnit(version, () -> {
                int attempt = store.beginApply(version, LedgerStates.PENDING,
                        preparation.expectedAttempt, preparation.repeatable, metadata);
                failedAttempt[0] = attempt;
                if (failedChange != null) {
                    recordFailedChange(store, version, attempt, failedChange, failure);
                }
                store.finishApply(version, attempt, LedgerStates.FAILED, executionTime,
                        errorCode(failure), errorMessage(failure));
                return null;
            });
        } catch (RuntimeException | Error recordFailure) {
            failure.addSuppressed(recordFailure);
            throw NopException.adapt(failure);
        }
        result.addRecord(newRecord(migration, failedAttempt[0], LedgerStates.FAILED, executionTime, failure));
    }

    private void recordFailedChange(MigrationLedgerStore store, String version, int attempt,
                                    FailedChange failedChange, Throwable failure) {
        NopDbMigrationChange row = newChangeRow(store, version, attempt, attempt, LedgerRunKind.APPLY,
                failedChange.changeOrder, failedChange.preparedChange, LedgerStates.RUNNING);
        store.insertChange(row);
        store.finishChange(row, LedgerStates.FAILED, 0L, errorCode(failure), errorMessage(failure));
    }

    /**
     * The change whose guard reported CONFLICT, or {@code null} for any other failure. Only
     * the conflict needs the extra change row: an ordinary unit failure is recorded at the
     * history level, exactly as before.
     */
    private static FailedChange failedGuardChange(Throwable failure, UnitPreparation preparation) {
        if (!(failure instanceof NopException)
                || !ERR_DB_MIGRATION_GUARD_CONFLICT.getErrorCode()
                        .equals(((NopException) failure).getErrorCode())) {
            return null;
        }
        String changeId = (String) ((NopException) failure).getParam(ARG_CHANGE_ID);
        for (int i = 0; i < preparation.prepared.size(); i++) {
            PreparedChange preparedChange = preparation.prepared.get(i);
            if (preparedChange.getChangeId().equals(changeId)) {
                return new FailedChange(preparedChange, i);
            }
        }
        return null;
    }

    /**
     * Commit outcome unknown (D8/M7): the commit reported a failure, so the ledger row is
     * re-read and classified instead of guessed. {@code SUCCEEDED} is reported as committed
     * (never rewritten, never reported as "not committed"), {@code RUNNING} is left for
     * recovery, {@code PENDING} is a clean failure recorded by {@link #recordFailedUnit}.
     */
    private void handleCommitOutcomeUnknown(DbMigrationModel migration, MigrationContext context,
                                            MigrationTransactionCoordinator coordinator,
                                            MigrationLedgerStore store, MigrationResult result,
                                            UnitPreparation preparation, long executionTime,
                                            Throwable failure) {
        String version = migration.getVersion();
        NopDbMigrationHistory after = coordinator.runSuspended(() -> store.loadHistory(version));
        String state = after == null ? null : after.getState();
        int afterAttempt = after == null || after.getAttempt() == null ? -1 : after.getAttempt();

        if (LedgerStates.SUCCEEDED.equals(state) && afterAttempt > preparation.expectedAttempt) {
            throw txnOutcomeUnknown(version, state, failure, "the unit is committed");
        }
        if (LedgerStates.RUNNING.equals(state)) {
            throw txnOutcomeUnknown(version, state, failure, "the RUNNING row is left for recovery");
        }
        if (LedgerStates.PENDING.equals(state)) {
            recordFailedUnit(migration, context, coordinator, store, result, preparation,
                    executionTime, failure);
            if (context.isFailFast() && migration.isFailOnError()) {
                throw NopException.adapt(failure);
            }
            return;
        }
        if (LedgerStates.SUCCEEDED.equals(state)) {
            // a repeatable migration whose prior success was restored by the rollback
            throw NopException.adapt(failure);
        }
        throw txnOutcomeUnknown(version, state, failure, "the ledger state could not be classified");
    }

    private static NopException txnOutcomeUnknown(String version, String state, Throwable failure,
                                                  String detail) {
        return new NopException(ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN, failure)
                .param(ARG_VERSION, version)
                .param(ARG_STATE, state)
                .param(ARG_DETAIL, detail);
    }

    private void executeApply(DbMigrationModel migration, MigrationContext context,
                              MigrationTransactionCoordinator coordinator, MigrationLedgerStore store,
                              MigrationResult result, int attempt, List<PreparedChange> prepared,
                              IMigrationRenderer renderer) {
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
                    GuardOutcome guard = evaluateGuard(pc.getChange(), context, version, i);
                    if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
                        // the effect already exists: record it and execute no business statement
                        coordinator.assertQuerySpaceIdentity();
                        MigrationLockSession.checkBoundary();
                        store.finishChange(changeRow, LedgerStates.ALREADY_SATISFIED,
                                CoreMetrics.currentTimeMillis() - changeStart, null, null);
                        // a completed change is a successful prefix for the DIRTY decision
                        succeeded++;
                        continue;
                    }
                    executeChange(pc.getChange(), context, renderer, version, i);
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
                // D5/M4: a change must not remap the dynamic querySpace
                coordinator.assertQuerySpaceIdentity();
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

            // M8: DIRTY always stops the command. failOnError only decides whether a
            // migration recorded as FAILED may be followed by the next migration; a
            // partially applied migration is never crossed, not even with
            // failOnError=false or failFast=false.
            if (LedgerStates.DIRTY.equals(terminalState)) {
                throw NopException.adapt(failure);
            }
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

    /**
     * Renders one change exactly once through the command renderer and executes
     * the resulting statements. Execution-only probes (the legacy test seam) run
     * directly and produce no statements; every other change goes through the
     * statement IR, so the execution seam never sees the renderer.
     */
    protected void executeChange(DbChangeModel change, MigrationContext context,
                                 IMigrationRenderer renderer, String version, int changeOrder) {
        IMigrationChangeHandler handler = handlerRegistry.require(change.getType(), version,
                changeOrder, change.getId());
        if (handler instanceof IExecutionOnlyProbe && ((IExecutionOnlyProbe) handler).isExecutionOnlyProbe()) {
            ((IExecutionOnlyProbe) handler).executeProbe(change, context);
            return;
        }
        List<MigrationStatement> statements = renderer.render(change, version, changeOrder);
        statementExecutor.executeAll(statements, context);
    }

    /**
     * Evaluates the effect guard of one change between its intent row and its statements
     * (D8). The three error kinds are fixed (F7): an unsupported platform interface is
     * {@code UNKNOWN}, insufficient metadata without an exception is {@code CONFLICT}, and
     * database/permission/IO errors propagate unchanged (they are never translated into a
     * guard result).
     *
     * @return {@code null} when the handler declares no guard ({@code guardKind=NONE}) or
     * the guard is {@code UNSATISFIED} (the statements execute normally); a
     * {@code CONFLICT} throws the typed error, an {@code UNKNOWN} is logged and the forward
     * execution continues
     */
    private GuardOutcome evaluateGuard(DbChangeModel change, MigrationContext context,
                                       String version, int changeOrder) {
        IMigrationChangeHandler handler = handlerRegistry.require(change.getType(), version,
                changeOrder, change.getId());
        GuardEvaluationContext guardContext = new GuardEvaluationContext(context.getJdbcTemplate(),
                context.getQuerySpace(), version, change.getId(), change.getType());
        GuardOutcome outcome = MigrationGuardEvaluator.evaluate(handler, change, guardContext);
        if (outcome == null) {
            return null;
        }
        switch (outcome.getResult()) {
            case SATISFIED:
                LOG.info("nop.db-migration.guard-result: version={}, changeId={}, changeType={}, "
                                + "guardResult={}, replayClass={}, evidence={}",
                        version, change.getId(), change.getType(), outcome.getResult(),
                        handler.getDeclarations().getReplayClass(), outcome.getActual());
                return outcome;
            case CONFLICT:
                throw new NopException(ERR_DB_MIGRATION_GUARD_CONFLICT)
                        .param(ARG_CHANGE_ID, change.getId())
                        .param(ARG_CHANGE_TYPE, change.getType())
                        .param(ARG_VERSION, version)
                        .param(ARG_EXPECTED, outcome.getExpected())
                        .param(ARG_ACTUAL, outcome.getActual());
            case UNKNOWN:
                // Forward first execution continues. This result is never replayable
                // evidence: the recovery/resume decision table (WI7) must not treat it
                // as "safe to continue".
                LOG.warn("nop.db-migration.guard-result: version={}, changeId={}, changeType={}, "
                                + "guardResult={}, replayClass={}, reason={}; continuing the forward "
                                + "execution (not replayable evidence)",
                        version, change.getId(), change.getType(), outcome.getResult(),
                        handler.getDeclarations().getReplayClass(), outcome.getActual());
                return outcome;
            case UNSATISFIED:
            default:
                return outcome;
        }
    }

    /**
     * Renderer factory: one instance per command, bound to the command dialect.
     * Tests override it to observe render calls.
     */
    protected IMigrationRenderer newRenderer(MigrationContext context, IDialect dialect) {
        return new MigrationRenderer(handlerRegistry, context, dialect);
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
        return withCommandLock(context, coordinator -> coordinator.runSuspended(() -> {
            IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
            return doRollback(migration, context, renderer);
        }));
    }

    private MigrationResult doRollback(DbMigrationModel migration, MigrationContext context,
                                       IMigrationRenderer renderer) {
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
                executeChange(pc.getChange(), context, renderer, version, k);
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

    /**
     * Test seam and wiring point of the recovery gate: the only reader of residual ledger
     * state before the migration loop. It never writes to the ledger and never executes a
     * migration; a residual row blocks the whole command.
     */
    protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore store) {
        return new MigrationRecoveryGate(store, handlerRegistry);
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
                                      long executionTime, Throwable failure) {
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

    private static LocalDateTime now() {
        return CoreMetrics.currentDateTime();
    }

    /**
     * One migration unit prepared before any attempt is allocated (D4): the pre-unit history
     * row and attempt, the planned changes and the ledger metadata of {@code beginApply}.
     */
    private static final class UnitPreparation {
        private final NopDbMigrationHistory row;
        private final int expectedAttempt;
        private final boolean repeatable;
        private final List<PreparedChange> prepared;
        private final Map<String, Object> metadata;

        UnitPreparation(NopDbMigrationHistory row, int expectedAttempt, boolean repeatable,
                         List<PreparedChange> prepared, Map<String, Object> metadata) {
            this.row = row;
            this.expectedAttempt = expectedAttempt;
            this.repeatable = repeatable;
            this.prepared = prepared;
            this.metadata = metadata;
        }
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
     * The change that failed with a guard CONFLICT, with its changeset position: the new
     * unit that records the failure needs both to rebuild its ledger row.
     */
    private static final class FailedChange {
        private final PreparedChange preparedChange;
        private final int changeOrder;

        FailedChange(PreparedChange preparedChange, int changeOrder) {
            this.preparedChange = preparedChange;
            this.changeOrder = changeOrder;
        }
    }

    /**
     * Some exceptions (e.g. NPE) carry a null message. The history record uses
     * a non-null error message to distinguish failed records from successful
     * ones, so fall back to the exception's toString() form.
     */
    static String errorMessage(Throwable e) {
        return StringHelper.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
    }

    static String errorCode(Throwable e) {
        if (e instanceof NopException) {
            return ((NopException) e).getErrorCode();
        }
        return e.getClass().getName();
    }
}
