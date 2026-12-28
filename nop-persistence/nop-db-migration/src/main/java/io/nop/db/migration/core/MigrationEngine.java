/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical-entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.component.AbstractComponentModel;
import io.nop.dao.DaoErrors;
import io.nop.dao.api.QuerySpaceEnv;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.dao.jdbc.datasource.ReadWriteHint;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.RunOnChange;
import io.nop.db.migration.PreconditionOnFail;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.api.BeforeImage;
import io.nop.db.migration.api.BeforeImageKey;
import io.nop.db.migration.api.BeforeImageRequirement;
import io.nop.db.migration.api.IExecutionOnlyProbe;
import io.nop.db.migration.api.IMigrationChangeHandler;
import io.nop.db.migration.api.ISourceFingerprintProvider;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.api.IMigrationRenderer;
import io.nop.db.migration.api.GuardEvaluationContext;
import io.nop.db.migration.api.GuardOutcome;
import io.nop.db.migration.api.GuardKind;
import io.nop.db.migration.api.GuardResult;
import io.nop.db.migration.api.Atomicity;
import io.nop.db.migration.api.ChangeDeclarations;
import io.nop.db.migration.api.MigrationStatement;
import io.nop.db.migration.api.ReplayClass;
import io.nop.db.migration.api.IMigrationEventListener;
import io.nop.db.migration.api.MigrationEvent;
import io.nop.db.migration.api.MigrationEventPublisher;
import io.nop.db.migration.api.MigrationEventType;
import io.nop.db.migration.api.MigrationListenerRegistry;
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
import io.nop.db.migration.precondition.ChangeSetAppliedChecker;
import io.nop.db.migration.precondition.CustomConditionChecker;
import io.nop.db.migration.precondition.DbmsChecker;
import io.nop.db.migration.precondition.EqlCheckChecker;
import io.nop.db.migration.precondition.ForeignKeyExistsChecker;
import io.nop.db.migration.precondition.IPreconditionChecker;
import io.nop.db.migration.precondition.IndexExistsChecker;
import io.nop.db.migration.precondition.PreconditionEvaluationContext;
import io.nop.db.migration.precondition.PreconditionEvaluationResult;
import io.nop.db.migration.precondition.PreconditionEvaluator;
import io.nop.db.migration.precondition.PreconditionFailure;
import io.nop.db.migration.precondition.RowCountChecker;
import io.nop.db.migration.precondition.SequenceExistsChecker;
import io.nop.db.migration.precondition.TableExistsChecker;
import io.nop.db.migration.precondition.TableIsEmptyChecker;
import io.nop.db.migration.precondition.ViewExistsChecker;
import io.nop.db.migration.render.AddColumnHandler;
import io.nop.db.migration.render.AlterColumnHandler;
import io.nop.db.migration.render.CreateIndexHandler;
import io.nop.db.migration.render.CreateTableHandler;
import io.nop.db.migration.render.CreateViewHandler;
import io.nop.db.migration.render.CustomChangeHandler;
import io.nop.db.migration.render.ScriptChangeHandler;
import io.nop.db.migration.render.DbTypeFilterHandler;
import io.nop.db.migration.render.DeleteDataHandler;
import io.nop.db.migration.render.DropColumnHandler;
import io.nop.db.migration.render.DropIndexHandler;
import io.nop.db.migration.render.DropTableHandler;
import io.nop.db.migration.render.DropViewHandler;
import io.nop.db.migration.render.EqlHandler;
import io.nop.db.migration.render.InsertDataHandler;
import io.nop.db.migration.render.LoadDataHandler;
import io.nop.db.migration.render.SqlFileHandler;
import io.nop.db.migration.render.InverseDataHandlers;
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
import io.nop.db.migration.ledger.LedgerUpgradeOptions;
import io.nop.db.migration.ledger.LedgerUpgradeResult;
import io.nop.db.migration.ledger.LedgerUpgradeStage;
import io.nop.db.migration.ledger.LedgerTableInspection;
import io.nop.db.migration.ledger.LedgerUpgradeMarkerStore;
import io.nop.db.migration.ledger.MigrationChecksumAlgorithms;
import io.nop.db.migration.ledger.MigrationLedgerBootstrap;
import io.nop.db.migration.ledger.MigrationLedgerResidue;
import io.nop.db.migration.ledger.MigrationLedgerModel;
import io.nop.db.migration.ledger.MigrationLedgerStore;
import io.nop.db.migration.ledger.MigrationLedgerUpgrade;
import io.nop.db.migration.entity.NopDbMigrationLedgerUpgrade;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTUAL_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTION;
import static io.nop.db.migration.DbMigrationErrors.ARG_ACTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ARG_ATTEMPT_KIND;
import static io.nop.db.migration.DbMigrationErrors.ARG_BASELINE_VERSION;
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
import static io.nop.db.migration.DbMigrationErrors.ARG_HANDLER_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ARG_REQUESTED_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_STAGE;
import static io.nop.db.migration.DbMigrationErrors.ARG_RESOLVED_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_PROVIDER;
import static io.nop.db.migration.DbMigrationErrors.ARG_LATEST_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ARG_PROBLEM_CODES;
import static io.nop.db.migration.DbMigrationErrors.ARG_REPAIR_OPTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_STATE;
import static io.nop.db.migration.DbMigrationErrors.ARG_SUPPORTED_ACTIONS;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLE_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_TABLES;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CHECKSUM_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BEFORE_IMAGE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_CONFIRMATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_BASELINE_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_COLUMN_EXISTS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_CONCURRENT_MODIFICATION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNSUPPORTED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DUPLICATE_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_CONFIRMATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_GUARD_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_HISTORY_QUERY_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNIT_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_INCONSISTENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_MIGRATION_DIRTY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DUPLICATE_PRECONDITION_CHECKER;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_ACTION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_DECISION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_LEDGER_CHANGED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_MARK_APPLIED_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_MULTIPLE_ACTIONS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_REPAIR_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_LATEST;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TABLE_EXISTS;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_VALIDATION_FAILED;
import static io.nop.db.migration.core.RepairOption.Availability.UNAVAILABLE;
import static io.nop.db.migration.core.RepairOption.Kind.RESUME;
import static io.nop.db.migration.core.RepairOption.Stage.LEDGER;

public class MigrationEngine implements IMigrationEngine {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationEngine.class);

    private final MigrationFileScanner scanner = new MigrationFileScanner();
    private final MigrationHandlerRegistry handlerRegistry = new MigrationHandlerRegistry();
    private final MigrationStatementExecutor statementExecutor = new MigrationStatementExecutor();
    private final Map<String, IPreconditionChecker> preconditionCheckers = new ConcurrentHashMap<>();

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

    // ------------------------------------------------------------------
    // migration observability SPI (plan 2682 WI20 Phase 2, D1/D4/D5)
    // ------------------------------------------------------------------

    /** The registration face of the observability SPI: engine-level add/remove (D5/WI9). */
    private final MigrationListenerRegistry eventListeners = new MigrationListenerRegistry();
    private final MigrationEventPublisher eventPublisher = new MigrationEventPublisher(eventListeners);

    /**
     * The metrics face (Phase 4, D2): fed at the publish seam (before the listener dispatch)
     * so the five design meters update regardless of registered listeners, without occupying
     * the listener registry (the no-listener default SLF4J face of D1 stays intact).
     */
    private MigrationMetrics metrics = new MigrationMetrics();

    /**
     * Test seam: rebind the metrics face to an isolated meter registry (the production face
     * registers into {@code GlobalMeterRegistry.instance()}).
     */
    void resetMetrics(io.micrometer.core.instrument.MeterRegistry registry) {
        this.metrics = new MigrationMetrics(registry);
    }

    /** Registers a migration event listener at engine level (programmatic API, D5/WI9). */
    public void addMigrationEventListener(IMigrationEventListener listener) {
        eventListeners.addListener(listener);
    }

    /** Removes a previously registered migration event listener. */
    public void removeMigrationEventListener(IMigrationEventListener listener) {
        eventListeners.removeListener(listener);
    }

    /**
     * The single publish seam for the core classes (MigrationRecovery / MigrationCompensator).
     * Publishing is synchronous on the calling thread and never throws (D1): the publisher
     * catches any listener Throwable and writes a degraded audit record.
     */
    void publishEvent(MigrationEvent event) {
        // the metrics face observes every published event (Phase 4); a metrics failure is
        // typed, recorded and never propagates - the same contract as a listener failure
        try {
            metrics.onMigrationEvent(event);
        } catch (Throwable metricsFailure) {
            LOG.warn("nop.db.migration.metrics-degraded: errorType={} "
                            + "- the migration result is unaffected",
                    metricsFailure.getClass().getName());
        }
        eventPublisher.publish(event);
    }

    /** The querySpace identity of every event; a missing querySpace degrades to "-" (never null). */
    private static String querySpaceOf(MigrationContext context) {
        String querySpace = context == null ? null : context.getQuerySpace();
        return StringHelper.isEmpty(querySpace) ? "-" : querySpace;
    }

    /** The D3 absent-field rendering: an identifier-less field degrades to "-", never blocks. */
    private static String orDash(String value) {
        return StringHelper.isEmpty(value) ? "-" : value;
    }

    private void emitCommandEvent(String querySpace, MigrationEventType type, Long durationMs,
                                  String errorCode) {
        publishEvent(MigrationEvent.builder(type).querySpace(orDash(querySpace))
                .durationMs(durationMs).errorCode(errorCode).build());
    }

    private void emitMigrationEvent(MigrationContext context, MigrationEventType type,
                                    String version, String fromState, String toState,
                                    Long durationMs, String errorCode) {
        publishEvent(MigrationEvent.builder(type).querySpace(querySpaceOf(context))
                .version(orDash(version)).fromState(orDash(fromState)).toState(orDash(toState))
                .durationMs(durationMs).errorCode(errorCode)
                .build());
    }

    private MigrationEvent buildChangeEvent(MigrationContext context, MigrationEventType type, String version,
                                             String changeId, String changeType, String fromState, String toState,
                                             Long durationMs, String errorCode) {
        MigrationEvent.Builder builder = MigrationEvent.builder(type).querySpace(querySpaceOf(context))
                .version(orDash(version)).changeId(orDash(changeId)).changeType(orDash(changeType))
                .fromState(orDash(fromState)).toState(orDash(toState))
                .durationMs(durationMs).errorCode(errorCode);
        if (type == MigrationEventType.CHANGE_SUCCEEDED || type == MigrationEventType.CHANGE_FAILED) {
            MigrationChangeMetrics metrics = context.getChangeMetrics();
            if (metrics != null) {
                Long insertedRows = metrics.getInsertedRows();
                if (type == MigrationEventType.CHANGE_SUCCEEDED
                        && metrics.getUncommittedInsertedRows() != null) {
                    // A success event carrying these rows is deferred until the outer unit
                    // commits. Including them here never exposes an uncommitted count.
                    insertedRows = (insertedRows == null ? 0L : insertedRows)
                            + metrics.getUncommittedInsertedRows();
                }
                builder.sourceBytes(metrics.getSourceBytes()).dataRows(metrics.getDataRows())
                        .processedRows(metrics.getProcessedRows()).insertedRows(insertedRows);
            }
        }
        return builder.build();
    }

    private void clearChangeMetricsAfterTerminal(MigrationContext context, MigrationEventType type) {
        if (type == MigrationEventType.CHANGE_SUCCEEDED || type == MigrationEventType.CHANGE_FAILED
                || type == MigrationEventType.CHANGE_COMPENSATED) {
            context.setChangeMetrics(null);
        }
    }

    private void emitChangeEvent(MigrationContext context, MigrationEventType type, String version,
                                 String changeId, String changeType, String fromState, String toState,
                                 Long durationMs, String errorCode) {
        MigrationEvent event = buildChangeEvent(context, type, version, changeId, changeType,
                fromState, toState, durationMs, errorCode);
        publishEvent(event);
        clearChangeMetricsAfterTerminal(context, type);
    }

    /**
     * A metric-bearing success event inside a DDL-transaction-capable unit must not claim
     * rows before the outer commit. Such events are queued and the caller publishes them
     * after commit; every other event keeps the ordinary synchronous publish order.
     */
    private void emitChangeEvent(MigrationContext context, MigrationEventType type, String version,
                                 String changeId, String changeType, String fromState, String toState,
                                 Long durationMs, String errorCode,
                                 List<MigrationEvent> deferredSuccessEvents) {
        boolean deferred = type == MigrationEventType.CHANGE_SUCCEEDED
                && deferredSuccessEvents != null && context.getChangeMetrics() != null;
        MigrationEvent event = buildChangeEvent(context, type, version, changeId, changeType,
                fromState, toState, durationMs, errorCode);
        clearChangeMetricsAfterTerminal(context, type);
        if (deferred) {
            deferredSuccessEvents.add(event);
        } else {
            publishEvent(event);
        }
    }

    /** The audit events (ROLLBACK/REPAIR/BASELINE/FAKE): version + terminal state, per D4. */
    private void emitAuditEvent(MigrationContext context, MigrationEventType type, String version,
                                String toState, Long durationMs, String errorCode) {
        publishEvent(MigrationEvent.builder(type).querySpace(querySpaceOf(context))
                .version(orDash(version)).toState(orDash(toState)).durationMs(durationMs)
                .errorCode(errorCode).build());
    }

    /**
     * Registers the single handler table: all 19 change types as native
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
        handlerRegistry.register(new ScriptChangeHandler());
        handlerRegistry.register(new EqlHandler());
        handlerRegistry.register(new DbTypeFilterHandler());
        handlerRegistry.register(new LoadDataHandler());
        handlerRegistry.register(new SqlFileHandler());

        // internal inverse-operation handlers: same registry, not part of the public matrix
        handlerRegistry.registerInternal(new InverseDataHandlers.UpdateHandler());
        handlerRegistry.registerInternal(new InverseDataHandlers.DeleteHandler());
        handlerRegistry.registerInternal(new InverseDataHandlers.InsertHandler());
    }

    protected void registerDefaultPreconditionCheckers() {
        registerPreconditionChecker(TableExistsChecker.PRECONDITION_TYPE, new TableExistsChecker());
        registerPreconditionChecker(ColumnExistsChecker.PRECONDITION_TYPE, new ColumnExistsChecker());
        registerPreconditionChecker(IndexExistsChecker.PRECONDITION_TYPE, new IndexExistsChecker());
        registerPreconditionChecker(ForeignKeyExistsChecker.PRECONDITION_TYPE, new ForeignKeyExistsChecker());
        registerPreconditionChecker(ViewExistsChecker.PRECONDITION_TYPE, new ViewExistsChecker());
        registerPreconditionChecker(SequenceExistsChecker.PRECONDITION_TYPE, new SequenceExistsChecker());
        registerPreconditionChecker(TableIsEmptyChecker.PRECONDITION_TYPE, new TableIsEmptyChecker());
        registerPreconditionChecker(RowCountChecker.PRECONDITION_TYPE, new RowCountChecker());
        registerPreconditionChecker(DbmsChecker.PRECONDITION_TYPE, new DbmsChecker());
        registerPreconditionChecker(ChangeSetAppliedChecker.PRECONDITION_TYPE, new ChangeSetAppliedChecker());
        registerPreconditionChecker(EqlCheckChecker.PRECONDITION_TYPE, new EqlCheckChecker());
        registerPreconditionChecker(CustomConditionChecker.PRECONDITION_TYPE, new CustomConditionChecker());
    }

    /**
     * Canonical registration entry (D10): the type token is the migration-file contract.
     * A duplicate type is a typed configuration error, never last-wins.
     */
    public void registerPreconditionChecker(String type, IPreconditionChecker checker) {
        if (StringHelper.isBlank(type)) {
            throw new NopException(ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE)
                    .param(ARG_PRECONDITION_TYPE, type);
        }
        if (checker == null) {
            throw new IllegalArgumentException("the precondition checker must not be null");
        }
        IPreconditionChecker previous = preconditionCheckers.putIfAbsent(type, checker);
        if (previous != null) {
            throw new NopException(ERR_DB_MIGRATION_DUPLICATE_PRECONDITION_CHECKER)
                    .param(ARG_PRECONDITION_TYPE, type)
                    .param(ARG_HANDLER_TYPE, previous.getClass().getName());
        }
    }

    /**
     * Compatibility overload: the class argument is kept for existing callers, but the
     * registration key is {@code checker.getPreconditionType()} - the Class table is
     * never consulted for dispatch.
     */
    public void registerPreconditionChecker(Class<?> preconditionClass, IPreconditionChecker checker) {
        if (checker == null) {
            throw new IllegalArgumentException("the precondition checker must not be null");
        }
        registerPreconditionChecker(checker.getPreconditionType(), checker);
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
        // D14: the carrier is frozen after the first resolution. A request for another
        // carrier must be a typed failure, never a silent ignore (auto is not a carrier:
        // it asks for the resolution that already happened).
        MigrationLockProvider requested = context.getLockProvider() != null
                ? context.getLockProvider() : MigrationLockProvider.parse(lockProvider);
        if (requested.isResolved() && requested != config.getProvider()) {
            throw new NopException(ERR_DB_MIGRATION_LOCK_FAILED)
                    .param(ARG_LOCK_PROVIDER, requested.configName())
                    .param(ARG_REQUESTED_PROVIDER, requested.configName())
                    .param(ARG_RESOLVED_PROVIDER, config.getProvider().configName())
                    .param(ARG_QUERY_SPACE, MigrationQuerySpaceOrder.normalize(context.getQuerySpace()))
                    .param(ARG_DETAIL, "the lock carrier is already resolved and never switches; "
                            + "remove the conflicting lock-provider request or use the resolved carrier");
        }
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
    protected <T> T withCommandLock(String command, MigrationContext context,
                                    Function<MigrationTransactionCoordinator, T> task) {
        MigrationTransactionCoordinator coordinator = MigrationTransactionCoordinator.create(context);
        String querySpace = coordinator.getEffectiveQuerySpace();
        long commandStart = CoreMetrics.currentTimeMillis();
        // COMMAND_STARTED (Appendix A #1): once per command invocation, before the lock
        emitCommandEvent(querySpace, MigrationEventType.COMMAND_STARTED, null, null);
        try {
            T result = ReadWriteHint.runWithPrimary(() ->
                    QuerySpaceEnv.runWithQuerySpace(querySpace, () -> {
                        // resolve the dialect inside the effective querySpace and before any
                        // lock SQL: a dialect mismatch must be a typed rejection with zero
                        // database effect (M9)
                        coordinator.getDialect();
                        IMigrationLock lock = newCommandLock(context);
                        LOG.info("nop.db.migration.command-lock: querySpace={}, provider={}, resource={}",
                                querySpace, lock.getProvider().configName(),
                                IMigrationLock.resourceId(querySpace));
                        return withCommandLockScopes(coordinator, lock, querySpace,
                                () -> task.apply(coordinator));
                    }));
            emitCommandEvent(querySpace, MigrationEventType.COMMAND_FINISHED,
                    CoreMetrics.currentTimeMillis() - commandStart, null);
            metrics.onCommandFinished(command, "SUCCEEDED", querySpace);
            return result;
        } catch (RuntimeException | Error failure) {
            // the FINISHED event pairs with STARTED exactly once, also on a typed failure
            emitCommandEvent(querySpace, MigrationEventType.COMMAND_FINISHED,
                    CoreMetrics.currentTimeMillis() - commandStart, errorCode(failure));
            metrics.onCommandFinished(command, "FAILED", querySpace);
            throw failure;
        }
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

    @Override
    public MigrationResult migrate(MigrationContext context) {
        requireDryRunContextConsistency(context);
        return withCommandLock("migrate", context, coordinator -> {
            IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
            return doMigrate(context, coordinator, renderer);
        });
    }

    /**
     * The engine-level mode check (plan D4/m6): {@code --fake} and {@code --dry-run} are
     * mutually exclusive on the programming API exactly like on the CLI, and the classic
     * {@link #migrate} entry never accepts a dry-run context - the dry-run is its own
     * COMMAND entry so its result type stays the plan result.
     */
    private void requireDryRunContextConsistency(MigrationContext context) {
        if (context == null || !context.isDryRun()) {
            return;
        }
        if (context.isFake()) {
            throw new NopException(ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT)
                    .param(ARG_DETAIL, "the context sets both fake and dry-run");
        }
        throw new NopException(ERR_DB_MIGRATION_VALIDATION_FAILED)
                .param(ARG_QUERY_SPACE, context.getQuerySpace())
                .param(ARG_DETAIL, "migrate does not accept a dry-run context: "
                        + "call migrateDryRun (design 04 §8.5, plan D8)");
    }

    /**
     * {@code migrate --dry-run} (design 01 §5.2, design 04 §8.5, plan D4): the lock-precise
     * preview. It holds the whole-command lock (COMMAND entry), reads the newest ledger,
     * reuses the same takeover probe, the same read-only residue classification, the same
     * in-lock precheck and the same selection / unit decision / precondition / guard
     * judgements as the real execution, and renders (on demand) without executing.
     *
     * <p>It never bootstraps the ledger, never seeds a row, never writes a {@code RUNNING}
     * intent, never writes a change/history row, never writes {@code MARKED_RAN}, never
     * resets a {@code ROLLED_BACK} row, never captures a before-image and never finalizes a
     * residue (a residue is classified read-only and blocks the command). The lock carrier's
     * own platform bookkeeping is the only permitted write target (plan D7).</p>
     */
    @Override
    public MigrationPlanResult migrateDryRun(MigrationContext context) {
        if (context == null) {
            throw new IllegalArgumentException("the migration context must not be null");
        }
        if (context.isFake()) {
            // engine-level mutual exclusion (m6): a fake run writes a row, a dry-run writes
            // nothing; the conflict is a typed rejection before any lock is taken
            throw new NopException(ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT)
                    .param(ARG_DETAIL, "migrateDryRun rejects a fake context");
        }
        boolean previousDryRun = context.isDryRun();
        if (!previousDryRun) {
            // the renderer and statement executor inspect context.isDryRun() so the
            // dry-run strategy of value-carrying changes (script, loadData) can be
            // applied without executing anything
            context.setDryRun(true);
        }
        try {
            return withCommandLock("dry-run", context, coordinator -> {
                IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
                return doMigrateDryRun(context, coordinator, renderer);
            });
        } finally {
            if (!previousDryRun) {
                context.setDryRun(false);
            }
        }
    }

    /**
     * The dry-run body: the exact {@code doMigrate} order with every write removed.
     */
    private MigrationPlanResult doMigrateDryRun(MigrationContext context,
                                                MigrationTransactionCoordinator coordinator,
                                                IMigrationRenderer renderer) {
        IDialect dialect = coordinator.getDialect();

        // step 2 (plan D4/R2-M5): the read-only structure / upgrade gate runs before the
        // residue scan; both rejections are typed and leave zero preview
        dryRunStructureGate(context);

        // step 3: resolve (same resolution as migrate)
        List<DbMigrationModel> migrations = resolveMigrations(context);

        MigrationResult diagnostics = new MigrationResult();

        // step 4 (M1): the read-only takeover probe - the same probe and the same
        // --allow-existing semantics as migrate; it never writes a baseline row
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                context.getQuerySpace());
        ExistingSchemaProbe takeoverProbe = probeTakeover(store, context, migrations, diagnostics);

        // step 5: no bootstrap - the dry-run reads the ledger as it is (zero DDL)
        MigrationCommandSession session = newCommandSession(context, store);
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store, session);

        // step 6: read-only residue classification: never finalize, never write DIRTY,
        // never resume; the blocking error is the MIGRATION_DIRTY error (exit code 3)
        MigrationRecoveryScan recoveryScan = coordinator.runSuspended(recoveryGate::scan);
        if (recoveryScan.hasResidues()) {
            throw recoveryGate.blockingError(recoveryScan);
        }

        // step 7: the same in-lock precheck - the same judge and the same F14 blocking set
        Judged judged = precheckJudged(context, dialect, migrations, diagnostics);
        MigrationLedgerSnapshot snapshot = judged.snapshot;

        MigrationOutOfOrderPolicy policy = context.getOutOfOrderPolicy();
        boolean sqlPreview = context.isSqlPreview();
        // rendering is on demand only; the preview uses the same renderer instance the
        // execution path would have used (A9)
        IMigrationRenderer previewRenderer = sqlPreview ? renderer : null;

        MigrationInfoResult info = MigrationInfoDeriver.derive(snapshot,
                new MigrationRepairActionClassifier(snapshot, newRecoveryGate(store), context));
        List<MigrationPreviewProblem> previewProblems = new ArrayList<>();
        Map<String, MigrationPlanEntry> mirrored = new LinkedHashMap<>();

        // run-order schema bookkeeping of the equivalence classifier (plan D12)
        Set<String> tablesCreated = new HashSet<>();
        Set<String> tablesAltered = new HashSet<>();

        // step 8: the per-migration control-flow mirror of migrateOne (M10), in the same
        // loop order as the real execution and through the same selection function
        for (DbMigrationModel migration : migrations) {
            MigrationSelection selection = MigrationSelector.select(migration, snapshot, context);
            if (selection.isLoopSkip()) {
                mirrorDryRunLoopSkip(migration, snapshot, context, selection, diagnostics);
                continue;
            }
            MigrationPlanEntry entry = classifyEntry(info, judged.validation, snapshot, migration,
                    selection, policy);
            MigrationPlanEntry mirroredEntry = dryRunMigration(entry, migration, context, coordinator,
                    store, session, selection.getDecision(), diagnostics, previewRenderer,
                    previewProblems, tablesCreated, tablesAltered);
            mirrored.put(migration.getVersion(), mirroredEntry);
        }

        // the full entry set (resolved ∪ ledger) in the same order as plan
        List<MigrationPlanEntry> entries = new ArrayList<>();
        for (MigrationInfoEntry infoEntry : info.getEntries()) {
            MigrationPlanEntry entry = mirrored.get(infoEntry.getVersion());
            if (entry == null) {
                entry = classifyEntry(info, judged.validation, snapshot,
                        snapshot.getResolvedOne(infoEntry.getVersion()), null, policy);
            }
            entries.add(entry);
        }
        MigrationPlanResult planResult = new MigrationPlanResult(context.getQuerySpace(), dialect.getName(), entries,
                MigrationPlanSummary.of(entries, policy, sqlPreview), judged.validation,
                previewProblems);
        // the plan document carries the snapshot's effective baseline and the probe view
        // (plan D6); the plain result stays unchanged for existing callers
        return planResult.withBaselineVersion(snapshot.getEffectiveBaseline())
                .withTakeover(takeoverView(context, takeoverProbe));
    }

    /**
     * The takeover view of the plan / dry-run document (plan D6): the tables the read-only
     * probe found, whether {@code --allow-existing} was given and whether the probe was
     * unprovable. A {@code null} probe (the ledger already has rows) keeps the neutral view.
     */
    private static MigrationTakeoverView takeoverView(MigrationContext context,
                                                      ExistingSchemaProbe probe) {
        if (probe == null) {
            return new MigrationTakeoverView(List.of(), context.isAllowExisting(), false);
        }
        return new MigrationTakeoverView(probe.getExistingTables(), context.isAllowExisting(),
                probe.isUnprovable());
    }

    /** One classification of one version key - the same classifier the plan command uses. */
    private MigrationPlanEntry classifyEntry(MigrationInfoResult info,
                                             MigrationValidationResult validation,
                                             MigrationLedgerSnapshot snapshot,
                                             DbMigrationModel migration, MigrationSelection selection,
                                             MigrationOutOfOrderPolicy policy) {
        String version = migration == null ? null : migration.getVersion();
        MigrationInfoEntry infoEntry = info.getEntry(version);
        boolean repeatable = migration != null
                && MigrationVersionComparator.isRepeatable(version);
        MigrationUnitDecision decision = MigrationUnitDecider.decide(
                snapshot.getHistory(version), migration, repeatable);
        List<MigrationChangePlan> changes = migration == null ? List.of()
                : MigrationChangePlanner.plan(migration, handlerRegistry);
        return MigrationPlanClassifier.classify(infoEntry, migration, selection, decision,
                snapshot, validation, policy, changes);
    }

    /** The loop-skip effects of the real migrate loop, without any write. */
    private void mirrorDryRunLoopSkip(DbMigrationModel migration, MigrationLedgerSnapshot snapshot,
                                      MigrationContext context, MigrationSelection selection,
                                      MigrationResult diagnostics) {
        MigrationDecisionReason reason = selection.getReason();
        if (reason == MigrationDecisionReason.BASELINE_TAKEOVER) {
            diagnostics.addBaselineSkippedVersion(migration.getVersion());
            return;
        }
        if (reason == MigrationDecisionReason.OUT_OF_ORDER_IGNORE) {
            diagnostics.addOutOfOrderSkippedVersion(migration.getVersion());
            return;
        }
        if (reason == MigrationDecisionReason.OUT_OF_ORDER_FAIL) {
            // defensive: the fail policy is already a blocking precheck (same as migrate)
            throw MigrationSelector.outOfOrderError(context);
        }
        // IGNORED / CONTEXT / LABEL / RUN_ON_NEVER: skipped, no diagnostic
    }

    /**
     * The read-only mirror of {@code migrateOne} for one selected migration (M10). It reuses
     * the D2 decision error arm, the {@code runOn=ALWAYS} replay gate, the precondition
     * evaluator and the guard evaluator of the real unit, records {@code wouldMarkRan} /
     * {@code wouldSkip} instead of writing and renders on demand. A unit failure (render
     * failure, guard CONFLICT) records the failure and stops the round only under
     * {@code failFast && failOnError}, exactly like the real unit.
     */
    private MigrationPlanEntry dryRunMigration(MigrationPlanEntry entry, DbMigrationModel migration,
                                               MigrationContext context,
                                               MigrationTransactionCoordinator coordinator,
                                               MigrationLedgerStore store,
                                               MigrationCommandSession session,
                                               MigrationUnitDecision decision,
                                               MigrationResult diagnostics,
                                               IMigrationRenderer previewRenderer,
                                               List<MigrationPreviewProblem> previewProblems,
                                               Set<String> tablesCreated, Set<String> tablesAltered) {
        String version = migration.getVersion();
        boolean repeatable = MigrationVersionComparator.isRepeatable(version);
        NopDbMigrationHistory row = store.loadHistory(version);

        // D2: the ERROR arm is the same typed failure the real unit throws (never a skip)
        if (decision.isError()) {
            handleUnitDecisionError(migration, context, row, repeatable, decision);
        }

        // D2: the SKIP arm executes nothing in the real run (plan D4 "SKIP → 该迁移不执行"):
        // the mirror renders no SQL for it, exactly like the plan command and like the
        // executed stream, so the three views stay element-wise consistent (WI14 exit)
        if (decision.isSkip()) {
            return entry.withChanges(skipDecisionStatements(entry, decision))
                    .withDryRunOutcome(true, false, MigrationEquivalenceDomain.IN, null);
        }

        // D2 read-only unit preparation: no seed row, no reset, no attempt allocation
        List<PreparedChange> prepared = prepareChanges(version, migration.getChangeset());
        boolean wouldSeedOrReset = row == null
                || decision.getReason() == MigrationDecisionReason.ROLLED_BACK_WOULD_RESET;

        // runOn=ALWAYS replay gate: the same read-only rejection as the real unit
        if (migration.getRunOn() == RunOnChange.ALWAYS) {
            requireReplayableForAlways(migration, prepared, coordinator);
        }

        // precondition mirror (D4): the real unit evaluates against the row it seeded, so
        // the context mirrors that would-be state; HALT stops the whole round
        String historyState = row == null ? LedgerStates.PENDING : row.getState();
        Integer attempt = row == null || row.getAttempt() == null ? 0 : row.getAttempt();
        PreconditionEvaluationResult preconditionOutcome = checkPreconditions(migration,
                newPreconditionEvaluationContext(migration, context, session, historyState, attempt));
        diagnostics.addDiagnostics(preconditionOutcome.getDiagnostics());
        boolean wouldMarkRan = false;
        if (!preconditionOutcome.isSatisfied()) {
            switch (preconditionOutcome.getAction()) {
                case HALT:
                    // failOnError / fail-fast can not cross a HALT (same as the real unit)
                    throw preconditionFailed(migration, preconditionOutcome.getBlockingFailure());
                case MARK_RAN:
                    // wouldMarkRan: no ledger write, no SQL, continue with the next migration
                    wouldMarkRan = true;
                    break;
                case WARN:
                case CONTINUE:
                    break;
                default:
                    throw new IllegalStateException(
                            "unclassified precondition action: " + preconditionOutcome.getAction());
            }
            if (wouldMarkRan) {
                return entry.withChanges(noStatements(entry)).withDryRunOutcome(false, true,
                        MigrationEquivalenceDomain.OUT, MigrationEquivalenceReason.STATE_DEPENDENT);
            }
        }

        // the equivalence classification of this migration must only see the schema state
        // the earlier migrations of this run created, never its own changes (plan D12)
        MigrationEquivalenceClassifier.Result equivalence = classifyEquivalence(migration,
                wouldSeedOrReset, prepared, tablesCreated, tablesAltered, parseMode(context));

        // WI18 Phase 4 (D5): the (a) projection time-point judgment is part of the unit,
        // so the dry-run mirrors its typed failure exactly like the real unit (same code)
        try {
            ProjectionPreflight.preflight(migration, context, tablesCreated);
        } catch (NopException failure) {
            recordDryRunUnitFailure(entry, migration, previewProblems, failure);
            if (context.isFailFast() && migration.isFailOnError()) {
                throw failure;
            }
            List<MigrationChangePlan> failed = new ArrayList<>();
            for (MigrationChangePlan changePlan : entry.getChanges()) {
                failed.add(changePlan.withPreview(false,
                        "unit failed: " + failure.getErrorCode(), List.of()));
            }
            return entry.withChanges(failed).withDryRunOutcome(false, false,
                    equivalence.getDomain(), equivalence.getReason());
        }

        // per-change guard mirror and on-demand rendering
        boolean wouldSkip = false;
        List<MigrationChangePlan> rendered = new ArrayList<>();
        boolean stopped = false;
        for (int i = 0; i < prepared.size(); i++) {
            PreparedChange pc = prepared.get(i);
            MigrationChangePlan changePlan = i < entry.getChanges().size()
                    ? entry.getChanges().get(i) : null;
            if (stopped) {
                rendered.add(changePlan == null ? null : changePlan.withPreview(false,
                        "not rendered: an earlier change of this migration failed", List.of()));
                continue;
            }
            if (changePlan != null && !changePlan.isPreviewable()) {
                rendered.add(changePlan);
                trackSchemaChange(pc.getChange(), tablesCreated, tablesAltered);
                continue;
            }
            GuardOutcome guard;
            try {
                guard = evaluateGuard(pc.getChange(), context, version, i);
            } catch (NopException failure) {
                // unit failure mirror: guard CONFLICT is a typed unit failure
                recordDryRunUnitFailure(entry, migration, previewProblems, failure);
                if (context.isFailFast() && migration.isFailOnError()) {
                    throw failure;
                }
                rendered.add(changePlan.withPreview(false,
                        "unit failed: " + failure.getErrorCode(), List.of()));
                stopped = true;
                continue;
            }
            if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
                // the effect already exists: the real unit skips the change (ALREADY_SATISFIED)
                wouldSkip = true;
                rendered.add(changePlan.withPreview(false,
                        "would skip: guard ALREADY_SATISFIED", List.of()));
                trackSchemaChange(pc.getChange(), tablesCreated, tablesAltered);
                continue;
            }
            if (pc.getChange() instanceof io.nop.db.migration.model.ScriptChange) {
                // WI23 D3/D8: the dry-run strategy of the script decides. SKIP (the
                // default) executes nothing and is reported; EXECUTE runs the body with
                // isDryRun=true inside the suspended dry-run scope and writes no ledger
                // row (a dry run never writes). M4(a): the compensate body never runs
                // under a dry run — a dry-run rollback resolves without executing.
                io.nop.db.migration.model.ScriptChange script =
                        (io.nop.db.migration.model.ScriptChange) pc.getChange();
                if (io.nop.db.migration.ScriptDryRun.effective(script.getDryRun())
                        == io.nop.db.migration.ScriptDryRun.SKIP) {
                    // WI23 D5: the script change stays plan-reportable even when its
                    // dry-run strategy skips: previewable=true with the explicit skip
                    // note and the body-carrying statement (never a NOT PREVIEWABLE
                    // marker, which remains the customChange/sql channel semantics).
                    rendered.add(changePlan.withPreview(true,
                            "script skips in dry-run (dryRun=skip)",
                            List.of(MigrationPreviewStatement.of(
                                    io.nop.db.migration.api.EscapeHatchStatement.script(script,
                                            version),
                                    version, i))));
                    trackSchemaChange(pc.getChange(), tablesCreated, tablesAltered);
                    continue;
                }
                try {
                    io.nop.db.migration.executor.ScriptChangeRunner.run(script, context,
                            context.getDialect(), version, true);
                } catch (Exception failure) {
                    // unit failure mirror: a script failure under dry-run stops this
                    // migration's changes like a render failure does
                    NopException typed = failure instanceof NopException
                            ? (NopException) failure
                            : new NopException(ERR_DB_MIGRATION_UNIT_FAILED, failure)
                            .param(ARG_VERSION, version);
                    recordDryRunUnitFailure(entry, migration, previewProblems, typed);
                    rendered.add(changePlan == null ? null
                            : changePlan.withPreview(false,
                            "script failed in dry-run: " + typed.getErrorCode(), List.of()));
                    if (context.isFailFast() && migration.isFailOnError()) {
                        throw typed;
                    }
                    stopped = true;
                    continue;
                }
            }
            if (previewRenderer != null) {
                try {
                    List<MigrationStatement> statements = previewRenderer.render(pc.getChange(),
                            version, i);
                    List<MigrationPreviewStatement> previews = new ArrayList<>(statements.size());
                    for (MigrationStatement statement : statements) {
                        previews.add(MigrationPreviewStatement.of(statement, version, i));
                    }
                    rendered.add(changePlan.withPreview(true, null, previews));
                } catch (NopException failure) {
                    // unit failure mirror: a render failure stops this migration's changes
                    recordDryRunUnitFailure(entry, migration, previewProblems, failure);
                    rendered.add(changePlan.withPreview(false,
                            "render failed: " + failure.getErrorCode(), List.of()));
                    if (context.isFailFast() && migration.isFailOnError()) {
                        throw failure;
                    }
                    stopped = true;
                    continue;
                }
            } else {
                rendered.add(changePlan);
            }
            trackSchemaChange(pc.getChange(), tablesCreated, tablesAltered);
        }

        return entry.withChanges(rendered).withDryRunOutcome(wouldSkip, wouldMarkRan,
                equivalence.getDomain(), equivalence.getReason());
    }

    /** Explicitly empties the statement lists of a would-MARK_RAN migration. */
    private List<MigrationChangePlan> noStatements(MigrationPlanEntry entry) {
        List<MigrationChangePlan> emptied = new ArrayList<>();
        for (MigrationChangePlan change : entry.getChanges()) {
            emptied.add(change.withPreview(false,
                    "would mark ran: the changeset is not rendered", List.of()));
        }
        return emptied;
    }

    /** Explicitly empties the statement lists of a unit-decision SKIP migration (plan D4). */
    private List<MigrationChangePlan> skipDecisionStatements(MigrationPlanEntry entry,
                                                             MigrationUnitDecision decision) {
        String note = "would skip: unit decision " + decision.getReason();
        List<MigrationChangePlan> emptied = new ArrayList<>();
        for (MigrationChangePlan change : entry.getChanges()) {
            emptied.add(change.withPreview(false, note, List.of()));
        }
        return emptied;
    }

    /** One structured preview problem per dry-run unit failure; nothing is swallowed. */
    private void recordDryRunUnitFailure(MigrationPlanEntry entry, DbMigrationModel migration,
                                         List<MigrationPreviewProblem> previewProblems,
                                         NopException failure) {
        previewProblems.add(new MigrationPreviewProblem(migration.getVersion(),
                entry.getChanges().isEmpty() ? null : entry.getChanges().get(0).getChangeId(),
                failure.getErrorCode(), failure.getMessage()));
    }

    /** The equivalence-domain classification of one selected migration (plan D12). */
    private MigrationEquivalenceClassifier.Result classifyEquivalence(DbMigrationModel migration,
                                                                      boolean wouldSeedOrReset,
                                                                      List<PreparedChange> prepared,
                                                                      Set<String> tablesCreated,
                                                                      Set<String> tablesAltered,
                                                                      MigrationParseMode parseMode) {
        List<MigrationEquivalenceClassifier.GuardedChange> guarded = new ArrayList<>();
        boolean projectionNeed = false;
        String version = migration.getVersion();
        for (int i = 0; i < prepared.size(); i++) {
            PreparedChange pc = prepared.get(i);
            if (MigrationEquivalenceClassifier.needsProjection(pc.getChange(), parseMode)) {
                projectionNeed = true;
            }
            IMigrationChangeHandler handler = handlerRegistry.get(pc.getChange().getType());
            if (handler == null || handler.getDeclarations() == null
                    || handler.getDeclarations().getGuardKind() != GuardKind.EXISTS) {
                continue;
            }
            String table = MigrationTableReferences.tableNameOf(pc.getChange());
            if (table != null && !table.isEmpty()) {
                guarded.add(new MigrationEquivalenceClassifier.GuardedChange(pc.getChange(), table));
            }
        }
        return MigrationEquivalenceClassifier.classify(wouldSeedOrReset,
                migration.getPreconditions(), guarded, tablesCreated, tablesAltered, projectionNeed);
    }

    /** The effective parse mode of the command context (the render seam's default). */
    private static MigrationParseMode parseMode(MigrationContext context) {
        return context.getParseMode() == null ? MigrationParseMode.STRICT : context.getParseMode();
    }

    /** Run-order schema bookkeeping for the equivalence classifier (plan D12 condition 3). */
    private static void trackSchemaChange(DbChangeModel change, Set<String> tablesCreated,
                                          Set<String> tablesAltered) {
        String table = MigrationTableReferences.tableNameOf(change);
        if (table == null || table.isEmpty()) {
            return;
        }
        String type = change.getType();
        if ("createTable".equals(type)) {
            tablesCreated.add(table);
        } else if ("renameTable".equals(type)) {
            tablesAltered.add(table);
            io.nop.db.migration.model.RenameTableChange rename = (io.nop.db.migration.model.RenameTableChange) change;
            if (rename.getNewTableName() != null) {
                tablesCreated.add(rename.getNewTableName());
            }
        } else if ("addColumn".equals(type) || "dropColumn".equals(type)
                || "alterColumn".equals(type) || "renameColumn".equals(type)) {
            tablesAltered.add(table);
        }
    }

    /**
     * The read-only structure / upgrade gate of the dry-run (plan D4/R2-M5): it runs before
     * the residue scan and distinguishes the two typed rejections. An upgrade marker in any
     * stage other than {@code DONE} is {@code LEDGER_UPGRADE_INCOMPLETE}; a general
     * structure mismatch (a v1 ledger without a marker) is {@code LEDGER_SCHEMA_MISMATCH}.
     * Both are read-only {@code inspect()} calls with zero preview and zero writes.
     */
    private void dryRunStructureGate(MigrationContext context) {
        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        String querySpace = context.getQuerySpace();
        MigrationLedgerModel ledgerModel = MigrationLedgerModel.load();
        if (jdbcTemplate.existsTable(querySpace, MigrationLedgerModel.MARKER_TABLE_NAME)) {
            NopDbMigrationLedgerUpgrade marker = new LedgerUpgradeMarkerStore(jdbcTemplate,
                    querySpace, ledgerModel).load();
            if (marker != null) {
                LedgerUpgradeStage stage = LedgerUpgradeStage.parse(marker.getStage());
                if (!stage.isDone()) {
                    throw new NopException(ERR_DB_MIGRATION_LEDGER_UPGRADE_INCOMPLETE)
                            .param(ARG_STAGE, stage.name())
                            .param(ARG_QUERY_SPACE, querySpace);
                }
            }
        }
        for (LedgerTableInspection inspection : new MigrationLedgerBootstrap(jdbcTemplate,
                querySpace, ledgerModel).inspect()) {
            if (inspection.isMismatch()) {
                throw new NopException(ERR_DB_MIGRATION_LEDGER_SCHEMA_MISMATCH)
                        .param(ARG_TABLE_NAME, inspection.getTableName())
                        .param(ARG_EXPECTED, inspection.getExpectedSummary(
                                (io.nop.orm.model.OrmEntityModel) ledgerModel
                                        .getEntityByTableName(inspection.getTableName())))
                        .param(ARG_ACTUAL, inspection.getActualSummary())
                        .param(ARG_QUERY_SPACE, querySpace);
            }
        }
    }

    /**
     * The read-only upgrade gate of a writing command (F5 step 2): an incomplete ledger
     * upgrade rejects the command before any ledger DDL, model scan or write; only
     * {@code upgrade-ledger} may continue it (design 04 §7.7).
     */
    protected void checkLedgerUpgradeGate(MigrationContext context) {
        MigrationLedgerUpgrade.checkNoIncompleteUpgrade(context.getJdbcTemplate(),
                context.getQuerySpace(), MigrationLedgerModel.load());
    }

    /**
     * The ledger bootstrap of a writing command (F5 step 5): it creates/heals the ledger and
     * rejects an incompatible one. A seam so the order skeleton stays observable.
     */
    protected void bootstrapLedger(MigrationHistoryManager historyManager, IDialect dialect) {
        historyManager.ensureHistoryTableExists(dialect);
    }

    /**
     * The read-only diagnostic command (design 04 §7.1/§8.5, plan D1/D2): it resolves the
     * migrations, reads the ledger snapshot and runs the single validate judge. It takes no
     * whole-command lock, bootstraps nothing and writes nothing, but it reads the primary
     * database in the effective querySpace (the same shape as {@link #planRollback}).
     */
    @Override
    public MigrationValidationResult validate(MigrationContext context) {
        IDialect dialect = resolveReadOnlyCommand(context);
        String querySpace = context.getQuerySpace();
        return ReadWriteHint.runWithPrimary(() -> QuerySpaceEnv.runWithQuerySpace(querySpace,
                () -> doValidate(context, dialect)));
    }

    /**
     * The validate body: everything here is read-only. The snapshot owns the ledger reads
     * (history, residual scan, structure inspection, upgrade marker) and the validator owns
     * the judgement; neither creates a table nor writes a row.
     */
    private MigrationValidationResult doValidate(MigrationContext context, IDialect dialect) {
        List<DbMigrationModel> resolved = resolveMigrations(context);
        return judge(context, dialect, resolved).validation;
    }

    /**
     * The read-only info command (design 04 §7.2, plan D4): it resolves the migrations,
     * reads the same resolved×ledger snapshot as {@link #validate} and derives the twelve
     * display states. It takes no whole-command lock, bootstraps nothing and writes nothing,
     * but reads the primary database in the effective querySpace.
     */
    @Override
    public MigrationInfoResult info(MigrationContext context) {
        resolveReadOnlyCommand(context);
        String querySpace = context.getQuerySpace();
        return ReadWriteHint.runWithPrimary(() -> QuerySpaceEnv.runWithQuerySpace(querySpace,
                () -> doInfo(context)));
    }

    private MigrationInfoResult doInfo(MigrationContext context) {
        List<DbMigrationModel> resolved = resolveMigrations(context);
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                context.getQuerySpace());
        MigrationLedgerSnapshot snapshot = newLedgerSnapshot(store, resolved, context);
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store);
        return MigrationInfoDeriver.derive(snapshot,
                new MigrationRepairActionClassifier(snapshot, recoveryGate, context));
    }

    /**
     * The read-only {@code plan} command (design 01 §5.2, plan D1): it resolves the
     * migrations, reads the resolved×ledger snapshot, runs the same single judge as
     * {@code validate}, derives the twelve info states and classifies every version key into
     * exactly one {@code {action, reason, executable}} triple.
     *
     * <p>It takes no whole-command lock (design 04 §8.5), bootstraps no ledger, writes no
     * row, executes no statement and captures no before-image. It reads the primary database
     * in the effective querySpace, exactly like {@link #validate} / {@link #info} /
     * {@link #planRollback}. The result is a snapshot: a writing command re-runs the same
     * judgement inside its lock and never treats it as an authorization.</p>
     */
    @Override
    public MigrationPlanResult plan(MigrationContext context) {
        IDialect dialect = resolveReadOnlyCommand(context);
        String querySpace = context.getQuerySpace();
        return ReadWriteHint.runWithPrimary(() -> QuerySpaceEnv.runWithQuerySpace(querySpace,
                () -> doPlan(context, dialect)));
    }

    private MigrationPlanResult doPlan(MigrationContext context, IDialect dialect) {
        List<DbMigrationModel> resolved = resolveMigrations(context);
        Judged judged = judge(context, dialect, resolved);
        MigrationLedgerSnapshot snapshot = judged.snapshot;
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                context.getQuerySpace());
        MigrationRepairActionClassifier repairActions = new MigrationRepairActionClassifier(
                snapshot, newRecoveryGate(store), context);
        MigrationInfoResult info = MigrationInfoDeriver.derive(snapshot, repairActions);
        MigrationOutOfOrderPolicy policy = context.getOutOfOrderPolicy();
        boolean sqlPreview = context.isSqlPreview();
        // rendering is on demand only: without --sql the plan stays a pure classification.
        // The preview uses the same renderer factory as the execution path (A9).
        IMigrationRenderer previewRenderer = sqlPreview ? newRenderer(context, dialect) : null;
        List<MigrationPreviewProblem> previewProblems = new ArrayList<>();
        // WI18 Phase 4 (D5): the entities the earlier migrations of this run create, the
        // same run-order bookkeeping the dry-run mirror keeps for the equivalence classifier
        Set<String> entitiesCreated = new HashSet<>();

        List<MigrationPlanEntry> entries = new ArrayList<>();
        for (MigrationInfoEntry infoEntry : info.getEntries()) {
            String version = infoEntry.getVersion();
            DbMigrationModel migration = snapshot.getResolvedOne(version);
            boolean repeatable = MigrationVersionComparator.isRepeatable(version);
            MigrationSelection selection = migration == null ? null
                    : MigrationSelector.select(migration, snapshot, context);
            MigrationUnitDecision decision = MigrationUnitDecider.decide(
                    snapshot.getHistory(version), migration, repeatable);
            List<MigrationChangePlan> changes = migration == null ? List.of()
                    : MigrationChangePlanner.plan(migration, handlerRegistry);
            MigrationPlanEntry entry = MigrationPlanClassifier.classify(infoEntry, migration, selection, decision,
                    snapshot, judged.validation, policy, changes);
            if (sqlPreview && entry.getAction() == MigrationPlanAction.EXECUTE
                    && entry.isExecutable()) {
                entry = previewWithProjectionPreflight(migration, entry, context, previewRenderer,
                        previewProblems, entitiesCreated);
            }
            ProjectionPreflight.collectCreatedTables(migration, entitiesCreated);
            entries.add(entry);
        }
        // plan takes no takeover probe (no lock, read-only snapshot only, D6): the view
        // reports the --allow-existing flag with an empty table list instead of inventing one
        return new MigrationPlanResult(context.getQuerySpace(), dialect.getName(), entries,
                MigrationPlanSummary.of(entries, policy, sqlPreview), judged.validation,
                previewProblems)
                .withBaselineVersion(snapshot.getEffectiveBaseline())
                .withTakeover(takeoverView(context, null));
    }

    /**
     * The on-demand SQL preview of one executable migration (plan D3). Every change is
     * rendered through the command renderer exactly once and converted to the ordered
     * preview statement model; a typed render failure is recorded as a problem, stops the
     * remaining changes of this migration and lets the other migrations continue.
     */
    private List<MigrationChangePlan> renderPreview(DbMigrationModel migration,
                                                    MigrationPlanEntry entry,
                                                    IMigrationRenderer renderer,
                                                    List<MigrationPreviewProblem> problems) {
        List<MigrationChangePlan> rendered = new ArrayList<>();
        boolean stopped = false;
        for (MigrationChangePlan change : entry.getChanges()) {
            if (stopped) {
                rendered.add(change.withPreview(false,
                        "not rendered: an earlier change of this migration failed", List.of()));
                continue;
            }
            if (!change.isPreviewable()) {
                rendered.add(change);
                continue;
            }
            DbChangeModel model = migration.getChangeset().get(change.getChangeOrder());
            try {
                List<MigrationStatement> statements = renderer.render(model,
                        migration.getVersion(), change.getChangeOrder());
                List<MigrationPreviewStatement> previews = new ArrayList<>(statements.size());
                for (MigrationStatement statement : statements) {
                    previews.add(MigrationPreviewStatement.of(statement,
                            migration.getVersion(), change.getChangeOrder()));
                }
                rendered.add(change.withPreview(true, null, previews));
            } catch (NopException e) {
                // the exception object is carried in full (class + message), so no detail is lost
                String note = "render failed: " + e;
                rendered.add(change.withPreview(false, note, List.of()));
                problems.add(new MigrationPreviewProblem(migration.getVersion(),
                        change.getChangeId(), e.getErrorCode(), note));
                stopped = true;
            }
        }
        return rendered;
    }

    /**
     * The plan --sql preview of one executable migration, prefixed by the WI18 Phase 4
     * (D5) projection time-point preflight: the same typed failure the real unit throws,
     * recorded as a preview problem (the plan command's unit-failure shape), so plan and
     * migrate reject an out-of-window EQL entity reference with the same error code.
     */
    private MigrationPlanEntry previewWithProjectionPreflight(DbMigrationModel migration,
                                                              MigrationPlanEntry entry,
                                                              MigrationContext context,
                                                              IMigrationRenderer previewRenderer,
                                                              List<MigrationPreviewProblem> previewProblems,
                                                              Set<String> entitiesCreated) {
        try {
            ProjectionPreflight.preflight(migration, context, entitiesCreated);
        } catch (NopException failure) {
            // the exception object is carried in full (class + message), so no detail is lost
            previewProblems.add(new MigrationPreviewProblem(migration.getVersion(),
                    entry.getChanges().isEmpty() ? null : entry.getChanges().get(0).getChangeId(),
                    failure.getErrorCode(), String.valueOf(failure)));
            List<MigrationChangePlan> blocked = new ArrayList<>();
            for (MigrationChangePlan changePlan : entry.getChanges()) {
                blocked.add(changePlan.withPreview(false,
                        "unit failed: " + failure.getErrorCode(), List.of()));
            }
            return entry.withChanges(blocked);
        }
        return entry.withChanges(renderPreview(migration, entry, previewRenderer, previewProblems));
    }

    /**
     * {@code baseline} command (plan D5, design 04 §7.3): writes one explicit baseline
     * history row at the given versioned key. It is a writing entry and holds the
     * whole-command lock. A version at or below the effective baseline is taken over by
     * {@code migrate} (never executed, never seeded), so this command is the auditable
     * takeover path of an existing database.
     *
     * <p>Before any write it passes the read-only upgrade gate and the read-only residue scan;
     * any residue ({@code RUNNING} / {@code ROLLING_BACK} / {@code DIRTY}) rejects the
     * command with the {@code MIGRATION_DIRTY} error (exit code 3). The target row must be a
     * pristine seed row ({@code PENDING}, {@code attempt=0}, no change row); the baseline only
     * moves forward and a raise above the current baseline needs {@code confirm}.</p>
     */
    @Override
    public MigrationResult baseline(String version, boolean confirm, MigrationContext context) {
        if (context == null) {
            throw new IllegalArgumentException("the migration context must not be null");
        }
        return withCommandLock("baseline", context,
                coordinator -> doBaseline(version, confirm, context, coordinator));
    }

    private MigrationResult doBaseline(String version, boolean confirm, MigrationContext context,
                                       MigrationTransactionCoordinator coordinator) {
        MigrationHistoryManager historyManager = newHistoryManager(context);
        IDialect dialect = coordinator.getDialect();

        // F6/M4: the read-only upgrade gate comes first; a usage-level version error is
        // rejected before any ledger DDL is created.
        checkLedgerUpgradeGate(context);
        String versionKey = version == null ? "" : version.trim();
        if (versionKey.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_BASELINE_VERSION_REQUIRED);
        }
        if (MigrationVersionComparator.isRepeatable(versionKey)) {
            throw baselineNotApplicable(versionKey, null, null,
                    "a repeatable migration always reruns: it has no baseline meaning");
        }

        // the model is optional for the row (the checksum stays empty without it), but a
        // broken migration set must fail like every other writing entry
        List<DbMigrationModel> migrations = resolveMigrations(context);
        DbMigrationModel migration = findMigration(migrations, versionKey);

        coordinator.runSuspended(() -> {
            bootstrapLedger(historyManager, dialect);
            return null;
        });
        MigrationLedgerStore store = historyManager.getLedgerStore();

        // the read-only residue scan runs on the bootstrapped (v2) ledger and before any
        // baseline write; any residue is the exit-code-3 MIGRATION_DIRTY error.
        MigrationCommandSession gateSession = newCommandSession(context, store);
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store, gateSession);
        MigrationRecoveryScan recoveryScan = coordinator.runSuspended(recoveryGate::scan);
        if (recoveryScan.hasResidues()) {
            throw recoveryGate.blockingError(recoveryScan);
        }

        MigrationResult result = new MigrationResult();
        coordinator.runSuspended(() -> {
            writeBaseline(store, context, versionKey, confirm, migration, result);
            return null;
        });
        return result;
    }

    /**
     * Writes the baseline row: a pristine seed row is conditionally moved
     * {@code PENDING -> MARKED_RAN} with {@code baseline=true} and {@code type=BASELINE}. The
     * seed shape is preserved (no APPLY attempt, no change row) and {@code fake} is never
     * written (a seed row keeps its {@code null}).
     */
    private void writeBaseline(MigrationLedgerStore store, MigrationContext context, String version,
                               boolean confirm, DbMigrationModel migration, MigrationResult result) {
        NopDbMigrationHistory row = store.loadHistory(version);
        if (row != null) {
            requirePristineBaselineRow(version, row, store.countChanges(version));
        }

        String currentBaseline = MigrationLedgerSnapshot.effectiveBaseline(
                store.loadAllHistory(), context.getBaselineVersion());
        if (currentBaseline != null) {
            int compared = MigrationVersionComparator.compareVersions(version, currentBaseline);
            if (compared < 0) {
                throw baselineNotApplicable(version, stateOf(row), attemptOf(row),
                        "the baseline only moves forward: the current baseline is "
                                + currentBaseline);
            }
            if (compared > 0 && !confirm) {
                throw new NopException(ERR_DB_MIGRATION_BASELINE_CONFIRMATION_REQUIRED)
                        .param(ARG_VERSION, version)
                        .param(ARG_BASELINE_VERSION, currentBaseline);
            }
        }
        requireNoAppliedMigrationBelow(store, version);

        if (row == null) {
            // every rejection is decided before the seed row exists: a rejected baseline
            // leaves the ledger untouched
            store.insertHistoryIfAbsent(newBaselineSeedRow(store, version, migration, context));
            row = store.loadHistory(version);
            if (row == null) {
                throw new NopException(ERR_DB_MIGRATION_HISTORY_QUERY_FAILED)
                        .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                        .param(ARG_QUERY_SPACE, context.getQuerySpace());
            }
            // a concurrent writer may have created the row in between: re-check it
            requirePristineBaselineRow(version, row, store.countChanges(version));
        }

        MigrationLockSession.checkBoundary();
        store.markBaseline(version, 0, baselineMetadata(migration, context));
        result.addRecord(newBaselineRecord(version, migration));
        // the BASELINE audit event (Appendix A #13): at the history row write, once per command
        emitAuditEvent(context, MigrationEventType.BASELINE, version, LedgerStates.MARKED_RAN,
                null, null);
        LOG.info("nop.db.migration.baseline-written: querySpace={}, version={}, state={}, "
                        + "previousBaseline={}, installedBy={}, modelResolved={}",
                context.getQuerySpace(), version, LedgerStates.MARKED_RAN, currentBaseline,
                context.getInstalledBy(), migration != null);
    }

    private static String stateOf(NopDbMigrationHistory row) {
        return row == null ? null : row.getState();
    }

    private static Integer attemptOf(NopDbMigrationHistory row) {
        return row == null ? null : row.getAttempt();
    }

    /**
     * The target row must be a pristine seed row: {@code PENDING}, attempt 0, no change row,
     * not already a baseline and not fake. Every other row is a typed rejection with zero
     * writes (plan D5).
     */
    private static void requirePristineBaselineRow(String version, NopDbMigrationHistory row,
                                                   int changeCount) {
        String state = row.getState();
        Integer attempt = row.getAttempt();
        if (Boolean.TRUE.equals(row.getBaseline())) {
            throw baselineNotApplicable(version, state, attempt,
                    "the version is already a baseline row");
        }
        if (Boolean.TRUE.equals(row.getFake())) {
            throw baselineNotApplicable(version, state, attempt,
                    "a fake row is execution evidence, not a baseline seed");
        }
        if (!LedgerStates.PENDING.equals(state)) {
            throw baselineNotApplicable(version, state, attempt,
                    "only a PENDING row can become a baseline row");
        }
        if (!Integer.valueOf(0).equals(attempt)) {
            throw baselineNotApplicable(version, state, attempt,
                    "the baseline requires the attempt-0 seed row (no APPLY attempt is allocated)");
        }
        if (changeCount > 0) {
            throw baselineNotApplicable(version, state, attempt,
                    "the version already has " + changeCount + " change row(s)");
        }
    }

    /** An applied non-baseline migration below the requested baseline would be a mismatch. */
    private static void requireNoAppliedMigrationBelow(MigrationLedgerStore store, String version) {
        for (NopDbMigrationHistory other : store.loadAllHistory()) {
            if (Boolean.TRUE.equals(other.getBaseline())
                    || !LedgerStates.isApplied(other.getState())) {
                continue;
            }
            if (MigrationVersionComparator.compareVersions(other.getVersion(), version) < 0) {
                throw baselineNotApplicable(version, other.getState(), other.getAttempt(),
                        "the applied migration " + other.getVersion()
                                + " is below the requested baseline; raise it only after "
                                + "repairing that row");
            }
        }
    }

    /**
     * The seed row of a baseline: same shape as the migrate seed row (attempt 0,
     * {@code attempt_kind=APPLY}, {@code apply_attempt=0}), with {@code baseline} and
     * {@code fake} left at their {@code null} default. The checksum is only written when the
     * model is resolved.
     */
    private NopDbMigrationHistory newBaselineSeedRow(MigrationLedgerStore store, String version,
                                                     DbMigrationModel migration,
                                                     MigrationContext context) {
        NopDbMigrationHistory row = store.getLedgerModel().newHistoryEntity();
        row.setVersion(version);
        row.setState(LedgerStates.PENDING);
        row.setAttempt(0);
        row.setAttemptKind(LedgerRunKind.APPLY.name());
        row.setApplyAttempt(0);
        row.setDescription(migration == null ? null : migration.getDescription());
        row.setType("VERSIONED");
        row.setScriptLocation(migration == null || migration.getLocation() == null
                ? null : migration.getLocation().getPath());
        if (migration != null) {
            String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
            row.setChecksum(calculateChecksum(checksumVersion, migration));
            row.setChecksumVersion(checksumVersion);
        }
        row.setInstalledBy(context.getInstalledBy());
        row.setInstalledOn(now());
        row.setCreateTime(now());
        row.setUpdateTime(now());
        return row;
    }

    /** The audit metadata written by the baseline update (never an attempt field). */
    private Map<String, Object> baselineMetadata(DbMigrationModel migration, MigrationContext context) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("installedBy", context.getInstalledBy());
        metadata.put("installedOn", now());
        if (migration != null) {
            metadata.put("description", migration.getDescription());
            metadata.put("scriptLocation", migration.getLocation() == null
                    ? null : migration.getLocation().getPath());
            String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
            metadata.put("checksum", calculateChecksum(checksumVersion, migration));
            metadata.put("checksumVersion", checksumVersion);
        }
        return metadata;
    }

    private MigrationRecord newBaselineRecord(String version, DbMigrationModel migration) {
        MigrationRecord record = new MigrationRecord();
        record.setVersion(version);
        record.setDescription(migration == null ? null : migration.getDescription());
        record.setType("VERSIONED");
        record.setState(LedgerStates.MARKED_RAN);
        record.setAttempt(0);
        record.setAttemptKind(LedgerRunKind.APPLY.name());
        record.setApplyAttempt(0);
        record.setExecutionTime(0L);
        if (migration != null) {
            String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
            record.setChecksum(calculateChecksum(checksumVersion, migration));
            record.setChecksumVersion(checksumVersion);
        }
        return record;
    }

    private static NopException baselineNotApplicable(String version, String state, Integer attempt,
                                                      String detail) {
        return new NopException(ERR_DB_MIGRATION_BASELINE_NOT_APPLICABLE)
                .param(ARG_VERSION, version)
                .param(ARG_DETAIL, detail)
                .param(ARG_STATE, state)
                .param(ARG_ATTEMPT, attempt);
    }

    /**
     * The common envelope of the read-only diagnostic commands (validate / info): it requires
     * a context with a JDBC seam, normalizes the querySpace in place and requires a dialect for
     * it. It takes no lock and performs no write.
     */
    private IDialect resolveReadOnlyCommand(MigrationContext context) {
        if (context == null) {
            throw new IllegalArgumentException("the migration context must not be null");
        }
        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        if (jdbcTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, context.getQuerySpace());
        }
        String querySpace = MigrationQuerySpaceOrder.normalize(context.getQuerySpace());
        context.setQuerySpace(querySpace);
        IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
        if (dialect == null) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, querySpace);
        }
        return dialect;
    }

    /**
     * The single judge of a command (plan D3/F2): it reads the resolved×ledger snapshot and
     * runs {@link MigrationValidator}. Both the read-only {@code validate} command and the
     * in-lock precheck of {@code migrate} call exactly this method, so there is no second
     * classification.
     */
    private Judged judge(MigrationContext context, IDialect dialect,
                         List<DbMigrationModel> resolvedMigrations) {
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                context.getQuerySpace());
        MigrationLedgerSnapshot snapshot = newLedgerSnapshot(store, resolvedMigrations, context);
        MigrationValidationResult validation = newValidator(context, dialect, snapshot,
                newRecoveryGate(store)).validate();
        return new Judged(snapshot, validation);
    }

    /**
     * The single snapshot construction of {@code migrate}, {@code validate} and {@code info}:
     * all three commands read the resolved×ledger pair through this seam, so the effective
     * baseline (explicit rows + the configured lower bound) is resolved by exactly one code
     * path. A recording subclass proves the wiring.
     */
    protected MigrationLedgerSnapshot newLedgerSnapshot(MigrationLedgerStore store,
                                                        List<DbMigrationModel> resolved,
                                                        MigrationContext context) {
        return MigrationLedgerSnapshot.read(store, resolved, context);
    }

    /**
     * Test seam and wiring point of the single judge: a recording subclass proves that both
     * commands construct the same validator instead of a second classifier.
     */
    protected MigrationValidator newValidator(MigrationContext context, IDialect dialect,
                                              MigrationLedgerSnapshot snapshot,
                                              MigrationRecoveryGate recoveryGate) {
        return new MigrationValidator(context, handlerRegistry,
                diagnosticsRenderer(newRenderer(context, dialect)),
                snapshot, context.getOutOfOrderPolicy(), recoveryGate);
    }

    /**
     * The renderer of the problem judgement: it renders for the <b>dialect capability</b>
     * check only. An execution-only probe (the test seam of {@code registerExecutor}) and an
     * unknown change type have no statement model, and a non-dialect render failure
     * (e.g. an EQL body the executor can not serve yet) is the typed failure of the
     * execution path, not a dialect problem: those are left to the execution path instead of
     * being re-classified or swallowed by the precheck. A dialect capability failure is
     * re-thrown so the judge reports {@code DIALECT_UNSUPPORTED}.
     */
    private IMigrationRenderer diagnosticsRenderer(IMigrationRenderer renderer) {
        return (change, version, changeOrder) -> {
            IMigrationChangeHandler handler = change == null ? null : handlerRegistry.get(change.getType());
            if (change != null && (handler == null || handler instanceof IExecutionOnlyProbe)) {
                return Collections.emptyList();
            }
            try {
                return renderer.render(change, version, changeOrder);
            } catch (NopException e) {
                if (!isDialectCapabilityError(e)) {
                    return Collections.emptyList();
                }
                throw e;
            }
        };
    }

    /**
     * The same dialect-capability codes the judge classifies: a render failure carrying one
     * of them is a {@code DIALECT_UNSUPPORTED} problem, everything else is not.
     */
    private static boolean isDialectCapabilityError(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException) {
                String code = ((NopException) current).getErrorCode();
                if (ERR_DB_MIGRATION_DIALECT_UNSUPPORTED.getErrorCode().equals(code)
                        || ERR_DB_MIGRATION_NO_SQL_FOR_DIALECT.getErrorCode().equals(code)
                        || ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT.getErrorCode().equals(code)) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /** One snapshot and its judgement, so the precheck classifies the same evidence it judged. */
    private static final class Judged {
        final MigrationLedgerSnapshot snapshot;
        final MigrationValidationResult validation;

        Judged(MigrationLedgerSnapshot snapshot, MigrationValidationResult validation) {
            this.snapshot = snapshot;
            this.validation = validation;
        }
    }

    /**
     * {@code upgrade-ledger} through the engine facade (D3/D10).
     *
     * <p>It performs the same querySpace normalization as {@link #migrate}, then runs the
     * upgrade in the normalized querySpace with the primary read/write hint. The lock is the
     * one already resolved by this engine ({@link #newLockFactory}); the upgrade command
     * acquires it itself around every stage, so the facade takes no additional outer lock
     * and never selects a second carrier.</p>
     */
    @Override
    public LedgerUpgradeResult upgradeLedger(LedgerUpgradeOptions options, MigrationContext context) {
        if (context == null) {
            throw new IllegalArgumentException("the migration context must not be null");
        }
        // same normalization as migrate: the lock resource name and every SQL target below
        // use this single effective value
        String querySpace = MigrationQuerySpaceOrder.normalize(context.getQuerySpace());
        context.setQuerySpace(querySpace);

        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        if (jdbcTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, querySpace);
        }
        IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
        if (dialect == null) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, querySpace);
        }

        MigrationLockFactory lockFactory = newLockFactory(context);
        // the ledger model comes from the VFS ORM model (/nop/db-migration/orm/app.orm.xml),
        // not from the ORM session entity metadata; the facade never switches that source
        MigrationLedgerUpgrade upgrade = new MigrationLedgerUpgrade(jdbcTemplate, querySpace,
                MigrationLedgerModel.load(), lockFactory);
        LedgerUpgradeOptions opts = options == null ? LedgerUpgradeOptions.defaults() : options;
        return ReadWriteHint.runWithPrimary(() -> QuerySpaceEnv.runWithQuerySpace(querySpace,
                () -> upgrade.upgrade(dialect, opts)));
    }

    private MigrationResult doMigrate(MigrationContext context, MigrationTransactionCoordinator coordinator,
                                      IMigrationRenderer renderer) {
        MigrationHistoryManager historyManager = newHistoryManager(context);
        IDialect dialect = coordinator.getDialect();

        // F5 step 2: the read-only upgrade gate runs before any ledger DDL, model scan or
        // write; only upgrade-ledger may continue an incomplete upgrade (design 04 §7.7).
        checkLedgerUpgradeGate(context);

        if (context.isFake()) {
            // D9/M5: the fake variant short-circuits here: after the lock, the upgrade gate,
            // the read-only residue check and the model/baseline/filter checks, and before
            // the WI7 recovery. It never runs the recovery, never writes DIRTY / finalizes a
            // residue and only writes the fake history row.
            return doMigrateFake(context, coordinator);
        }

        // F5 step 3: resolve the migrations before the bootstrap, so a model failure
        // outranks a bootstrap/structure failure. The P3 takeover probe is inserted
        // between this step and the bootstrap.
        List<DbMigrationModel> migrations = null;
        RuntimeException modelScanFailure = null;
        try {
            migrations = resolveMigrations(context);
        } catch (RuntimeException e) {
            modelScanFailure = e;
        }

        MigrationResult result = new MigrationResult();
        // F5 step 4 (plan Phase 3): the takeover probe samples the schema under the command
        // lock and before the ledger bootstrap. A model scan failure outranks it, so it only
        // runs on a usable migration set.
        if (modelScanFailure == null) {
            probeTakeover(historyManager.getLedgerStore(), context, migrations, result);
        }

        // F5 step 5: bootstrap is a database effect outside every unit, in its own
        // suspended scope (D9). The F5 exception keeps a model failure going through the
        // bootstrap and the residual scan; if the bootstrap also fails, the model failure
        // stays the primary error and the bootstrap failure is suppressed.
        try {
            coordinator.runSuspended(() -> {
                bootstrapLedger(historyManager, dialect);
                return null;
            });
        } catch (RuntimeException bootstrapFailure) {
            if (modelScanFailure == null) {
                throw bootstrapFailure;
            }
            modelScanFailure.addSuppressed(bootstrapFailure);
            throw modelScanFailure;
        }

        // F5 step 6 / D1 step 4: the residual scan runs under the command lock, after the
        // bootstrap/upgrade gate and before any migration is planned, attempted or
        // executed. It is read-only: it never creates the ledger and never writes DIRTY.
        MigrationLedgerStore store = historyManager.getLedgerStore();
        MigrationCommandSession session = newCommandSession(context, store);
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store, session);
        MigrationRecoveryScan recoveryScan = coordinator.runSuspended(recoveryGate::scan);

        if (recoveryScan.hasResidues()) {
            if (modelScanFailure != null) {
                // a read-only model scan failure never weakens the blocking conclusion (F2)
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
                    context, coordinator, recoveryGate, store, renderer, result, session));
            if (ended) {
                return result;
            }
        }

        if (modelScanFailure != null) {
            // no residue was found (or every residue was resolved) and the migration set is
            // still unusable: the deferred model failure is the command failure
            throw modelScanFailure;
        }

        // F5 step 7: the in-lock validate precheck re-runs the single judge. A blocking
        // problem stops the command with zero seed rows, zero DDL and zero business
        // statements; a non-blocking problem becomes a diagnostic of the result.
        MigrationLedgerSnapshot snapshot = precheck(context, dialect, migrations, result);

        // P4/D7: the same criterion as the judge, with the policy deciding the action.
        // The summary is always returned, so no policy is an invisible branch.
        MigrationOutOfOrderPolicy outOfOrderPolicy = context.getOutOfOrderPolicy();
        List<String> outOfOrderVersions = snapshot.getOutOfOrderVersions();
        result.setOutOfOrderPolicy(outOfOrderPolicy);
        result.setOutOfOrderVersions(outOfOrderVersions);
        if (!outOfOrderVersions.isEmpty()) {
            LOG.info("nop.db.migration.out-of-order: querySpace={}, policy={}, versions={}, maxApplied={}",
                    context.getQuerySpace(), outOfOrderPolicy.getToken(), outOfOrderVersions,
                    snapshot.getMaxAppliedVersion());
        }

        // WI18 Phase 4 (D5): the entities an earlier migration of this run creates, the
        // tablesCreated pattern of the dry-run bookkeeping, feeding the (a) projection
        // time-point judgment of prepareUnit
        Set<String> entitiesCreated = new HashSet<>();
        for (DbMigrationModel migration : migrations) {
            // the single selection (plan D1): plan, dry-run and this loop share it
            MigrationSelection selection = MigrationSelector.select(migration, snapshot, context);
            if (selection.isLoopSkip()) {
                MigrationDecisionReason reason = selection.getReason();
                if (reason == MigrationDecisionReason.BASELINE_TAKEOVER) {
                    result.addBaselineSkippedVersion(migration.getVersion());
                    LOG.info("nop.db.migration.baseline-skip: version={}, baseline={}",
                            migration.getVersion(), snapshot.getEffectiveBaseline());
                    continue;
                }
                if (reason == MigrationDecisionReason.OUT_OF_ORDER_IGNORE) {
                    // D7: ignore skips with zero ledger writes; the result lists the version
                    result.addOutOfOrderSkippedVersion(migration.getVersion());
                    LOG.info("nop.db.migration.out-of-order-skip: version={}, maxApplied={}",
                            migration.getVersion(), snapshot.getMaxAppliedVersion());
                    continue;
                }
                if (reason == MigrationDecisionReason.OUT_OF_ORDER_FAIL) {
                    // defensive: the fail policy is already a blocking precheck. Reaching
                    // the execution loop with a candidate must never execute silently.
                    throw MigrationSelector.outOfOrderError(context);
                }
                if (reason == MigrationDecisionReason.IGNORED
                        || reason == MigrationDecisionReason.CONTEXT
                        || reason == MigrationDecisionReason.LABEL
                        || reason == MigrationDecisionReason.RUN_ON_NEVER) {
                    continue;
                }
                throw new IllegalStateException("unexpected loop-skip reason: " + reason);
            }
            if (selection.getReason() == MigrationDecisionReason.OUT_OF_ORDER_EXECUTE) {
                // execute: run in file order; installedOn records the real order
                result.addOutOfOrderExecutedVersion(migration.getVersion());
                LOG.info("nop.db.migration.out-of-order-execute: version={}, maxApplied={}",
                        migration.getVersion(), snapshot.getMaxAppliedVersion());
            }
            migrateOne(migration, context, coordinator, historyManager, result, renderer, session,
                    selection, entitiesCreated);
        }

        return result;
    }

    // ------------------------------------------------------------------
    // fake (plan Phase 5: migrate --fake / rollback --fake, design 04 §7.6)
    // ------------------------------------------------------------------

    /**
     * {@code migrate --fake --version V} (plan D9, design 04 §7.6): it writes one
     * {@code SUCCEEDED+fake} history row and executes nothing.
     *
     * <p>Pipeline (M5): lock (already held) → upgrade gate (already checked) → bootstrap →
     * read-only residue check → resolve → baseline/filter/row checks → one conditional
     * update. It short-circuits before the recovery: a residue is rejected as-is (never
     * finalized or marked {@code DIRTY} by this command), and no change row is written.</p>
     */
    private MigrationResult doMigrateFake(MigrationContext context,
                                          MigrationTransactionCoordinator coordinator) {
        MigrationHistoryManager historyManager = newHistoryManager(context);
        IDialect dialect = coordinator.getDialect();
        String version = context.getFakeVersion();
        if (StringHelper.isBlank(version)) {
            // a usage-level error is rejected before any ledger DDL
            throw new NopException(ERR_DB_MIGRATION_FAKE_VERSION_REQUIRED);
        }
        version = version.trim();

        coordinator.runSuspended(() -> {
            bootstrapLedger(historyManager, dialect);
            return null;
        });
        MigrationLedgerStore store = historyManager.getLedgerStore();
        MigrationCommandSession session = newCommandSession(context, store);
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store, session);

        // M4/F8: any residue (RUNNING / ROLLING_BACK / DIRTY) rejects the fake variant; the
        // error is MIGRATION_DIRTY (exit code 3). The scan is read-only and runs before the
        // recovery of the normal migrate path, which is never entered here.
        MigrationRecoveryScan recoveryScan = coordinator.runSuspended(recoveryGate::scan);
        if (recoveryScan.hasResidues()) {
            throw recoveryGate.blockingError(recoveryScan);
        }

        List<DbMigrationModel> migrations = resolveMigrations(context);
        DbMigrationModel migration = findMigration(migrations, version);
        if (migration == null) {
            throw fakeNotApplicable("mark applied", version, null, null,
                    "no migration model is available for the version");
        }

        MigrationLedgerSnapshot snapshot = newLedgerSnapshot(store, migrations, context);
        requireFakeApplyTarget(migration, snapshot);

        MigrationResult result = new MigrationResult();
        coordinator.runSuspended(() -> {
            writeFakeApplied(store, migration, context, result);
            return null;
        });
        return result;
    }

    /**
     * The conflict matrix of {@code migrate --fake} on the resolved×ledger snapshot: a
     * repeatable, duplicated, filtered, at-or-below-baseline, baseline-row or already
     * applied version is a typed rejection before any write (plan D9).
     */
    private static void requireFakeApplyTarget(DbMigrationModel migration,
                                               MigrationLedgerSnapshot snapshot) {
        String version = migration.getVersion();
        if (MigrationVersionComparator.isRepeatable(version)) {
            throw fakeNotApplicable("mark applied", version, null, null,
                    "a repeatable migration always reruns: a fake marker has no stable meaning");
        }
        if (snapshot.getResolved(version).size() > 1) {
            throw fakeNotApplicable("mark applied", version, null, null,
                    snapshot.getResolved(version).size() + " migration models share the version");
        }
        if (snapshot.isFiltered(migration)) {
            throw fakeNotApplicable("mark applied", version, null, null,
                    "the migration is excluded by ignore / context / label / runOn and would never enter the plan");
        }
        String baseline = snapshot.getEffectiveBaseline();
        if (baseline != null
                && MigrationVersionComparator.compareVersions(version, baseline) <= 0) {
            throw fakeNotApplicable("mark applied", version, null, null,
                    "the version is at or below the effective baseline " + baseline
                            + ": it is taken over instead of faked");
        }
        NopDbMigrationHistory row = snapshot.getHistory(version);
        if (row == null) {
            return;
        }
        if (Boolean.TRUE.equals(row.getBaseline())) {
            throw fakeNotApplicable("mark applied", version, row.getState(), row.getAttempt(),
                    "the version already has a baseline row");
        }
        if (snapshot.isApplied(version)) {
            throw fakeNotApplicable("mark applied", version, row.getState(), row.getAttempt(),
                    "the version is already applied: fake only fills an unapplied version");
        }
        if (!LedgerStates.PENDING.equals(row.getState())) {
            throw fakeNotApplicable("mark applied", version, row.getState(), row.getAttempt(),
                    "only a PENDING row can be marked fake");
        }
    }

    /**
     * The single write of {@code migrate --fake}: a missing row is seeded as {@code PENDING},
     * then one conditional update performs {@code PENDING -> SUCCEEDED(fake)} and allocates
     * the APPLY attempt. There is no {@code RUNNING} window and no change row (plan D9).
     *
     * <p>Protected so a test can inject a concurrent ledger change between the read and the
     * conditional update: the zero-row update must be a typed conflict, never a retry.</p>
     */
    protected void writeFakeApplied(MigrationLedgerStore store, DbMigrationModel migration,
                                    MigrationContext context, MigrationResult result) {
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
        if (!LedgerStates.PENDING.equals(row.getState())) {
            throw fakeNotApplicable("mark applied", version, row.getState(), row.getAttempt(),
                    "only a PENDING row can be marked fake");
        }
        int expectedAttempt = requireAttempt(row);

        MigrationLockSession.checkBoundary();
        int attempt = markFakeApplied(store, version, expectedAttempt,
                fakeMetadata(migration, context));
        // the FAKE audit event of migrate --fake (Appendix A #14): at the conditional update
        emitAuditEvent(context, MigrationEventType.FAKE, version, LedgerStates.SUCCEEDED, 0L, null);

        MigrationRecord record = newRecord(migration, attempt, LedgerStates.SUCCEEDED, 0L, null);
        record.setFake(true);
        result.addRecord(record);
        LOG.info("nop.db.migration.fake-applied: querySpace={}, version={}, state={}, durationMs={}, "
                        + "attempt={}, type={}, installedBy={}, checksumVersion={}",
                context.getQuerySpace(), version, LedgerStates.SUCCEEDED, 0L, attempt,
                record.getType(), context.getInstalledBy(), record.getChecksumVersion());
    }

    /**
     * The fake-apply conditional update (test seam): a subclass can inject a concurrent
     * ledger change between the read and the update and prove that the zero-row update is a
     * typed conflict instead of a retry.
     */
    protected int markFakeApplied(MigrationLedgerStore store, String version, int expectedAttempt,
                                  Map<String, Object> metadata) {
        return store.markFakeApplied(version, expectedAttempt, metadata);
    }

    /** The audit metadata of the fake row: current checksum, type and install audit. */
    private Map<String, Object> fakeMetadata(DbMigrationModel migration, MigrationContext context) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("description", migration.getDescription());
        metadata.put("type", MigrationVersionComparator.isRepeatable(migration.getVersion())
                ? "REPEATABLE" : "VERSIONED");
        metadata.put("scriptLocation", migration.getLocation() == null
                ? null : migration.getLocation().getPath());
        String checksumVersion = MigrationChecksumAlgorithms.currentVersion();
        metadata.put("checksum", calculateChecksum(checksumVersion, migration));
        metadata.put("checksumVersion", checksumVersion);
        metadata.put("installedBy", context.getInstalledBy());
        metadata.put("installedOn", now());
        metadata.put("errorCode", null);
        metadata.put("errorMessage", null);
        return metadata;
    }

    private static NopException fakeNotApplicable(String action, String version, String state,
                                                  Integer attempt, String detail) {
        return new NopException(ERR_DB_MIGRATION_FAKE_NOT_APPLICABLE)
                .param(ARG_ACTION, action)
                .param(ARG_VERSION, version)
                .param(ARG_DETAIL, detail)
                .param(ARG_STATE, state)
                .param(ARG_ATTEMPT, attempt);
    }

    /**
     * The F14 blocking set of the in-lock precheck: only problems of pending/selected
     * versions and global ledger/state problems block. An ERROR that falls only on an
     * already applied version outside the selection set is a diagnostic: it still fails
     * {@code validate}, but it must not permanently block pending work.
     */
    private MigrationLedgerSnapshot precheck(MigrationContext context, IDialect dialect,
                                             List<DbMigrationModel> migrations, MigrationResult result) {
        Judged judged = precheckJudged(context, dialect, migrations, result);
        return judged.snapshot;
    }

    /**
     * The same in-lock precheck, returning the full judgement so the dry-run can build its
     * plan result from exactly the evidence the precheck judged.
     */
    private Judged precheckJudged(MigrationContext context, IDialect dialect,
                                  List<DbMigrationModel> migrations, MigrationResult result) {
        Judged judged = judge(context, dialect, migrations);
        result.setPrecheck(judged.validation);
        List<MigrationProblem> blocking = new ArrayList<>();
        for (MigrationProblem problem : judged.validation.getProblems()) {
            if (MigrationPlanClassifier.isBlocking(problem, judged.snapshot)) {
                blocking.add(problem);
            } else {
                result.addDiagnostic(toDiagnostic(problem));
            }
        }
        if (!blocking.isEmpty()) {
            throw blockingError(context, blocking);
        }
        return judged;
    }

    /**
     * The P3 takeover guard (plan D6, design 04 §7.3): when the ledger is absent or empty, a
     * schema that already contains a table the migrations reference is rejected unless
     * {@code --allow-existing} was given or a baseline row took the database over. The probe
     * is best effort (no table enumeration API): with nothing to probe it warns and continues,
     * because the residual risk is covered by the baseline path and the per-change guards.
     */
    private ExistingSchemaProbe probeTakeover(MigrationLedgerStore store, MigrationContext context,
                                              List<DbMigrationModel> migrations, MigrationResult result) {
        // the count reads no v2-only column: an incompatible v1 ledger is left to the
        // bootstrap's LEDGER_SCHEMA_MISMATCH instead of crashing on a v2 select
        if (store.countHistory() > 0) {
            // the ledger exists (a baseline row is a history row): nothing to take over
            return null;
        }
        ExistingSchemaProbe probe = ExistingSchemaProbe.probe(context.getJdbcTemplate(),
                context.getQuerySpace(), migrations);
        if (probe.hasExistingTables()) {
            if (context.isAllowExisting()) {
                LOG.warn("nop.db.migration.existing-schema-allowed: querySpace={}, tables={}",
                        context.getQuerySpace(), probe.getExistingTables());
                return probe;
            }
            throw new NopException(ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER)
                    .param(ARG_QUERY_SPACE, context.getQuerySpace())
                    .param(ARG_TABLES, probe.getExistingTables().toString());
        }
        if (probe.isUnprovable() && !migrations.isEmpty()) {
            String reason = "the existing-schema probe is unprovable: no resolved migration "
                    + "references a table (raw SQL / view-only / empty changesets), so an empty "
                    + "schema can not be proven; the baseline path and the per-change guards "
                    + "remain the safety net";
            LOG.warn("nop.db.migration.existing-schema-unprovable: querySpace={}, reason={}",
                    context.getQuerySpace(), reason);
            result.addDiagnostic(new MigrationDiagnostic(MigrationDiagnostic.Severity.WARN,
                    null, null, null, reason));
        }
        return probe;
    }

    private static MigrationDiagnostic toDiagnostic(MigrationProblem problem) {
        String message = problem.getMessage()
                + (problem.getDetail() == null ? "" : ": " + problem.getDetail());
        return new MigrationDiagnostic(problem.getCode(), MigrationDiagnostic.Severity.WARN,
                problem.getVersion(), message);
    }

    private static NopException blockingError(MigrationContext context,
                                              List<MigrationProblem> blocking) {
        List<String> codes = new ArrayList<>();
        for (MigrationProblem problem : blocking) {
            if (!codes.contains(problem.getCode().name())) {
                codes.add(problem.getCode().name());
            }
        }
        // the per-version detail (including OUT_OF_ORDER) stays in the validation result;
        // the command failure carries the aggregated problem codes
        return new NopException(ERR_DB_MIGRATION_VALIDATION_FAILED)
                .param(ARG_QUERY_SPACE, context.getQuerySpace())
                .param(ARG_PROBLEM_CODES, codes.toString());
    }

    /**
     * Resolves the migrations of one command: caller-provided models win, otherwise every
     * location is scanned with its own parse mode (D13) and the merged list is sorted.
     */
    List<DbMigrationModel> resolveMigrations(MigrationContext context) {
        List<DbMigrationModel> migrations;
        if (context.getMigrations() != null && !context.getMigrations().isEmpty()) {
            migrations = context.getMigrations();
        } else {
            migrations = new ArrayList<>();
            List<String> paths = context.getMigrationPaths();
            if (paths != null) {
                // group by location: one scan per location with the mode of that location
                for (String location : paths) {
                    migrations.addAll(scanner.scan(location, context.getParseModeForLocation(location)));
                }
            }
        }

        // never sort the caller's list in place: an immutable list (List.of)
        // would throw UnsupportedOperationException, and a mutable one must
        // not have its order mutated as a side effect
        migrations = new ArrayList<>(migrations);
        Collections.sort(migrations, MigrationVersionComparator.INSTANCE);
        // every command entry validates the models it is about to use with the one model
        // validator. Programmatic models bypass the scanner, so this is the only check for
        // them; an unknown precondition type is rejected here, before any seed row exists.
        for (DbMigrationModel migration : migrations) {
            validateModelForCommand(migration);
        }
        return migrations;
    }

    /**
     * The shared model entry of the commands: structural precondition validation plus the
     * checker registry check (an unknown type must fail before the ledger seed row).
     */
    private void validateModelForCommand(DbMigrationModel migration) {
        MigrationModelValidator.validate(migration);
        new PreconditionEvaluator(preconditionCheckers)
                .requireRegisteredCheckers(migration.getPreconditions(), migration.getVersion());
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
                                    IMigrationRenderer renderer, MigrationResult result,
                                    MigrationCommandSession session) {
        Map<String, DbMigrationModel> byVersion = new LinkedHashMap<>();
        for (DbMigrationModel migration : migrations) {
            byVersion.put(migration.getVersion(), migration);
        }
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            MigrationLockSession.checkBoundary();
            DbMigrationModel migration = byVersion.get(residue.getVersion());
            if (resolveResidue(residue, migration, context, coordinator, recoveryGate, store,
                    renderer, result, session) == RecoveryOutcome.END_COMMAND) {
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
                                           IMigrationRenderer renderer, MigrationResult result,
                                           MigrationCommandSession session) {
        long start = CoreMetrics.currentTimeMillis();
        while (true) {
            MigrationLockSession.checkBoundary();
            MigrationRecoveryDecision decision = classifyResidue(residue, migration, context, coordinator);
            LOG.info("nop.db.migration.recovery-decision: version={}, attempt={}, state={}, rule={}, "
                            + "verdict={}, action={}", residue.getVersion(), residue.getAttempt(),
                    residue.getState(), decision.getRule(), decision.getVerdict(), decision.getAction());
            switch (decision.getAction()) {
                case MARK_ALREADY_SATISFIED:
                    markAlreadySatisfied(residue, store);
                    break;
                case START_RESUME_UNIT:
                    runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                            renderer, 0, result, session);
                    return RecoveryOutcome.CONTINUE;
                case CONTINUE_NEXT_CHANGE:
                    runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                            renderer, residue.getAttemptChanges().size(), result, session);
                    return RecoveryOutcome.CONTINUE;
                case FINALIZE_APPLY_SUCCEEDED:
                    finalizeApplySucceeded(residue, migration, context, store, result, elapsed(start));
                    return RecoveryOutcome.CONTINUE;
                case FINALIZE_ROLLBACK_ROLLED_BACK:
                    finalizeRollbackRolledBack(residue, migration, store, result, context, elapsed(start));
                    return RecoveryOutcome.END_COMMAND;
                case MARK_APPLY_DIRTY:
                case MARK_ROLLBACK_DIRTY:
                    throw markDirty(residue, decision, context, recoveryGate, store, elapsed(start));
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
        LOG.info("nop.db.migration.recovery-already-satisfied: version={}, attempt={}, changeId={}",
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
                               IMigrationRenderer renderer, int fromIndex, MigrationResult result,
                               MigrationCommandSession session) {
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
            emitMigrationEvent(context, MigrationEventType.MIGRATION_DIRTY, version,
                    residue.getState(), LedgerStates.DIRTY, elapsed(start), errorCode(modelFailure));
            throw resumeUnitFailed(residue, null, modelFailure, recoveryGate);
        }

        try {
            // D12: the resume unit keeps a fail-closed re-check. A half-completed migration
            // never lets CONTINUE / WARN / MARK_RAN skip or mask a precondition; any
            // unsatisfied node is HALT and leaves the history row DIRTY (F10).
            checkPreconditionsFailClosed(migration, newPreconditionEvaluationContext(
                    migration, context, session, residue.getState(), attempt));
        } catch (RuntimeException preconditionFailure) {
            if (MigrationLockSession.isLockLost(preconditionFailure)) {
                throw NopException.adapt(preconditionFailure);
            }
            MigrationLockSession.checkBoundary();
            store.finishApply(version, attempt, LedgerStates.DIRTY, elapsed(start),
                    errorCode(preconditionFailure), errorMessage(preconditionFailure));
            emitMigrationEvent(context, MigrationEventType.MIGRATION_DIRTY, version,
                    residue.getState(), LedgerStates.DIRTY, elapsed(start),
                    errorCode(preconditionFailure));
            if (preconditionFailure instanceof NopException
                    && ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE.getErrorCode()
                            .equals(((NopException) preconditionFailure).getErrorCode())) {
                // D4/D12: the specific rejection stays the command error after the row was
                // fail-closed to DIRTY; it is not hidden behind the generic DIRTY wrapper.
                NopException rejected = (NopException) preconditionFailure;
                rejected.param(ARG_REPAIR_OPTIONS, recoveryGate.ledgerOptions(residue).toParam());
                throw rejected;
            }
            throw resumeUnitFailed(residue, null, preconditionFailure, recoveryGate);
        }

        int startIndex = Math.min(fromIndex, prepared.size());
        for (int i = startIndex; i < prepared.size(); i++) {
            MigrationLockSession.checkBoundary();
            PreparedChange pc = prepared.get(i);
            NopDbMigrationChange changeRow = newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            emitChangeEvent(context, MigrationEventType.CHANGE_STARTED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), "-", LedgerStates.RUNNING,
                    null, null);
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
                captureBeforeImage(session, store, changeRow, pc.getChange(), version, i, context);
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
                emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version,
                        changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                        LedgerStates.FAILED, changeTime, errorCode(failure));
                insertSkipped(store, version, attempt, attempt, LedgerRunKind.APPLY, prepared, i + 1);
                MigrationLockSession.checkBoundary();
                store.finishApply(version, attempt, LedgerStates.DIRTY, elapsed(start),
                        errorCode(failure), errorMessage(failure));
                emitMigrationEvent(context, MigrationEventType.MIGRATION_DIRTY, version,
                        residue.getState(), LedgerStates.DIRTY, elapsed(start), errorCode(failure));
                throw resumeUnitFailed(residue, pc, failure, recoveryGate);
            }
            coordinator.assertQuerySpaceIdentity();
            MigrationLockSession.checkBoundary();
            captureSourceEvidence(store, changeRow, pc.getChange(), context);
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
            emitChangeEvent(context, MigrationEventType.CHANGE_SUCCEEDED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                    LedgerStates.SUCCEEDED, CoreMetrics.currentTimeMillis() - changeStart, null);
        }

        MigrationLockSession.checkBoundary();
        long executionTime = elapsed(start);
        store.finishApply(version, attempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        emitMigrationEvent(context, MigrationEventType.MIGRATION_SUCCEEDED, version,
                LedgerStates.RUNNING, LedgerStates.SUCCEEDED, executionTime, null);
        result.addRecord(newRecord(migration, attempt, LedgerStates.SUCCEEDED, executionTime, null));
        LOG.info("nop.db.migration.recovery-resume-succeeded: querySpace={}, version={}, state={}, "
                        + "durationMs={}, attempt={}, from={}",
                context.getQuerySpace(), version, LedgerStates.SUCCEEDED, executionTime,
                attempt, startIndex);
    }

    /**
     * R12: the attempt is provably complete, only the history commit point is missing. The row is
     * conditionally moved {@code RUNNING -> SUCCEEDED} with the attempt as fencing predicate.
     */
    private void finalizeApplySucceeded(MigrationLedgerResidue residue, DbMigrationModel migration,
                                        MigrationContext context, MigrationLedgerStore store,
                                        MigrationResult result, long executionTime) {
        int attempt = requireAttempt(residue.getHistory());
        MigrationLockSession.checkBoundary();
        store.finishApply(residue.getVersion(), attempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        emitMigrationEvent(context, MigrationEventType.MIGRATION_SUCCEEDED, residue.getVersion(),
                LedgerStates.RUNNING, LedgerStates.SUCCEEDED, executionTime, null);
        LOG.info("nop.db.migration.recovery-finalized-succeeded: querySpace={}, version={}, "
                        + "state={}, durationMs={}, attempt={}",
                context.getQuerySpace(), residue.getVersion(), LedgerStates.SUCCEEDED,
                executionTime, attempt);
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
        // the ROLLBACK audit event (Appendix A #11): replaces MIGRATION_* on the rollback path
        emitAuditEvent(context, MigrationEventType.ROLLBACK, residue.getVersion(),
                LedgerStates.ROLLED_BACK, executionTime, null);
        LOG.info("nop.db.migration.recovery-finalized-rolled-back: querySpace={}, version={}, "
                        + "state={}, durationMs={}, attempt={}, applyAttempt={}",
                context.getQuerySpace(), residue.getVersion(), LedgerStates.ROLLED_BACK,
                executionTime, attempt, forwardAttempt);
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
                                   MigrationContext context, MigrationRecoveryGate recoveryGate,
                                   MigrationLedgerStore store, long executionTime) {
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
        emitMigrationEvent(context, MigrationEventType.MIGRATION_DIRTY, residue.getVersion(),
                residue.getState(), LedgerStates.DIRTY, executionTime,
                ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode());
        LOG.warn("nop.db.migration.recovery-dirty: querySpace={}, version={}, state={}, "
                        + "durationMs={}, errorCode={}, attempt={}, previousState={}, rule={}, "
                        + "verdict={}, detail={}", context.getQuerySpace(), residue.getVersion(),
                LedgerStates.DIRTY, executionTime,
                ERR_DB_MIGRATION_MIGRATION_DIRTY.getErrorCode(), attempt, residue.getState(),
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
                            IMigrationRenderer renderer, MigrationCommandSession session,
                            MigrationSelection selection, Set<String> entitiesCreated) {
        // D6: change boundary - a lost command lease aborts before any ledger write
        MigrationLockSession.checkBoundary();
        MigrationLedgerStore store = historyManager.getLedgerStore();
        boolean repeatable = MigrationVersionComparator.isRepeatable(migration.getVersion());

        UnitPreparation preparation = coordinator.runSuspended(
                () -> prepareUnit(migration, context, store, repeatable,
                        selection == null ? null : selection.getDecision(), entitiesCreated));
        if (preparation == null) {
            // applied version under runOn=ALWAYS still returns early: the runtime
            // re-execution semantics belong to the recovery work item (F5)
            return;
        }

        // D12: preconditions are evaluated exactly once per attempt, after the PENDING seed
        // row exists and before beginApply allocates an attempt. HALT therefore leaves the
        // history row untouched (PENDING at attempt 0, or the prior SUCCEEDED of a repeatable
        // re-run) and stops the whole command regardless of failOnError / fail-fast.
        PreconditionEvaluationResult preconditionOutcome = checkPreconditions(migration,
                newPreconditionEvaluationContext(migration, context, session,
                        preparation.row.getState(), preparation.expectedAttempt));
        if (applyPreconditionOutcome(migration, result, preconditionOutcome, store, preparation)) {
            // MARK_RAN: the MARKED_RAN history row is written, the changeset is skipped
            return;
        }

        if (migration.getRunOn() == RunOnChange.ALWAYS) {
            requireReplayableForAlways(migration, preparation.prepared, coordinator);
        }

        if (coordinator.isDdlTransactionSupported()) {
            runTransactionalUnit(migration, context, coordinator, store, result, preparation, renderer,
                    session);
        } else {
            runNonTransactionalUnit(migration, context, coordinator, store, result, preparation, renderer,
                    session);
        }
    }

    /**
     * Plan-time {@code runOn=ALWAYS} gate (D6/R4): a non-replayable change is
     * rejected before any attempt is allocated and before any change row is
     * written. It runs after the applied early-return, so an already applied
     * version keeps its current (pinned) behavior.
     */
    private void requireReplayableForAlways(DbMigrationModel migration, List<PreparedChange> prepared,
                                            MigrationTransactionCoordinator coordinator) {
        boolean ddlTransactionSupported = coordinator.isDdlTransactionSupported();
        for (int i = 0; i < prepared.size(); i++) {
            PreparedChange pc = prepared.get(i);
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
                                        MigrationLedgerStore store, boolean repeatable,
                                        MigrationUnitDecision decision, Set<String> entitiesCreated) {
        String version = migration.getVersion();

        NopDbMigrationHistory row = store.loadHistory(version);
        if (decision == null) {
            decision = MigrationUnitDecider.decide(row, migration, repeatable);
        }
        switch (decision.getKind()) {
            case EXECUTE:
                if (row == null) {
                    // the real unit seeds the PENDING row; a preview only reports it
                    store.insertHistoryIfAbsent(newPendingRow(store, migration, context));
                    row = loadHistoryOrFail(store, version, context);
                }
                if (decision.getReason() == MigrationDecisionReason.ROLLED_BACK_WOULD_RESET) {
                    // the real unit resets the rolled-back row before it runs again
                    store.resetToPending(version, requireAttempt(row));
                    row = loadHistoryOrFail(store, version, context);
                }
                return newUnitPreparation(migration, context, row, repeatable, entitiesCreated);
            case SKIP:
                if (decision.getReason() == MigrationDecisionReason.LEGACY_CHECKSUM_NOT_COMPARED) {
                    // D8: a legacy checksum was computed over the pre-v2 model
                    // serialization and can not be reproduced. Warn and continue
                    // without comparing; never fall back to another algorithm.
                    warnLegacyChecksum(version, row.getChecksumVersion());
                } else if (decision.getReason() == MigrationDecisionReason.MARKED_RAN) {
                    // D4: a MARKED_RAN row is applied but was never executed. Its checksum is
                    // not execution evidence: a changed file must not block later migrations.
                    LOG.info("nop.db.migration.marked-ran-checksum-skipped: version={}, checksumVersion={}",
                            version, row.getChecksumVersion());
                }
                return null;
            case ERROR:
            default:
                return handleUnitDecisionError(migration, context, row, repeatable, decision);
        }
    }

    private NopDbMigrationHistory loadHistoryOrFail(MigrationLedgerStore store, String version,
                                                    MigrationContext context) {
        NopDbMigrationHistory row = store.loadHistory(version);
        if (row == null) {
            throw new NopException(ERR_DB_MIGRATION_HISTORY_QUERY_FAILED)
                    .param(ARG_TABLE_NAME, MigrationLedgerModel.HISTORY_TABLE_NAME)
                    .param(ARG_QUERY_SPACE, context.getQuerySpace());
        }
        return row;
    }

    /**
     * The error arm of the full unit decision. It reproduces the typed failures the unit
     * already had (same error codes, same parameters), so the shared decision never weakens
     * {@code migrate}; the checksum mismatch stays a hard failure unless the context
     * explicitly disabled the checksum validation.
     */
    private UnitPreparation handleUnitDecisionError(DbMigrationModel migration,
                                                    MigrationContext context,
                                                    NopDbMigrationHistory row, boolean repeatable,
                                                    MigrationUnitDecision decision) {
        String version = migration.getVersion();
        ErrorCode code = decision.getErrorCode();
        if (code == ERR_DB_MIGRATION_CHECKSUM_MISMATCH) {
            if (!context.isValidateChecksum()) {
                return null;
            }
            throw new NopException(ERR_DB_MIGRATION_CHECKSUM_MISMATCH)
                    .param(ARG_VERSION, version)
                    .param(ARG_CHECKSUM_VERSION, row.getChecksumVersion())
                    .param(ARG_EXPECTED_CHECKSUM, row.getChecksum())
                    .param(ARG_CHECKSUM, calculateChecksum(row.getChecksumVersion(), migration));
        }
        if (code == ERR_DB_MIGRATION_UNSUPPORTED_CHECKSUM_VERSION) {
            // the registry throws the typed error for an unregistered version
            calculateChecksum(row.getChecksumVersion(), migration);
            throw new IllegalStateException("the checksum version must be registered: "
                    + row.getChecksumVersion());
        }
        if (code == ERR_DB_MIGRATION_CONCURRENT_MODIFICATION) {
            if (LedgerStates.ROLLING_BACK.equals(row.getState())) {
                // the state machine classifies the edge first (it may be INVALID)
                LedgerStateMachine.requireHistoryTransition(version, row.getState(),
                        LedgerStates.RUNNING, repeatable);
            }
            throw concurrentModification(version, LedgerStates.PENDING, requireAttempt(row),
                    row.getState(), row.getAttempt());
        }
        if (code == ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION) {
            // FAILED / DIRTY repair edges are UNSUPPORTED (typed error), never a silent skip
            LedgerStateMachine.requireHistoryTransition(version, row.getState(),
                    LedgerStates.RUNNING, repeatable);
            throw concurrentModification(version, LedgerStates.PENDING, requireAttempt(row),
                    row.getState(), row.getAttempt());
        }
        throw new NopException(code).param(ARG_VERSION, version);
    }

    /**
     * Observability seam for the D8 legacy-checksum skip: the warning is the
     * only signal that a stored checksum is no longer protected, so tests
     * override this method to assert it was emitted.
     */
    protected void warnLegacyChecksum(String version, String checksumVersion) {
        LOG.warn("nop.db.migration.legacy-checksum: version={}, checksumVersion={}, "
                + "stored checksum is not compared",
            version, checksumVersion);
    }

    /**
     * Fixes the unit plan before any attempt is allocated: a model-level error (duplicate
     * change id, unregistered checksum version) can not leave a half-started attempt behind.
     */
    private UnitPreparation newUnitPreparation(DbMigrationModel migration, MigrationContext context,
                                               NopDbMigrationHistory row, boolean repeatable,
                                               Set<String> entitiesCreated) {
        String version = migration.getVersion();
        // D6: entity/column resolution of eqlCheck happens at plan time, against the
        // command's ORM model, before the changeset executes (never a runtime false).
        EqlCheckChecker.preflight(migration.getPreconditions(), context, version);
        // WI18 Phase 4 (D5): the (a) projection time-point judgment of the three EQL
        // paths runs at plan time too - before any attempt is allocated, never at
        // execution time (the same typed failure the dry-run mirrors)
        ProjectionPreflight.preflight(migration, context, entitiesCreated);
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
                                         UnitPreparation preparation, IMigrationRenderer renderer,
                                         MigrationCommandSession session) {
        String version = migration.getVersion();
        coordinator.runSuspended(() -> {
            MigrationLockSession.checkBoundary();
            int attempt = store.beginApply(version, preparation.row.getState(),
                    preparation.expectedAttempt, preparation.repeatable, preparation.metadata);
            // MIGRATION_STARTED (Appendix A #3): at the beginApply success point
            emitMigrationEvent(context, MigrationEventType.MIGRATION_STARTED, version,
                    preparation.row.getState(), LedgerStates.RUNNING, null, null);
            executeApply(migration, context, coordinator, store, result, attempt, preparation.prepared,
                    renderer, session);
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
                                      UnitPreparation preparation, IMigrationRenderer renderer,
                                      MigrationCommandSession session) {
        String version = migration.getVersion();
        boolean[] began = {false};
        boolean[] completed = {false};
        int[] attempt = {0};
        List<MigrationEvent> deferredSuccessEvents = new ArrayList<>();
        long start = CoreMetrics.currentTimeMillis();
        try {
            long executionTime = coordinator.runUnit(version, () -> {
                MigrationLockSession.checkBoundary();
                attempt[0] = store.beginApply(version, preparation.row.getState(),
                        preparation.expectedAttempt, preparation.repeatable, preparation.metadata);
                began[0] = true;
                // MIGRATION_STARTED (Appendix A #3): at the beginApply success point
                emitMigrationEvent(context, MigrationEventType.MIGRATION_STARTED, version,
                        preparation.row.getState(), LedgerStates.RUNNING, null, null);
                long unitStart = CoreMetrics.currentTimeMillis();
                applyChangesInUnit(migration, context, coordinator, store, version, attempt[0],
                        preparation.prepared, renderer, session, deferredSuccessEvents);
                MigrationLockSession.checkBoundary();
                long unitExecutionTime = CoreMetrics.currentTimeMillis() - unitStart;
                store.finishApply(version, attempt[0], LedgerStates.SUCCEEDED, unitExecutionTime, null, null);
                completed[0] = true;
                return unitExecutionTime;
            });
            // The unit has committed: only now are success events whose metrics count
            // finished rows observable. A rolled-back unit discards them and never claims them.
            for (MigrationEvent event : deferredSuccessEvents) {
                publishEvent(event);
            }
            deferredSuccessEvents.clear();
            result.addRecord(newRecord(migration, attempt[0], LedgerStates.SUCCEEDED, executionTime, null));
            // the terminal dispatch seam (Appendix A #4): post-commit SUCCEEDED edge, once
            emitMigrationEvent(context, MigrationEventType.MIGRATION_SUCCEEDED, version,
                    LedgerStates.RUNNING, LedgerStates.SUCCEEDED, executionTime, null);
        } catch (RuntimeException | Error failure) {
            deferredSuccessEvents.clear();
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
                                    List<PreparedChange> prepared, IMigrationRenderer renderer,
                                    MigrationCommandSession session,
                                    List<MigrationEvent> deferredSuccessEvents) {
        for (int i = 0; i < prepared.size(); i++) {
            // D6: boundary before the change's intent row and its DDL
            MigrationLockSession.checkBoundary();
            PreparedChange pc = prepared.get(i);
            NopDbMigrationChange changeRow = newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            emitChangeEvent(context, MigrationEventType.CHANGE_STARTED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), "-", LedgerStates.RUNNING,
                    null, null);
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
            captureBeforeImage(session, store, changeRow, pc.getChange(), version, i, context);
            executeChange(pc.getChange(), context, renderer, version, i);
            // D5/M4: a change must not remap the dynamic querySpace: the result row would
            // otherwise be written to another database
            coordinator.assertQuerySpaceIdentity();
            // D6: a lease lost during the change is detected before its result is recorded
            MigrationLockSession.checkBoundary();
            captureSourceEvidence(store, changeRow, pc.getChange(), context);
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
            emitChangeEvent(context, MigrationEventType.CHANGE_SUCCEEDED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                    LedgerStates.SUCCEEDED, CoreMetrics.currentTimeMillis() - changeStart, null,
                    deferredSuccessEvents);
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
                // MIGRATION_STARTED (Appendix A #3): the record unit's own RUNNING edge
                emitMigrationEvent(context, MigrationEventType.MIGRATION_STARTED, version,
                        LedgerStates.PENDING, LedgerStates.RUNNING, null, null);
                if (failedChange != null) {
                    recordFailedChange(context, store, version, attempt, failedChange, failure);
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
        // the terminal dispatch seam (Appendix A #5): the transaction path's FAILED summary
        emitMigrationEvent(context, MigrationEventType.MIGRATION_FAILED, version,
                LedgerStates.RUNNING, LedgerStates.FAILED, executionTime, errorCode(failure));
    }

    private void recordFailedChange(MigrationContext context, MigrationLedgerStore store,
                                    String version, int attempt, FailedChange failedChange,
                                    Throwable failure) {
        NopDbMigrationChange row = newChangeRow(store, version, attempt, attempt, LedgerRunKind.APPLY,
                failedChange.changeOrder, failedChange.preparedChange, LedgerStates.RUNNING);
        store.insertChange(row);
        emitChangeEvent(context, MigrationEventType.CHANGE_STARTED, version, row.getChangeId(),
                row.getChangeType(), "-", LedgerStates.RUNNING, null, null);
        store.finishChange(row, LedgerStates.FAILED, 0L, errorCode(failure), errorMessage(failure));
        emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version, row.getChangeId(),
                row.getChangeType(), LedgerStates.RUNNING, LedgerStates.FAILED, 0L,
                errorCode(failure));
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
                              IMigrationRenderer renderer, MigrationCommandSession session) {
        String version = migration.getVersion();
        long start = CoreMetrics.currentTimeMillis();
        int succeeded = 0;
        Exception failure = null;
        boolean postExecutionEvidenceFailure = false;

        MigrationLockSession.checkBoundary();
        for (int i = 0; i < prepared.size(); i++) {
            // D6: boundary before the change's intent row and its DDL
            MigrationLockSession.checkBoundary();
            PreparedChange pc = prepared.get(i);
            NopDbMigrationChange changeRow = newChangeRow(store, version, attempt, attempt,
                    LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            emitChangeEvent(context, MigrationEventType.CHANGE_STARTED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), "-", LedgerStates.RUNNING,
                    null, null);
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
                captureBeforeImage(session, store, changeRow, pc.getChange(), version, i, context);
                executeChange(pc.getChange(), context, renderer, version, i);
            } catch (Exception e) {
                if (MigrationLockSession.isLockLost(e)) {
                    // blocking: no result row, no skip marking, no failFast/failOnError skip
                    throw NopException.adapt(e);
                }
                store.finishChange(changeRow, LedgerStates.FAILED,
                        CoreMetrics.currentTimeMillis() - changeStart, errorCode(e), errorMessage(e));
                emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version,
                        changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                        LedgerStates.FAILED, CoreMetrics.currentTimeMillis() - changeStart,
                        errorCode(e));
                insertSkipped(store, version, attempt, attempt, LedgerRunKind.APPLY, prepared, i + 1);
                failure = e;
                break;
            }
            // D5/M4: a change must not remap the dynamic querySpace
            coordinator.assertQuerySpaceIdentity();
            // D6: a lease lost during the change is detected before its result is recorded
            MigrationLockSession.checkBoundary();
            try {
                captureSourceEvidence(store, changeRow, pc.getChange(), context);
            } catch (Exception e) {
                if (MigrationLockSession.isLockLost(e)) {
                    throw NopException.adapt(e);
                }
                // The data effect is already committed. A best-effort FAILED marker keeps
                // the attempt visible, and FailureDisposition forces DIRTY below: never
                // a clean FAILED and never silently RUNNING for a recorded result.
                try {
                    store.finishChange(changeRow, LedgerStates.FAILED,
                            CoreMetrics.currentTimeMillis() - changeStart, errorCode(e), errorMessage(e));
                } catch (RuntimeException markerFailure) {
                    e.addSuppressed(markerFailure);
                }
                emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version,
                        changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                        LedgerStates.FAILED, CoreMetrics.currentTimeMillis() - changeStart, errorCode(e));
                insertSkipped(store, version, attempt, attempt, LedgerRunKind.APPLY, prepared, i + 1);
                failure = e;
                postExecutionEvidenceFailure = true;
                break;
            }
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
            emitChangeEvent(context, MigrationEventType.CHANGE_SUCCEEDED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                    LedgerStates.SUCCEEDED, CoreMetrics.currentTimeMillis() - changeStart, null);
            succeeded++;
        }

        long executionTime = CoreMetrics.currentTimeMillis() - start;

        if (failure != null) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            // D8: a successful prefix is adjudicated before the terminal state is written.
            // Compensable and policy-allowed -> compensate the prefix, history FAILED (never
            // SUCCEEDED); otherwise DIRTY. A failure without a prefix stays a clean FAILED.
            FailureDisposition disposition = new FailureDisposition(this, migration, context,
                    coordinator, store, renderer, attempt, succeeded, executionTime, failure,
                    session, postExecutionEvidenceFailure).run();
            // the terminal dispatch seam (Appendix A #5/#6): FailureDisposition does not
            // publish internally; the terminal edge is published here exactly once
            emitMigrationEvent(context,
                    LedgerStates.DIRTY.equals(disposition.getTerminalState())
                            ? MigrationEventType.MIGRATION_DIRTY : MigrationEventType.MIGRATION_FAILED,
                    version, LedgerStates.RUNNING, disposition.getTerminalState(), executionTime,
                    errorCode(failure));
            result.addRecord(newRecord(migration, attempt, disposition.getTerminalState(),
                    executionTime, failure));

            // M8/D9: DIRTY always stops the command. failOnError only decides whether a
            // migration recorded as FAILED may be followed by the next migration; a
            // partially applied or uncompensated migration is never crossed, not even with
            // failOnError=false or failFast=false.
            if (disposition.isDirty()) {
                throw disposition.getError() == null ? NopException.adapt(failure)
                        : disposition.getError();
            }
            if (context.isFailFast() && migration.isFailOnError()) {
                throw NopException.adapt(failure);
            }
            return;
        }

        // D6: the commit point is a boundary too; a lost lease never writes SUCCEEDED
        MigrationLockSession.checkBoundary();
        store.finishApply(version, attempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        emitMigrationEvent(context, MigrationEventType.MIGRATION_SUCCEEDED, version,
                LedgerStates.RUNNING, LedgerStates.SUCCEEDED, executionTime, null);
        result.addRecord(newRecord(migration, attempt, LedgerStates.SUCCEEDED, executionTime, null));
    }

    /**
     * Validates the change identities and computes the per-change checksums
     * before any state is allocated: a model-level error must not leave a
     * RUNNING attempt behind.
     */
    List<PreparedChange> prepareChanges(String version, List<DbChangeModel> changeset) {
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

    NopDbMigrationChange newChangeRow(MigrationLedgerStore store, String version, int attempt,
                                              int applyAttempt, LedgerRunKind runKind, int changeOrder,
                                              PreparedChange pc, String state) {
        NopDbMigrationChange row = store.getLedgerModel().newChangeEntity();
        row.setVersion(version);
        row.setAttempt(attempt);
        row.setChangeId(pc.getChangeId());
        row.setRunKind(runKind.name());
        row.setApplyAttempt(applyAttempt);
        row.setChangeOrder(changeOrder);
        // an internal data inverse keeps its public inverse token as the ledger identity:
        // the executable model type is internal and never part of the migration DSL
        row.setChangeType(pc.getChange() instanceof InverseDataChange
                ? ((InverseDataChange) pc.getChange()).getDeclaredInverseType()
                : pc.getChange().getType());
        row.setState(state);
        row.setChecksum(pc.getChecksum());
        row.setChecksumVersion(pc.getChecksumVersion());
        row.setInstalledOn(now());
        return row;
    }

    /**
     * The single precondition evaluation of the normal execution path (D12): exactly once
     * per migration attempt, after {@code prepareUnit} and before {@code beginApply}.
     */
    protected PreconditionEvaluationResult checkPreconditions(DbMigrationModel migration,
                                                              PreconditionEvaluationContext context) {
        return evaluatePreconditions(migration, context);
    }

    /**
     * Shared evaluator entry: the normal path and the resume fail-closed re-check both go
     * through it, so there is one evaluator, not two.
     */
    private PreconditionEvaluationResult evaluatePreconditions(DbMigrationModel migration,
                                                               PreconditionEvaluationContext context) {
        return new PreconditionEvaluator(preconditionCheckers)
                .evaluate(migration.getPreconditions(), context);
    }

    /**
     * D12 fail-closed re-check of the resume unit: any unsatisfied node stops the resume
     * regardless of its {@code onFail}. The caller records {@code DIRTY}. A {@code MARK_RAN}
     * action is rejected with its own error code: an attempt with execution evidence can
     * never be marked as ran.
     */
    private void checkPreconditionsFailClosed(DbMigrationModel migration,
                                              PreconditionEvaluationContext context) {
        PreconditionEvaluationResult outcome = evaluatePreconditions(migration, context);
        if (outcome.isSatisfied()) {
            return;
        }
        if (outcome.getAction() == PreconditionOnFail.MARK_RAN) {
            throw markRanNotApplicable(migration.getVersion(), context.getHistoryState(),
                    context.getAttempt(),
                    "the migration is resumed with an existing attempt: a half-completed "
                            + "migration can not be marked ran");
        }
        throw preconditionFailed(migration, outcome.getBlockingFailure());
    }

    /**
     * Turns the evaluation outcome into the command effect (D3/D4): HALT throws before any
     * attempt is allocated; CONTINUE / WARN only add their structured diagnostics; MARK_RAN
     * writes the {@code MARKED_RAN} history row and asks the caller to skip the changeset.
     *
     * @return {@code true} when the changeset must not run (MARK_RAN)
     */
    private boolean applyPreconditionOutcome(DbMigrationModel migration, MigrationResult result,
                                             PreconditionEvaluationResult outcome,
                                             MigrationLedgerStore store, UnitPreparation preparation) {
        result.addDiagnostics(outcome.getDiagnostics());
        if (outcome.isSatisfied()) {
            return false;
        }
        switch (outcome.getAction()) {
            case HALT:
                throw preconditionFailed(migration, outcome.getBlockingFailure());
            case MARK_RAN:
                markRan(migration, result, store, preparation, outcome.getBlockingFailure());
                return true;
            case WARN:
            case CONTINUE:
                return false;
            default:
                throw new IllegalStateException(
                        "unclassified precondition action: " + outcome.getAction());
        }
    }

    /**
     * D4/D12: writes {@code PENDING -> MARKED_RAN} for a precondition {@code MARK_RAN}. It is
     * only legal for a versioned migration on the attempt-0 PENDING row: a repeatable
     * migration must run again on every change, and an allocated attempt or a successful
     * prefix means the migration already has execution evidence. The rejection is typed and
     * never rewrites the ledger.
     */
    private void markRan(DbMigrationModel migration, MigrationResult result,
                         MigrationLedgerStore store, UnitPreparation preparation,
                         PreconditionFailure failure) {
        String version = migration.getVersion();
        if (preparation.repeatable) {
            throw markRanNotApplicable(version, preparation.row.getState(), preparation.expectedAttempt,
                    "the migration is repeatable: marking it ran would skip it permanently");
        }
        if (!LedgerStates.PENDING.equals(preparation.row.getState()) || preparation.expectedAttempt != 0) {
            throw markRanNotApplicable(version, preparation.row.getState(), preparation.expectedAttempt,
                    "MARK_RAN only applies to the PENDING attempt-0 row of a versioned migration");
        }
        for (NopDbMigrationChange change : store.loadChanges(version, preparation.expectedAttempt)) {
            if (LedgerStates.SUCCEEDED.equals(change.getState())) {
                throw markRanNotApplicable(version, preparation.row.getState(),
                        preparation.expectedAttempt, "the attempt already has the successful change row ["
                                + change.getChangeId() + "]");
            }
        }

        MigrationLockSession.checkBoundary();
        store.markRan(version, preparation.expectedAttempt, preparation.metadata);
        result.addRecord(newRecord(migration, preparation.expectedAttempt, LedgerStates.MARKED_RAN, 0L, null));
        LOG.info("nop.db.migration.precondition-mark-ran: version={}, preconditionId={}, "
                        + "preconditionType={}, attempt={}",
                version, failure == null ? null : failure.getId(),
                failure == null ? null : failure.getType(), preparation.expectedAttempt);
    }

    private static NopException markRanNotApplicable(String version, String state, Integer attempt,
                                                     String detail) {
        return new NopException(ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE)
                .param(ARG_VERSION, version)
                .param(ARG_STATE, state)
                .param(ARG_ATTEMPT, attempt)
                .param(ARG_DETAIL, detail);
    }

    private static NopException preconditionFailed(DbMigrationModel migration,
                                                   PreconditionFailure failure) {
        return new NopException(ERR_DB_MIGRATION_PRECONDITION_FAILED)
                .param(ARG_PRECONDITION_TYPE, failure == null ? null : failure.getType())
                .param(ARG_PRECONDITION_ID, failure == null ? null : failure.getId())
                .param(ARG_VERSION, migration.getVersion());
    }

    private PreconditionEvaluationContext newPreconditionEvaluationContext(
            DbMigrationModel migration, MigrationContext context, MigrationCommandSession session,
            String historyState, Integer attempt) {
        return new PreconditionEvaluationContext(context, migration,
                session == null ? null : session, historyState, attempt);
    }

    /**
     * Renders one change exactly once through the command renderer and executes
     * the resulting statements. Execution-only probes (the legacy test seam) run
     * directly and produce no statements; every other change goes through the
     * statement IR, so the execution seam never sees the renderer.
     */
    /**
     * v3: after a forward change with an external source file succeeded, capture the
     * source fingerprint into the ledger change row's beforeImage CLOB (F17: header
     * stays NOT_CAPTURED/FINGERPRINT, the JSON holds the sourceFingerprint sub-document).
     * A failure here fails the change (the evidence is part of exactly-once).
     */
    private void captureSourceEvidence(MigrationLedgerStore store, NopDbMigrationChange changeRow,
                                       DbChangeModel change, MigrationContext context) {
        IMigrationChangeHandler handler = handlerRegistry.get(change.getType());
        if (!(handler instanceof ISourceFingerprintProvider)) {
            return;
        }
        ISourceFingerprintProvider provider = (ISourceFingerprintProvider) handler;
        // v3 F17: prefer the fingerprint computed from the bytes actually consumed by the
        // execution pass. Re-reading the file here would let a post-execution mutation
        // change the evidence committed for an already applied change.
        String resourcePath = context.getVerifiedSourceResourcePath();
        MigrationFileFingerprint fingerprint = context.getVerifiedSourceFingerprint();
        if (resourcePath == null || fingerprint == null) {
            resourcePath = provider.currentResourcePath(change, context);
            fingerprint = provider.currentFingerprint(change, context);
        }
        String json = MigrationSourceEvidence.buildJson(fingerprint, resourcePath);
        store.updateBeforeImage(changeRow, MigrationSourceEvidence.STATUS, MigrationSourceEvidence.KIND,
                MigrationSourceEvidence.REASON, json);
    }

    protected void executeChange(DbChangeModel change, MigrationContext context,
                                 IMigrationRenderer renderer, String version, int changeOrder) {
        context.setChangeMetrics(null);
        context.setVerifiedSourceFingerprint(null);
        context.setVerifiedSourceResourcePath(null);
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
    GuardOutcome evaluateGuard(DbChangeModel change, MigrationContext context,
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
                LOG.info("nop.db.migration.guard-result: querySpace={}, version={}, changeId={}, changeType={}, "
                                + "guardResult={}, replayClass={}, evidence={}",
                        context.getQuerySpace(), version, change.getId(), change.getType(), outcome.getResult(),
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
                LOG.warn("nop.db.migration.guard-result: querySpace={}, version={}, changeId={}, changeType={}, "
                                + "guardResult={}, replayClass={}, reason={}; continuing the forward "
                                + "execution (not replayable evidence)",
                        context.getQuerySpace(), version, change.getId(), change.getType(), outcome.getResult(),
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

    // ------------------------------------------------------------------
    // repair entry (plan Phase 1/2: D1/D2/D13/D14/D15)
    // ------------------------------------------------------------------

    /**
     * The repair actions registered by this command. The action vocabulary is
     * {@link RepairOption.Kind}; a token of that vocabulary that is not in this list is
     * rejected as unknown (never handled by a "not implemented" placeholder branch).
     */
    private static final List<RepairOption.Kind> REGISTERED_REPAIR_ACTIONS = Arrays.asList(
            RepairOption.Kind.RESUME, RepairOption.Kind.COMPENSATE, RepairOption.Kind.MARK_APPLIED,
            RepairOption.Kind.ALIGN_CHECKSUM, RepairOption.Kind.REMOVE_FAILED);

    /**
     * The explicit repair entry (design 04 §7.5, plan D1/D2/D15).
     *
     * <p>It is a whole-command writing entry: the whole-command lock, the ledger
     * bootstrap/upgrade gate, the read-only residue scan and the action execution all run
     * inside {@link #withCommandLock}. Exactly one action and one explicit target version are
     * required; there is no default action and no implicit target. Other residual versions are
     * only reported, never modified.</p>
     */
    @Override
    public MigrationRepairResult repair(MigrationRepairRequest request, MigrationContext context) {
        RepairOption.Kind action = validateRepairRequest(request);
        return withCommandLock("repair", context, coordinator -> {
            IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
            return doRepair(action, request, context, coordinator, renderer);
        });
    }

    private static RepairOption.Kind validateRepairRequest(MigrationRepairRequest request) {
        List<String> tokens = request == null ? Collections.emptyList() : request.getActionTokens();
        if (tokens.isEmpty()) {
            throw new NopException(ERR_DB_MIGRATION_REPAIR_ACTION_REQUIRED)
                    .param(ARG_SUPPORTED_ACTIONS, registeredRepairActionNames());
        }
        if (tokens.size() > 1) {
            throw new NopException(ERR_DB_MIGRATION_REPAIR_MULTIPLE_ACTIONS)
                    .param(ARG_ACTIONS, tokens);
        }
        String token = tokens.get(0);
        RepairOption.Kind action = MigrationRepairRequest.parseAction(token);
        if (action == null || !REGISTERED_REPAIR_ACTIONS.contains(action)) {
            throw new NopException(ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN)
                    .param(ARG_ACTION, token == null ? "null" : token)
                    .param(ARG_SUPPORTED_ACTIONS, registeredRepairActionNames());
        }
        if (StringHelper.isBlank(request.getVersion())) {
            throw new NopException(ERR_DB_MIGRATION_REPAIR_VERSION_REQUIRED)
                    .param(ARG_ACTION, action.name());
        }
        return action;
    }

    private static String registeredRepairActionNames() {
        StringBuilder text = new StringBuilder();
        for (RepairOption.Kind kind : REGISTERED_REPAIR_ACTIONS) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(kind.name());
        }
        return text.toString();
    }

    private MigrationRepairResult doRepair(RepairOption.Kind action, MigrationRepairRequest request,
                                           MigrationContext context,
                                           MigrationTransactionCoordinator coordinator,
                                           IMigrationRenderer renderer) {
        long start = CoreMetrics.currentTimeMillis();
        String version = request.getVersion();
        try {
            MigrationHistoryManager historyManager = newHistoryManager(context);
            // bootstrap is a database effect outside every unit: its own suspended scope (D9)
            coordinator.runSuspended(() -> {
                historyManager.ensureHistoryTableExists(coordinator.getDialect());
                return null;
            });

            MigrationLedgerStore store = historyManager.getLedgerStore();
            MigrationCommandSession session = newCommandSession(context, store);
            MigrationRecoveryGate recoveryGate = newRecoveryGate(store, session);
            MigrationRecoveryScan scan = coordinator.runSuspended(recoveryGate::scan);

            List<DbMigrationModel> migrations = resolveMigrations(context);
            DbMigrationModel migration = findMigration(migrations, version);
            if (migration == null && action != RepairOption.Kind.REMOVE_FAILED) {
                throw repairNotApplicable(action, version,
                        "no migration model is available for the version");
            }

            NopDbMigrationHistory history = coordinator.runSuspended(() -> store.loadHistory(version));
            if (history == null) {
                throw repairNotApplicable(action, version,
                        "the version has no ledger row");
            }
            MigrationLedgerResidue residue = coordinator.runSuspended(
                    () -> action == RepairOption.Kind.ALIGN_CHECKSUM
                            ? residueForChecksum(history, scan, store) : residueOf(history, scan, store));

            String checksumBefore = history.getChecksum();
            MigrationRepairResult result = coordinator.runUnit(version, () -> executeRepairAction(action,
                    request, migration, history, residue, context, coordinator, recoveryGate, store,
                    renderer, scan, session));
            result.setAction(action);
            result.setVersion(version);
            result.setExecutionTime(CoreMetrics.currentTimeMillis() - start);
            if (action != RepairOption.Kind.COMPENSATE) {
                // the REPAIR audit event of the four ledger sub-actions (Appendix A #12);
                // --compensate publishes at MigrationRecovery.applyTerminalState instead
                emitAuditEvent(context, MigrationEventType.REPAIR, version,
                        result.getTerminalState(), result.getExecutionTime(), null);
            }

            NopDbMigrationHistory after = coordinator.runSuspended(() -> store.loadHistory(version));
            String checksumAfter = after == null ? null : after.getChecksum();
            // D12: one structured audit line per repair call. No data values and no
            // before-image content are ever logged.
            LOG.info("nop.db.migration.repair: action={}, version={}, attempt={}, compensationAttempt={}, "
                            + "sourceState={}, terminalState={}, changeIds={}, destructive={}, fake={}, "
                            + "confirmed={}, checksumBefore={}, checksumAfter={}, installedBy={}, detail={}",
                    action, version, result.getAttempt(), result.getCompensationAttempt(),
                    result.getSourceState(), result.getTerminalState(), result.getChangeIds(),
                    result.isDestructive(), result.isFake(), request.isConfirmed(),
                    checksumBefore, checksumAfter, context.getInstalledBy(), result.getDetail());
            return result;
        } catch (RuntimeException failure) {
            LOG.warn("nop.db.migration.repair-rejected: action={}, version={}, errorCode={}, detail={}",
                    action, version, errorCode(failure), errorMessage(failure));
            throw failure;
        }
    }

    private static DbMigrationModel findMigration(List<DbMigrationModel> migrations, String version) {
        for (DbMigrationModel migration : migrations) {
            if (version.equals(migration.getVersion())) {
                return migration;
            }
        }
        return null;
    }

    private MigrationRepairResult executeRepairAction(RepairOption.Kind action,
                                                      MigrationRepairRequest request,
                                                      DbMigrationModel migration,
                                                      NopDbMigrationHistory history,
                                                      MigrationLedgerResidue residue,
                                                      MigrationContext context,
                                                      MigrationTransactionCoordinator coordinator,
                                                      MigrationRecoveryGate recoveryGate,
                                                      MigrationLedgerStore store,
                                                      IMigrationRenderer renderer,
                                                      MigrationRecoveryScan scan,
                                                      MigrationCommandSession session) {
        MigrationRepairResult result;
        switch (action) {
            case RESUME:
                result = executeResume(action, migration, history, residue, context, coordinator,
                        recoveryGate, store, renderer, session);
                break;
            case MARK_APPLIED:
                result = markApplied(request, migration, history, residue, context, recoveryGate, store);
                break;
            case ALIGN_CHECKSUM:
                result = alignChecksum(request, migration, history, residue, context, recoveryGate, store);
                break;
            case REMOVE_FAILED:
                result = removeFailed(request, migration, history, residue, context, recoveryGate, store);
                break;
            case COMPENSATE:
                result = compensate(request, migration, history, residue, context, coordinator,
                        recoveryGate, store, renderer, session);
                break;
            default:
                throw new NopException(ERR_DB_MIGRATION_REPAIR_ACTION_UNKNOWN)
                        .param(ARG_ACTION, action.name())
                        .param(ARG_SUPPORTED_ACTIONS, registeredRepairActionNames());
        }
        String version = history.getVersion();
        for (MigrationLedgerResidue other : scan.getResidues()) {
            if (!other.getVersion().equals(version)) {
                result.addReportedResidue(other.getVersion());
            }
        }
        return result;
    }

    private MigrationRepairResult executeResume(RepairOption.Kind action, DbMigrationModel migration,
                                                NopDbMigrationHistory history,
                                                MigrationLedgerResidue residue,
                                                MigrationContext context,
                                                MigrationTransactionCoordinator coordinator,
                                                MigrationRecoveryGate recoveryGate,
                                                MigrationLedgerStore store,
                                                IMigrationRenderer renderer,
                                                MigrationCommandSession session) {
        String version = history.getVersion();
        String state = history.getState();
        if (!LedgerStates.RUNNING.equals(state) && !LedgerStates.FAILED.equals(state)
                && !LedgerStates.DIRTY.equals(state)) {
            throw repairNotApplicable(action, version, history,
                    "RESUME only applies to an APPLY attempt in RUNNING, FAILED or DIRTY (the repair edges of "
                            + "design 01 §6.2)", repairOptions(recoveryGate, residue, migration, context));
        }
        if (!LedgerRunKind.APPLY.name().equals(history.getAttemptKind())) {
            throw repairNotApplicable(action, version, history,
                    "the attempt kind is " + history.getAttemptKind()
                            + ": a ROLLBACK run is not resumed (let migrate finish or adjudicate the rollback)",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        MigrationRecoveryDecision decision = classifyRepairTarget(residue, migration, context, coordinator);
        if (decision == null) {
            throw repairNotApplicable(action, version, history,
                    "the attempt is not resumable", repairOptions(recoveryGate, residue, migration, context));
        }
        if (decision.isLedgerInconsistent()) {
            throw inconsistent(residue, decision, repairOptions(recoveryGate, residue, migration, context));
        }

        return LedgerStates.RUNNING.equals(state)
                ? resumeRunning(action, migration, history, residue, context, coordinator,
                recoveryGate, store, renderer, session)
                : resumeTerminal(action, migration, history, residue, decision, context, coordinator,
                recoveryGate, store, renderer, session);
    }

    // ------------------------------------------------------------------
    // ledger-only repair actions (plan Phase 2: D2/D13/D14)
    // ------------------------------------------------------------------

    private static final Set<String> ALIGN_CHECKSUM_STATES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            LedgerStates.SUCCEEDED, LedgerStates.FAILED, LedgerStates.DIRTY, LedgerStates.MARKED_RAN)));

    /**
     * {@code repair --mark-applied} (D2): only on a {@code DIRTY} APPLY attempt whose rows prove
     * that no change is still running, that nothing was compensated and that no inverse
     * operation is unfinished. The history row becomes {@code SUCCEEDED} with {@code fake=true};
     * the change rows are kept as audit and no business statement runs.
     */
    private MigrationRepairResult markApplied(MigrationRepairRequest request, DbMigrationModel migration,
                                              NopDbMigrationHistory history,
                                              MigrationLedgerResidue residue,
                                              MigrationContext context,
                                              MigrationRecoveryGate recoveryGate,
                                              MigrationLedgerStore store) {
        String version = history.getVersion();
        requireRepairState(RepairOption.Kind.MARK_APPLIED, history, residue, migration, context,
                recoveryGate, Collections.singleton(LedgerStates.DIRTY), true);
        requireConfirmed(RepairOption.Kind.MARK_APPLIED, request, version);

        if (residue.hasRunningChange() || !residue.getForeignAttemptRunningChanges().isEmpty()) {
            throw repairNotApplicable(RepairOption.Kind.MARK_APPLIED, version, history,
                    "a RUNNING change row exists: the attempt is not finished",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        if (residue.hasAnyRowInState(LedgerStates.COMPENSATED, LedgerStates.COMPENSATION_FAILED)) {
            throw repairNotApplicable(RepairOption.Kind.MARK_APPLIED, version, history,
                    "the ledger contains a compensated or compensation-failed forward row",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        if (hasUnfinishedInverseRow(residue)) {
            throw repairNotApplicable(RepairOption.Kind.MARK_APPLIED, version, history,
                    "the ledger contains an unfinished inverse-operation row",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        int attempt = requireAttempt(history);
        if (hasInverseRowForApplyAttempt(residue, attempt)) {
            throw repairNotApplicable(RepairOption.Kind.MARK_APPLIED, version, history,
                    "an inverse operation was recorded for attempt " + attempt
                            + ": the database may already be compensated",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        store.markApplied(version, attempt);
        MigrationRepairResult result = new MigrationRepairResult();
        result.setSourceState(LedgerStates.DIRTY);
        result.setTerminalState(LedgerStates.SUCCEEDED);
        result.setAttempt(attempt);
        result.setFake(true);
        result.setDetail("marked applied by explicit confirmation (fake=true); change rows kept");
        for (NopDbMigrationChange row : store.loadChanges(version, attempt)) {
            result.addChangeId(row.getChangeId());
        }
        return result;
    }

    /**
     * {@code repair --align-checksum} (D13): recomputes with the <b>stored</b> checksum version
     * and writes only checksum values; the history state, attempt and checksum version are
     * unchanged. The current APPLY attempt's {@code SUCCEEDED} / {@code ALREADY_SATISFIED} rows
     * are aligned, {@code FAILED} / {@code SKIPPED} rows keep the failure evidence, inverse rows
     * are never touched, and a version without APPLY rows (baseline / import / {@code MARKED_RAN})
     * only aligns the history row.
     */
    private MigrationRepairResult alignChecksum(MigrationRepairRequest request, DbMigrationModel migration,
                                                NopDbMigrationHistory history,
                                                MigrationLedgerResidue residue,
                                                MigrationContext context,
                                                MigrationRecoveryGate recoveryGate,
                                                MigrationLedgerStore store) {
        String version = history.getVersion();
        requireRepairState(RepairOption.Kind.ALIGN_CHECKSUM, history, residue, migration, context,
                recoveryGate, ALIGN_CHECKSUM_STATES, false);
        requireConfirmed(RepairOption.Kind.ALIGN_CHECKSUM, request, version);

        if (MigrationVersionComparator.isRepeatable(version)) {
            throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                    "a repeatable migration's checksum change is the rerun signal, not a drift",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        String storedVersion = history.getChecksumVersion();
        if (MigrationChecksumAlgorithms.isLegacy(storedVersion)) {
            throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                    "the stored checksum version [" + storedVersion + "] is a legacy value that "
                            + "can not be reproduced",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        if (!MigrationChecksumAlgorithms.isRegistered(storedVersion)) {
            throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                    "the stored checksum version [" + storedVersion + "] is not registered",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        String aligned = calculateChecksum(storedVersion, migration);
        if (Objects.equals(history.getChecksum(), aligned)) {
            throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                    "the stored checksum already equals the model checksum: nothing to align",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        if (residue.hasRunningChange() || !residue.getForeignAttemptRunningChanges().isEmpty()) {
            throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                    "a RUNNING change row exists: its checksum is not aligned",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        List<DbChangeModel> modelChanges = migration.getChangeset() == null
                ? Collections.emptyList() : migration.getChangeset();
        Integer applyAttempt = currentApplyAttempt(history);
        List<NopDbMigrationChange> applyRows = applyAttempt == null
                ? Collections.emptyList() : store.loadChanges(version, applyAttempt);
        Map<NopDbMigrationChange, String> alignedChangeChecksums = new LinkedHashMap<>();
        for (NopDbMigrationChange row : applyRows) {
            if (!LedgerRunKind.APPLY.name().equals(row.getRunKind())) {
                continue;
            }
            String state = row.getState();
            if (LedgerStates.RUNNING.equals(state)) {
                throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                        "the change row " + row.getChangeId() + " is RUNNING",
                        repairOptions(recoveryGate, residue, migration, context));
            }
            if (!LedgerStates.SUCCEEDED.equals(state) && !LedgerStates.ALREADY_SATISFIED.equals(state)) {
                continue;
            }
            Integer order = row.getChangeOrder();
            if (order == null || order < 0 || order >= modelChanges.size()) {
                throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                        "the change row " + row.getChangeId() + " has position " + order
                                + " but the model has " + modelChanges.size() + " change(s)",
                        repairOptions(recoveryGate, residue, migration, context));
            }
            DbChangeModel modelChange = modelChanges.get(order);
            if (!Objects.equals(row.getChangeId(), modelChange.getId())
                    || !Objects.equals(row.getChangeType(), modelChange.getType())) {
                throw repairNotApplicable(RepairOption.Kind.ALIGN_CHECKSUM, version, history,
                        "the change row at position " + order + " is " + row.getChangeId()
                                + "/" + row.getChangeType() + " but the model is "
                                + modelChange.getId() + "/" + modelChange.getType(),
                        repairOptions(recoveryGate, residue, migration, context));
            }
            alignedChangeChecksums.put(row,
                    MigrationChecksumAlgorithms.changeChecksum(storedVersion, modelChange));
        }

        // change rows first, history last: the history checksum is the commit point of the
        // alignment, so a crash in between leaves an alignable (not an already-equal) state
        for (Map.Entry<NopDbMigrationChange, String> entry : alignedChangeChecksums.entrySet()) {
            store.alignChangeChecksum(entry.getKey(), entry.getValue());
        }
        store.alignHistoryChecksum(history, aligned);

        MigrationRepairResult result = new MigrationRepairResult();
        result.setSourceState(history.getState());
        result.setTerminalState(history.getState());
        result.setAttempt(history.getAttempt());
        result.setDetail("checksum aligned with the stored version " + storedVersion
                + " (checksumVersion unchanged); " + alignedChangeChecksums.size()
                + " change row(s) projected");
        for (NopDbMigrationChange row : alignedChangeChecksums.keySet()) {
            result.addChangeId(row.getChangeId());
        }
        return result;
    }

    /**
     * {@code repair --remove-failed} (D14): only when the failed APPLY attempt left no
     * uncompensated database effect (no RUNNING row, every executed row compensated, no
     * compensation failure, no unfinished inverse row). The attempt's APPLY rows and the inverse
     * rows that compensated them are deleted, the history row returns to {@code PENDING} and the
     * attempt sequence is kept.
     */
    private MigrationRepairResult removeFailed(MigrationRepairRequest request, DbMigrationModel migration,
                                               NopDbMigrationHistory history,
                                               MigrationLedgerResidue residue,
                                               MigrationContext context,
                                               MigrationRecoveryGate recoveryGate,
                                               MigrationLedgerStore store) {
        String version = history.getVersion();
        requireRepairState(RepairOption.Kind.REMOVE_FAILED, history, residue, migration, context,
                recoveryGate, new HashSet<>(Arrays.asList(LedgerStates.FAILED, LedgerStates.DIRTY)), true);
        requireConfirmed(RepairOption.Kind.REMOVE_FAILED, request, version);

        int attempt = requireAttempt(history);
        if (residue.hasRunningChange() || !residue.getForeignAttemptRunningChanges().isEmpty()) {
            throw repairNotApplicable(RepairOption.Kind.REMOVE_FAILED, version, history,
                    "a RUNNING change row exists",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        Set<String> applyStates = new HashSet<>();
        List<String> removedChangeIds = new ArrayList<>();
        int applyRows = 0;
        for (NopDbMigrationChange row : residue.getAttemptChanges()) {
            if (!LedgerRunKind.APPLY.name().equals(row.getRunKind())) {
                throw repairNotApplicable(RepairOption.Kind.REMOVE_FAILED, version, history,
                        "the attempt " + attempt + " contains a " + row.getRunKind()
                                + " change row " + row.getChangeId(),
                        repairOptions(recoveryGate, residue, migration, context));
            }
            String state = row.getState();
            if (LedgerStates.SUCCEEDED.equals(state)) {
                throw repairNotApplicable(RepairOption.Kind.REMOVE_FAILED, version, history,
                        "the change " + row.getChangeId() + " executed successfully and is not "
                                + "compensated: removing the row would erase an executed effect",
                        repairOptions(recoveryGate, residue, migration, context));
            }
            if (LedgerStates.COMPENSATION_FAILED.equals(state)) {
                throw repairNotApplicable(RepairOption.Kind.REMOVE_FAILED, version, history,
                        "the change " + row.getChangeId() + " has a failed compensation",
                        repairOptions(recoveryGate, residue, migration, context));
            }
            if (LedgerStates.RUNNING.equals(state)) {
                throw repairNotApplicable(RepairOption.Kind.REMOVE_FAILED, version, history,
                        "the change " + row.getChangeId() + " is RUNNING",
                        repairOptions(recoveryGate, residue, migration, context));
            }
            applyStates.add(state);
            applyRows++;
            removedChangeIds.add(row.getChangeId());
        }
        if (hasUnfinishedInverseRow(residue)) {
            throw repairNotApplicable(RepairOption.Kind.REMOVE_FAILED, version, history,
                    "the ledger contains an unfinished inverse-operation row",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        int inverseRows = countInverseRows(residue, attempt);
        for (NopDbMigrationChange row : allChanges(residue)) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())
                    && row.getApplyAttempt() != null && row.getApplyAttempt() == attempt) {
                removedChangeIds.add(row.getChangeId());
            }
        }

        int deletedApply = store.deleteApplyChanges(version, attempt, applyStates);
        int deletedInverse = store.deleteCompensationChanges(version, attempt);
        if (deletedApply != applyRows || deletedInverse != inverseRows) {
            throw new NopException(ERR_DB_MIGRATION_REPAIR_LEDGER_CHANGED)
                    .param(ARG_VERSION, version)
                    .param(ARG_ATTEMPT, attempt)
                    .param(ARG_EXPECTED, "apply=" + applyRows + ", inverse=" + inverseRows)
                    .param(ARG_ACTUAL, "apply=" + deletedApply + ", inverse=" + deletedInverse)
                    .param(ARG_DETAIL, "the rows changed between validation and deletion");
        }

        String oldErrorSummary = history.getErrorCode() == null
                ? history.getErrorMessage() : history.getErrorCode() + ": " + history.getErrorMessage();
        store.resetToPendingByRepair(version, attempt, history.getState());

        MigrationRepairResult result = new MigrationRepairResult();
        result.setSourceState(history.getState());
        result.setTerminalState(LedgerStates.PENDING);
        result.setAttempt(attempt);
        result.setDetail("removed " + applyRows + " APPLY row(s) and " + inverseRows
                + " compensation row(s); previous error: " + oldErrorSummary);
        for (String changeId : removedChangeIds) {
            result.addChangeId(changeId);
        }
        return result;
    }

    // ------------------------------------------------------------------
    // compensation (plan Phase 3: D3/D4/D5/D6/D10)
    // ------------------------------------------------------------------

    /**
     * {@code repair --compensate} (D2/D3/D4/D5/D6): compensates the successful prefix of a
     * {@code DIRTY} APPLY attempt in stable reverse order.
     *
     * <p>The history row keeps the forward APPLY attempt and stays {@code DIRTY} for the whole
     * run (no {@code ROLLING_BACK}, no new history state); the compensation attempt only lives
     * in the change rows. A complete run performs the design edge {@code DIRTY -> PENDING}; a
     * partial or failed run keeps {@code DIRTY} with the error summary.</p>
     */
    private MigrationRepairResult compensate(MigrationRepairRequest request, DbMigrationModel migration,
                                             NopDbMigrationHistory history,
                                             MigrationLedgerResidue residue,
                                             MigrationContext context,
                                             MigrationTransactionCoordinator coordinator,
                                             MigrationRecoveryGate recoveryGate,
                                             MigrationLedgerStore store,
                                             IMigrationRenderer renderer,
                                             MigrationCommandSession session) {
        String version = history.getVersion();
        requireRepairState(RepairOption.Kind.COMPENSATE, history, residue, migration, context,
                recoveryGate, Collections.singleton(LedgerStates.DIRTY), true);

        Integer applyAttemptValue = currentApplyAttempt(history);
        if (applyAttemptValue == null) {
            throw repairNotApplicable(RepairOption.Kind.COMPENSATE, version, history,
                    "the history row has no forward apply attempt",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        int applyAttempt = applyAttemptValue;
        // the effective destructive permission: the context policy OR the explicit request bit
        boolean allowDestructive = context.isAllowDestructiveRollback() || request.isAllowDestructive();
        CompensationRequest compensationRequest = CompensationRequest.forRepair(migration, residue,
                applyAttempt, allowDestructive, session.getBeforeImageProvider());

        IMigrationCompensator compensator = newCompensator(store, context, coordinator, renderer);
        IMigrationRecovery recovery = newRecovery(store, context, compensator, session);
        CompensabilityReport report = recovery.decide(compensationRequest);
        if (!report.isCompensable()) {
            throw repairNotApplicable(RepairOption.Kind.COMPENSATE, version, history,
                    "the successful prefix is not compensable: " + report.summary(),
                    repairOptions(recoveryGate, residue, migration, context));
        }

        CompensationOutcome outcome;
        try {
            outcome = recovery.recover(compensationRequest, report);
        } catch (NopException failure) {
            // every rejection carries the repair options, never an empty parameter
            if (failure.getParam(ARG_REPAIR_OPTIONS) == null) {
                failure.param(ARG_REPAIR_OPTIONS,
                        repairOptions(recoveryGate, residue, migration, context).toParam());
            }
            throw failure;
        }

        MigrationRepairResult result = new MigrationRepairResult();
        result.setSourceState(LedgerStates.DIRTY);
        result.setTerminalState(outcome.getTerminalState());
        result.setAttempt(applyAttempt);
        result.setCompensationAttempt(outcome.getCompensationAttempt());
        result.setDestructive(report.isDestructive());
        result.setDetail(outcome.getDetail());
        for (String changeId : outcome.getChangeIds()) {
            result.addChangeId(changeId);
        }
        return result;
    }

    /**
     * Test seam: the inverse executor of a compensation. It never decides policy and never
     * crosses migrations.
     */
    protected IMigrationCompensator newCompensator(MigrationLedgerStore store,
                                                   MigrationContext context,
                                                   MigrationTransactionCoordinator coordinator,
                                                   IMigrationRenderer renderer) {
        return new MigrationCompensator(this, handlerRegistry, store, context, coordinator, renderer);
    }

    /**
     * Test seam: the compensation decision/orchestration. It reuses the recovery classifier
     * and the single repair option generation instead of a second decision table.
     */
    protected IMigrationRecovery newRecovery(MigrationLedgerStore store, MigrationContext context,
                                             IMigrationCompensator compensator,
                                             MigrationCommandSession session) {
        return new MigrationRecovery(this, handlerRegistry, store, context, compensator,
                session == null ? null : session.getBeforeImageProvider());
    }

    private void requireRepairState(RepairOption.Kind action, NopDbMigrationHistory history,
                                    MigrationLedgerResidue residue, DbMigrationModel migration,
                                    MigrationContext context, MigrationRecoveryGate recoveryGate,
                                    Set<String> allowedStates, boolean requireApplyAttempt) {
        String state = history.getState();
        if (!allowedStates.contains(state)) {
            throw repairNotApplicable(action, history.getVersion(), history,
                    "the history state must be one of " + allowedStates + ", not [" + state + "]",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        if (requireApplyAttempt && !LedgerRunKind.APPLY.name().equals(history.getAttemptKind())) {
            throw repairNotApplicable(action, history.getVersion(), history,
                    "the attempt kind is " + history.getAttemptKind() + ": only an APPLY attempt is repaired",
                    repairOptions(recoveryGate, residue, migration, context));
        }
    }

    private static void requireConfirmed(RepairOption.Kind action, MigrationRepairRequest request,
                                         String version) {
        if (request == null || !request.isConfirmed()) {
            throw new NopException(ERR_DB_MIGRATION_REPAIR_CONFIRMATION_REQUIRED)
                    .param(ARG_ACTION, action.name())
                    .param(ARG_VERSION, version);
        }
    }

    private static List<NopDbMigrationChange> allChanges(MigrationLedgerResidue residue) {
        List<NopDbMigrationChange> all = new ArrayList<>(residue.getAttemptChanges());
        all.addAll(residue.getOtherAttemptChanges());
        return all;
    }

    private static boolean hasUnfinishedInverseRow(MigrationLedgerResidue residue) {
        for (NopDbMigrationChange row : allChanges(residue)) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())
                    && !LedgerStates.SUCCEEDED.equals(row.getState())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInverseRowForApplyAttempt(MigrationLedgerResidue residue, int applyAttempt) {
        for (NopDbMigrationChange row : allChanges(residue)) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())
                    && row.getApplyAttempt() != null && row.getApplyAttempt() == applyAttempt) {
                return true;
            }
        }
        return false;
    }

    private static int countInverseRows(MigrationLedgerResidue residue, int applyAttempt) {
        int count = 0;
        for (NopDbMigrationChange row : allChanges(residue)) {
            if (LedgerRunKind.ROLLBACK.name().equals(row.getRunKind())
                    && row.getApplyAttempt() != null && row.getApplyAttempt() == applyAttempt) {
                count++;
            }
        }
        return count;
    }

    private static Integer currentApplyAttempt(NopDbMigrationHistory history) {
        Integer applyAttempt = history.getApplyAttempt();
        if (applyAttempt != null && applyAttempt > 0) {
            return applyAttempt;
        }
        if (LedgerRunKind.APPLY.name().equals(history.getAttemptKind())) {
            return history.getAttempt();
        }
        return null;
    }

    /**
     * The residue of one history row for a checksum alignment: like {@link #residueOf} but
     * tolerant of a row whose attempt is absent ({@code MARKED_RAN} / baseline / import).
     */
    private MigrationLedgerResidue residueForChecksum(NopDbMigrationHistory history,
                                                      MigrationRecoveryScan scan,
                                                      MigrationLedgerStore store) {
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            if (residue.getVersion().equals(history.getVersion())) {
                return residue;
            }
        }
        Integer attempt = history.getAttempt();
        return residueForAttempt(history, attempt == null ? 0 : attempt, store);
    }

    /**
     * The residue of one explicit attempt: its change rows plus every row of another attempt
     * of the same version (a compensation attempt only lives in those rows).
     */
    MigrationLedgerResidue residueForAttempt(NopDbMigrationHistory history, int attempt,
                                             MigrationLedgerStore store) {
        List<NopDbMigrationChange> attemptChanges = store.loadChanges(history.getVersion(), attempt);
        List<NopDbMigrationChange> otherChanges = new ArrayList<>();
        for (NopDbMigrationChange change : store.loadAllChanges()) {
            if (history.getVersion().equals(change.getVersion())
                    && !Integer.valueOf(attempt).equals(change.getAttempt())) {
                otherChanges.add(change);
            }
        }
        return new MigrationLedgerResidue(history, attemptChanges, otherChanges);
    }

    private MigrationRecoveryDecision classifyRepairTarget(MigrationLedgerResidue residue,
                                                           DbMigrationModel migration,
                                                           MigrationContext context,
                                                           MigrationTransactionCoordinator coordinator) {
        return MigrationRecoveryClassifier.classifyForRepair(residue, migration, handlerRegistry,
                (change, handler) -> evaluateRecoveryGuard(change, handler, context, residue.getVersion()),
                coordinator.isDdlTransactionSupported(),
                MigrationRecoveryGate.matchesCommandFilters(context, migration),
                recoveryChecksum(residue, migration));
    }

    /**
     * The residue of one history row: the scan's entry when the row is residual, otherwise a
     * constructed one (a {@code FAILED} row is not a residual state of the scanner but is a
     * repair target).
     */
    private MigrationLedgerResidue residueOf(NopDbMigrationHistory history, MigrationRecoveryScan scan,
                                             MigrationLedgerStore store) {
        for (MigrationLedgerResidue residue : scan.getResidues()) {
            if (residue.getVersion().equals(history.getVersion())) {
                return residue;
            }
        }
        int attempt = requireAttempt(history);
        List<NopDbMigrationChange> attemptChanges = store.loadChanges(history.getVersion(), attempt);
        List<NopDbMigrationChange> otherChanges = new ArrayList<>();
        for (NopDbMigrationChange change : store.loadAllChanges()) {
            if (history.getVersion().equals(change.getVersion())
                    && !Integer.valueOf(attempt).equals(change.getAttempt())) {
                otherChanges.add(change);
            }
        }
        return new MigrationLedgerResidue(history, attemptChanges, otherChanges);
    }

    private RepairOptions repairOptions(MigrationRecoveryGate recoveryGate, MigrationLedgerResidue residue,
                                        DbMigrationModel migration, MigrationContext context) {
        RepairOptions options = recoveryGate.ledgerOptions(residue);
        try {
            recoveryGate.enrichOptions(residue, migration, options, context);
        } catch (RuntimeException enrichmentFailure) {
            options.put(new RepairOption(RepairOption.Kind.RESUME,
                    RepairOption.Availability.NEEDS_EXTERNAL_EVIDENCE, RepairOption.Stage.MODEL,
                    "the model/guard enrichment failed: " + errorMessage(enrichmentFailure)));
        }
        return options;
    }

    private NopException repairNotApplicable(RepairOption.Kind action, String version, String detail) {
        return repairNotApplicable(action, version, null, detail, null);
    }

    private NopException repairNotApplicable(RepairOption.Kind action, String version,
                                             NopDbMigrationHistory history, String detail,
                                             RepairOptions options) {
        String attemptKind = history == null ? null : history.getAttemptKind();
        return new NopException(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE)
                .param(ARG_ACTION, action.name())
                .param(ARG_VERSION, version)
                .param(ARG_STATE, history == null ? null : history.getState())
                .param(ARG_ATTEMPT, history == null ? null : history.getAttempt())
                .param(ARG_ATTEMPT_KIND, attemptKind)
                .param(ARG_DETAIL, detail)
                .param(ARG_REPAIR_OPTIONS, options == null ? "" : options.toParam());
    }

    /**
     * Resume of a {@code RUNNING} history row: exactly the existing WI7 resume unit (same
     * attempt, no new attempt). The only repair-specific addition is the explicit retry of a
     * single guarded change ({@code R9}) that the automatic recovery deliberately refuses.
     */
    private MigrationRepairResult resumeRunning(RepairOption.Kind action, DbMigrationModel migration,
                                                NopDbMigrationHistory history,
                                                MigrationLedgerResidue residue,
                                                MigrationContext context,
                                                MigrationTransactionCoordinator coordinator,
                                                MigrationRecoveryGate recoveryGate,
                                                MigrationLedgerStore store,
                                                IMigrationRenderer renderer,
                                                MigrationCommandSession session) {
        String version = migration.getVersion();
        int attempt = requireAttempt(history);
        MigrationResult result = new MigrationResult();
        while (true) {
            MigrationLockSession.checkBoundary();
            MigrationRecoveryDecision decision = classifyRepairTarget(residue, migration, context, coordinator);
            if (decision == null) {
                throw repairNotApplicable(action, version, history,
                        "the attempt is not resumable",
                        repairOptions(recoveryGate, residue, migration, context));
            }
            if (decision.isLedgerInconsistent()) {
                throw inconsistent(residue, decision,
                        repairOptions(recoveryGate, residue, migration, context));
            }
            LOG.info("nop.db.migration.repair-resume-decision: version={}, attempt={}, state={}, rule={}, "
                            + "verdict={}, action={}", version, attempt, history.getState(),
                    decision.getRule(), decision.getVerdict(), decision.getAction());
            switch (decision.getAction()) {
                case MARK_ALREADY_SATISFIED:
                    markAlreadySatisfied(residue, store);
                    continue;
                case START_RESUME_UNIT:
                    runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                            renderer, 0, result, session);
                    return completedRepairResult(history, LedgerStates.SUCCEEDED, attempt, store);
                case CONTINUE_NEXT_CHANGE:
                    runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                            renderer, residue.getAttemptChanges().size(), result, session);
                    return completedRepairResult(history, LedgerStates.SUCCEEDED, attempt, store);
                case FINALIZE_APPLY_SUCCEEDED:
                    finalizeApplySucceeded(residue, migration, context, store, result, 0L);
                    return completedRepairResult(history, LedgerStates.SUCCEEDED, attempt, store);
                case MARK_APPLY_DIRTY:
                    if (decision.getRule() == MigrationRecoveryDecision.Rule.R9) {
                        retryRunningChange(residue, migration, context, coordinator, recoveryGate,
                                store, renderer, result, session);
                        return completedRepairResult(history, LedgerStates.SUCCEEDED, attempt, store);
                    }
                    throw repairNotApplicable(action, version, history,
                            "the repair decision " + decision.getRule() + "/" + decision.getVerdict()
                                    + " refuses a resume: " + decision.getDetail(),
                            repairOptions(recoveryGate, residue, migration, context));
                default:
                    throw repairNotApplicable(action, version, history,
                            "the repair decision " + decision.getRule() + "/" + decision.getVerdict()
                                    + " is not a resume action: " + decision.getDetail(),
                            repairOptions(recoveryGate, residue, migration, context));
            }
        }
    }

    private MigrationRepairResult completedRepairResult(NopDbMigrationHistory history, String terminalState,
                                                        int attempt, MigrationLedgerStore store) {
        MigrationRepairResult result = new MigrationRepairResult();
        result.setSourceState(history.getState());
        result.setTerminalState(terminalState);
        result.setAttempt(attempt);
        for (NopDbMigrationChange row : store.loadChanges(history.getVersion(), attempt)) {
            result.addChangeId(row.getChangeId());
        }
        return result;
    }

    /**
     * The explicit retry of one {@code RUNNING} change ({@code R9}): only when the guard is
     * still {@code UNSATISFIED}, the change is single-statement and guarded/replay-safe, the
     * dialect can not roll back DDL, no later change was started, and the model identity and
     * checksum were already proven by the repair classification. The guard is re-evaluated
     * immediately before the single execution.
     */
    private void retryRunningChange(MigrationLedgerResidue residue, DbMigrationModel migration,
                                    MigrationContext context,
                                    MigrationTransactionCoordinator coordinator,
                                    MigrationRecoveryGate recoveryGate, MigrationLedgerStore store,
                                    IMigrationRenderer renderer, MigrationResult result,
                                    MigrationCommandSession session) {
        String version = migration.getVersion();
        int attempt = requireAttempt(residue.getHistory());
        NopDbMigrationChange row = residue.getRunningChanges().get(0);
        int order = row.getChangeOrder();

        for (NopDbMigrationChange later : residue.getAttemptChanges()) {
            if (later.getChangeOrder() > order) {
                throw repairNotApplicable(RepairOption.Kind.RESUME, version, residue.getHistory(),
                        "the change " + later.getChangeId() + " at position " + later.getChangeOrder()
                                + " is recorded after the RUNNING change " + row.getChangeId()
                                + ": a retry must not skip an already recorded position",
                        repairOptions(recoveryGate, residue, migration, context));
            }
        }

        DbChangeModel change = migration.getChangeset().get(order);
        GuardOutcome guard = evaluateGuard(change, context, version, order);
        if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
            store.finishChange(row, LedgerStates.ALREADY_SATISFIED, 0L, null, null);
            runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                    renderer, order + 1, result, session);
            return;
        }
        if (guard == null || guard.getResult() != GuardResult.UNSATISFIED) {
            throw repairNotApplicable(RepairOption.Kind.RESUME, version, residue.getHistory(),
                    "the guard of the RUNNING change " + row.getChangeId()
                            + " does not prove that a retry is safe: " + guard,
                    repairOptions(recoveryGate, residue, migration, context));
        }

        long changeStart = CoreMetrics.currentTimeMillis();
        try {
            executeChange(change, context, renderer, version, order);
        } catch (Exception failure) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            store.finishChange(row, LedgerStates.FAILED,
                    CoreMetrics.currentTimeMillis() - changeStart, errorCode(failure), errorMessage(failure));
            emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version, row.getChangeId(),
                    row.getChangeType(), LedgerStates.RUNNING, LedgerStates.FAILED,
                    CoreMetrics.currentTimeMillis() - changeStart, errorCode(failure));
            List<PreparedChange> prepared = prepareChanges(version, migration.getChangeset());
            insertSkipped(store, version, attempt, attempt, LedgerRunKind.APPLY, prepared, order + 1);
            store.finishApply(version, attempt, LedgerStates.DIRTY,
                    CoreMetrics.currentTimeMillis() - changeStart, errorCode(failure), errorMessage(failure));
            emitMigrationEvent(context, MigrationEventType.MIGRATION_DIRTY, version,
                    residue.getState(), LedgerStates.DIRTY,
                    CoreMetrics.currentTimeMillis() - changeStart, errorCode(failure));
            throw resumeUnitFailed(residue, prepared.get(order), failure, recoveryGate);
        }
        coordinator.assertQuerySpaceIdentity();
        MigrationLockSession.checkBoundary();
        captureSourceEvidence(store, row, change, context);
        store.finishChange(row, LedgerStates.SUCCEEDED,
                CoreMetrics.currentTimeMillis() - changeStart, null, null);
        emitChangeEvent(context, MigrationEventType.CHANGE_SUCCEEDED, version, row.getChangeId(),
                row.getChangeType(), LedgerStates.RUNNING, LedgerStates.SUCCEEDED,
                CoreMetrics.currentTimeMillis() - changeStart, null);
        runResumeUnit(residue, migration, context, coordinator, recoveryGate, store,
                renderer, order + 1, result, session);
    }

    /**
     * Resume of a {@code FAILED} / {@code DIRTY} history row: the design repair edge opens a
     * <b>new</b> APPLY attempt (the unified allocator), and the whole changeset is replayed
     * from index 0: a previously successful change only evaluates its guard and is recorded
     * {@code ALREADY_SATISFIED} (no statement), the first incomplete change is retried only
     * under the explicit-retry rules of D15, and the unstarted changes execute forward.
     *
     * <p>{@code R12} (the attempt is complete) is never finalized here: a {@code DIRTY} row
     * requires {@code --mark-applied}, a {@code FAILED} row requires an explicit decision.</p>
     */
    private MigrationRepairResult resumeTerminal(RepairOption.Kind action, DbMigrationModel migration,
                                                 NopDbMigrationHistory history,
                                                 MigrationLedgerResidue residue,
                                                 MigrationRecoveryDecision decision,
                                                 MigrationContext context,
                                                 MigrationTransactionCoordinator coordinator,
                                                 MigrationRecoveryGate recoveryGate,
                                                 MigrationLedgerStore store,
                                                 IMigrationRenderer renderer,
                                                 MigrationCommandSession session) {
        String version = migration.getVersion();
        int oldAttempt = requireAttempt(history);
        if (decision.getRule() == MigrationRecoveryDecision.Rule.R12) {
            RepairOptions options = repairOptions(recoveryGate, residue, migration, context);
            options.put(new RepairOption(RepairOption.Kind.RESUME, RepairOption.Availability.UNAVAILABLE,
                    RepairOption.Stage.LEDGER,
                    "the attempt is complete: --resume writes nothing and finalizes nothing"));
            if (LedgerStates.DIRTY.equals(history.getState())) {
                throw new NopException(ERR_DB_MIGRATION_REPAIR_MARK_APPLIED_REQUIRED)
                        .param(ARG_VERSION, version)
                        .param(ARG_REPAIR_OPTIONS, options.toParam());
            }
            throw new NopException(ERR_DB_MIGRATION_REPAIR_DECISION_REQUIRED)
                    .param(ARG_VERSION, version)
                    .param(ARG_REPAIR_OPTIONS, options.toParam());
        }

        List<PreparedChange> prepared = prepareChanges(version, migration.getChangeset());
        List<NopDbMigrationChange> oldRows = applyRows(store.loadChanges(version, oldAttempt));
        int firstIncomplete = firstIncompleteIndex(oldRows, prepared.size());
        requireResumePlan(action, migration, history, residue, oldRows, prepared, firstIncomplete,
                context, coordinator, recoveryGate);

        // Terminate a RUNNING change of the old attempt before opening the new one: it is
        // either proved satisfied or superseded by the explicit retry. Leaving it RUNNING
        // would poison the next residual scan as a mixed-attempt RUNNING row.
        NopDbMigrationChange oldFirst = oldRowAt(oldRows, firstIncomplete);
        if (oldFirst != null && LedgerStates.RUNNING.equals(oldFirst.getState())) {
            GuardOutcome guard = evaluateGuard(prepared.get(firstIncomplete).getChange(), context,
                    version, firstIncomplete);
            if (guard != null && guard.getResult() == GuardResult.SATISFIED) {
                store.finishChange(oldFirst, LedgerStates.ALREADY_SATISFIED, 0L, null, null);
            } else {
                store.finishChange(oldFirst, LedgerStates.FAILED, 0L, null,
                        "superseded by the explicit repair resume attempt");
            }
        }

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("installedBy", context.getInstalledBy());
        metadata.put("installedOn", now());
        metadata.put("errorCode", null);
        metadata.put("errorMessage", null);

        MigrationLockSession.checkBoundary();
        boolean repeatable = MigrationVersionComparator.isRepeatable(version);
        int newAttempt = store.beginRepairApply(version, history.getState(), oldAttempt,
                repeatable, metadata);
        // MIGRATION_STARTED (Appendix A #3): the repair resume's own RUNNING edge
        emitMigrationEvent(context, MigrationEventType.MIGRATION_STARTED, version,
                history.getState(), LedgerStates.RUNNING, null, null);
        long start = CoreMetrics.currentTimeMillis();

        for (int i = 0; i < prepared.size(); i++) {
            MigrationLockSession.checkBoundary();
            PreparedChange pc = prepared.get(i);
            NopDbMigrationChange changeRow = newChangeRow(store, version, newAttempt, newAttempt,
                    LedgerRunKind.APPLY, i, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            emitChangeEvent(context, MigrationEventType.CHANGE_STARTED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), "-", LedgerStates.RUNNING,
                    null, null);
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
                if (i < firstIncomplete) {
                    throw new NopException(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE)
                            .param(ARG_ACTION, action.name())
                            .param(ARG_VERSION, version)
                            .param(ARG_STATE, history.getState())
                            .param(ARG_ATTEMPT, newAttempt)
                            .param(ARG_ATTEMPT_KIND, history.getAttemptKind())
                            .param(ARG_DETAIL, "the guard of the previously successful change "
                                    + pc.getChangeId() + " no longer proves the effect: "
                                    + (guard == null ? "no guard" : guard.getResult())
                                    + "; it is never executed a second time")
                            .param(ARG_REPAIR_OPTIONS, "");
                }
                if (i == firstIncomplete && oldFirst != null
                        && !LedgerStates.SKIPPED.equals(oldFirst.getState())
                        && (guard == null || guard.getResult() != GuardResult.SATISFIED)) {
                    if (guard == null || guard.getResult() != GuardResult.UNSATISFIED) {
                        throw new NopException(ERR_DB_MIGRATION_REPAIR_NOT_APPLICABLE)
                                .param(ARG_ACTION, action.name())
                                .param(ARG_VERSION, version)
                                .param(ARG_STATE, history.getState())
                                .param(ARG_ATTEMPT, newAttempt)
                                .param(ARG_ATTEMPT_KIND, history.getAttemptKind())
                                .param(ARG_DETAIL, "the guard of the retried change " + pc.getChangeId()
                                        + " does not prove that a retry is safe: "
                                        + (guard == null ? "no guard" : guard.getResult()))
                                .param(ARG_REPAIR_OPTIONS, "");
                    }
                }
                captureBeforeImage(session, store, changeRow, pc.getChange(), version, i, context);
                executeChange(pc.getChange(), context, renderer, version, i);
            } catch (Exception failure) {
                if (MigrationLockSession.isLockLost(failure)) {
                    throw NopException.adapt(failure);
                }
                store.finishChange(changeRow, LedgerStates.FAILED,
                        CoreMetrics.currentTimeMillis() - changeStart, errorCode(failure),
                        errorMessage(failure));
                emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version,
                        changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                        LedgerStates.FAILED, CoreMetrics.currentTimeMillis() - changeStart,
                        errorCode(failure));
                insertSkipped(store, version, newAttempt, newAttempt, LedgerRunKind.APPLY, prepared, i + 1);
                store.finishApply(version, newAttempt, LedgerStates.DIRTY,
                        CoreMetrics.currentTimeMillis() - start, errorCode(failure), errorMessage(failure));
                emitMigrationEvent(context, MigrationEventType.MIGRATION_DIRTY, version,
                        history.getState(), LedgerStates.DIRTY,
                        CoreMetrics.currentTimeMillis() - start, errorCode(failure));
                throw resumeUnitFailed(residue, pc, failure, recoveryGate);
            }
            coordinator.assertQuerySpaceIdentity();
            MigrationLockSession.checkBoundary();
            captureSourceEvidence(store, changeRow, pc.getChange(), context);
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
            emitChangeEvent(context, MigrationEventType.CHANGE_SUCCEEDED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                    LedgerStates.SUCCEEDED, CoreMetrics.currentTimeMillis() - changeStart, null);
        }

        MigrationLockSession.checkBoundary();
        long executionTime = CoreMetrics.currentTimeMillis() - start;
        store.finishApply(version, newAttempt, LedgerStates.SUCCEEDED, executionTime, null, null);
        emitMigrationEvent(context, MigrationEventType.MIGRATION_SUCCEEDED, version,
                history.getState(), LedgerStates.SUCCEEDED, executionTime, null);

        MigrationRepairResult result = new MigrationRepairResult();
        result.setSourceState(history.getState());
        result.setTerminalState(LedgerStates.SUCCEEDED);
        result.setAttempt(newAttempt);
        result.setDetail("resumed from index 0 of the whole changeset in attempt " + newAttempt);
        for (NopDbMigrationChange row : store.loadChanges(version, newAttempt)) {
            result.addChangeId(row.getChangeId());
        }
        return result;
    }

    /**
     * Validates the whole resume plan <b>before</b> any attempt is allocated or any row is
     * written. Every rejection here leaves the ledger untouched.
     */
    private void requireResumePlan(RepairOption.Kind action, DbMigrationModel migration,
                                   NopDbMigrationHistory history, MigrationLedgerResidue residue,
                                   List<NopDbMigrationChange> oldRows, List<PreparedChange> prepared,
                                   int firstIncomplete, MigrationContext context,
                                   MigrationTransactionCoordinator coordinator,
                                   MigrationRecoveryGate recoveryGate) {
        String version = migration.getVersion();
        // The reuse of the decision table already proves the model identity and P1 checksum.
        if (coordinator.isDdlTransactionSupported()) {
            throw repairNotApplicable(action, version, history,
                    "the dialect supports DDL transactions: a repair resume executes no DDL outside a unit "
                            + "transaction; use migrate to re-run the migration",
                    repairOptions(recoveryGate, residue, migration, context));
        }

        for (int i = 0; i < firstIncomplete; i++) {
            GuardOutcome guard = evaluateGuard(prepared.get(i).getChange(), context, version, i);
            if (guard == null || guard.getResult() != GuardResult.SATISFIED) {
                throw repairNotApplicable(action, version, history,
                        "the previously successful change " + prepared.get(i).getChangeId()
                                + " is not guard-proven satisfied ("
                                + (guard == null ? "no guard" : guard.getResult())
                                + "): replaying it could apply it twice",
                        repairOptions(recoveryGate, residue, migration, context));
            }
        }

        NopDbMigrationChange first = oldRowAt(oldRows, firstIncomplete);
        if (first == null || LedgerStates.SKIPPED.equals(first.getState())) {
            return;
        }
        IMigrationChangeHandler handler = handlerRegistry.require(first.getChangeType(), version,
                firstIncomplete, first.getChangeId());
        ChangeDeclarations declarations = handler.getDeclarations();
        if (declarations.getGuardKind() == null || declarations.getGuardKind() == GuardKind.NONE) {
            throw repairNotApplicable(action, version, history,
                    "the change " + first.getChangeId() + " declares no guard: there is no evidence "
                            + "that its effect was reached",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        GuardOutcome guard = evaluateGuard(prepared.get(firstIncomplete).getChange(), context,
                version, firstIncomplete);
        if (guard == null) {
            throw repairNotApplicable(action, version, history,
                    "the guard of the change " + first.getChangeId() + " returned no outcome",
                    repairOptions(recoveryGate, residue, migration, context));
        }
        switch (guard.getResult()) {
            case SATISFIED:
                break;
            case UNSATISFIED:
                if (declarations.getAtomicity() != Atomicity.SINGLE_STATEMENT) {
                    throw repairNotApplicable(action, version, history,
                            "the change " + first.getChangeId() + " may render several statements: a "
                                    + "partial completion is possible, so it is not retried",
                            repairOptions(recoveryGate, residue, migration, context));
                }
                ReplayClass replayClass = declarations.getReplayClass();
                if (replayClass != ReplayClass.GUARDED && replayClass != ReplayClass.REPLAY_SAFE) {
                    throw repairNotApplicable(action, version, history,
                            "the change " + first.getChangeId() + " is " + replayClass
                                    + ": it is never replayed",
                            repairOptions(recoveryGate, residue, migration, context));
                }
                break;
            case CONFLICT:
                throw repairNotApplicable(action, version, history,
                        "the guard of the change " + first.getChangeId() + " reports CONFLICT: expected "
                                + guard.getExpected() + ", actual " + guard.getActual(),
                        repairOptions(recoveryGate, residue, migration, context));
            case UNKNOWN:
            default:
                throw repairNotApplicable(action, version, history,
                        "the guard of the change " + first.getChangeId()
                                + " can not decide whether the effect was reached: " + guard.getActual(),
                        repairOptions(recoveryGate, residue, migration, context));
        }
        for (NopDbMigrationChange later : oldRows) {
            if (later.getChangeOrder() > firstIncomplete) {
                throw repairNotApplicable(action, version, history,
                        "the change " + later.getChangeId() + " at position " + later.getChangeOrder()
                                + " is recorded after the first incomplete change " + first.getChangeId()
                                + ": a retry must not skip an already recorded position",
                        repairOptions(recoveryGate, residue, migration, context));
            }
        }
    }

    private static NopDbMigrationChange oldRowAt(List<NopDbMigrationChange> rows, int order) {
        for (NopDbMigrationChange row : rows) {
            if (row.getChangeOrder() != null && row.getChangeOrder() == order) {
                return row;
            }
        }
        return null;
    }

    private static int firstIncompleteIndex(List<NopDbMigrationChange> oldRows, int modelSize) {
        for (int i = 0; i < modelSize; i++) {
            NopDbMigrationChange row = oldRowAt(oldRows, i);
            if (row == null || !MigrationLedgerResidue.isSuccess(row.getState())) {
                return i;
            }
        }
        return modelSize;
    }

    private static List<NopDbMigrationChange> applyRows(List<NopDbMigrationChange> rows) {
        List<NopDbMigrationChange> forward = new ArrayList<>();
        for (NopDbMigrationChange row : rows) {
            if (LedgerRunKind.APPLY.name().equals(row.getRunKind())) {
                forward.add(row);
            }
        }
        forward.sort(Comparator.comparingInt(
                row -> row.getChangeOrder() == null ? 0 : row.getChangeOrder()));
        return forward;
    }

    /**
     * Multi-version rollback of the selected applied versions (plan D8/D9/D10).
     *
     * <p>The whole command holds the migration lock: selection, the state gate, the
     * per-version precheck and every rollback run happen in one critical section. Each
     * selected version gets its own {@code ROLLBACK} attempt; the forward rows are only
     * marked {@code COMPENSATED} with {@code compensated_by_attempt} and never overwritten.
     * A failed version leaves the history row {@code DIRTY} and stops the command: earlier
     * versions are not rolled back.</p>
     */
    public MigrationResult rollback(RollbackSelection selection, MigrationContext context) {
        if (context != null && context.isFake()) {
            // D9/M6: fake rollback is version-addressed only; it never runs the normal
            // selector / state gate / latest check, so another selector is rejected here.
            throw fakeNotApplicable("cancel", selection == null ? null : selection.getVersion(),
                    null, null, "fake rollback accepts only the --version V selector");
        }
        requireRollbackSelection(selection);
        return rollbackSelection(selection, context);
    }

    /**
     * Read-only preview of a rollback (plan D11): it computes the same selection, precheck,
     * inverse set and destructive verdict as the real run, executes nothing and writes
     * nothing. Per design 04 §8.5 it is a non-command and takes no whole-command lock, but
     * it reads the primary database. Blocking findings are aggregated instead of thrown.
     */
    public RollbackPlan planRollback(RollbackSelection selection, MigrationContext context) {
        requireRollbackSelection(selection);
        if (context == null) {
            throw new IllegalArgumentException("the migration context must not be null");
        }
        IJdbcTemplate jdbcTemplate = context.getJdbcTemplate();
        if (jdbcTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, context.getQuerySpace());
        }
        String querySpace = MigrationQuerySpaceOrder.normalize(context.getQuerySpace());
        context.setQuerySpace(querySpace);
        IDialect dialect = jdbcTemplate.getDialectForQuerySpace(querySpace);
        if (dialect == null) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, querySpace);
        }
        return ReadWriteHint.runWithPrimary(() -> QuerySpaceEnv.runWithQuerySpace(querySpace,
                () -> doPlanRollback(selection, context, dialect)));
    }

    @Override
    public MigrationResult rollback(String version, MigrationContext context) {
        if (StringHelper.isBlank(version)) {
            throw new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED);
        }
        if (context != null && context.isFake()) {
            // D9/M6: the fake variant only looks the version up and applies the reverse
            // gate; it does not use the normal selector, state gate or latest requirement.
            return rollbackFake(version, context);
        }
        return rollbackSelection(RollbackSelection.version(version), context);
    }

    /**
     * {@code rollback --fake --version V} (plan D9, design 04 §7.6): cancels a fake marker
     * without executing an inverse operation.
     *
     * <p>Only V is looked up: the normal rollback selector, state gate and the "latest
     * applied" requirement are not used, so a non-latest fake marker can be cancelled too.
     * The row must be {@code SUCCEEDED+fake} or a non-baseline {@code MARKED_RAN}. Cancelling
     * a {@code SUCCEEDED+fake} row requires {@code --confirm}; the audit records the inferred
     * source (change rows exist → {@code REPAIR_MARK_APPLIED}, otherwise
     * {@code MIGRATE_FAKE}). Only the marker is changed: no ROLLBACK attempt, no inverse
     * operation and no change row.</p>
     */
    private MigrationResult rollbackFake(String version, MigrationContext context) {
        return withCommandLock("rollback-fake", context, coordinator -> coordinator.runSuspended(() ->
                doRollbackFake(version, context)));
    }

    private MigrationResult doRollbackFake(String version, MigrationContext context) {
        // F6/M4: the read-only upgrade gate comes first
        checkLedgerUpgradeGate(context);
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                context.getQuerySpace());
        MigrationCommandSession session = newCommandSession(context, store);
        MigrationRecoveryGate recoveryGate = newRecoveryGate(store, session);

        // the read-only residue check runs before the row gate: any residue (including
        // ROLLING_BACK) is the exit-code-3 MIGRATION_DIRTY error
        MigrationRecoveryScan recoveryScan = recoveryGate.scan();
        if (recoveryScan.hasResidues()) {
            throw recoveryGate.blockingError(recoveryScan);
        }

        NopDbMigrationHistory row = store.loadHistory(version);
        if (row == null) {
            throw new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED)
                    .param(ARG_VERSION, version)
                    .param(ARG_STATE, "none")
                    .param(ARG_DETAIL, "no history row exists for the version");
        }
        LedgerStateMachine.requireKnownHistoryState(row.getState(),
                MigrationLedgerModel.HISTORY_TABLE_NAME);
        int attempt = requireAttempt(row);

        String state = row.getState();
        if (Boolean.TRUE.equals(row.getBaseline())) {
            throw fakeNotApplicable("cancel", version, state, row.getAttempt(),
                    "a baseline row is not a fake marker");
        }
        boolean fakeSucceeded = LedgerStates.SUCCEEDED.equals(state)
                && Boolean.TRUE.equals(row.getFake());
        boolean markedRan = LedgerStates.MARKED_RAN.equals(state);
        if (!fakeSucceeded && !markedRan) {
            throw fakeNotApplicable("cancel", version, state, row.getAttempt(),
                    "only a SUCCEEDED+fake or a non-baseline MARKED_RAN row can be cancelled");
        }
        if (fakeSucceeded && !context.isFakeConfirmed()) {
            throw new NopException(ERR_DB_MIGRATION_FAKE_CONFIRMATION_REQUIRED)
                    .param(ARG_VERSION, version);
        }

        // inferred source, for the audit only: it never decides whether a confirmation is
        // required (a SUCCEEDED+fake row always is)
        String source;
        if (fakeSucceeded) {
            source = store.loadChanges(version, attempt).isEmpty()
                    ? "MIGRATE_FAKE" : "REPAIR_MARK_APPLIED";
        } else {
            source = "MARKED_RAN";
        }

        MigrationLockSession.checkBoundary();
        if (fakeSucceeded) {
            store.unmarkFakeApplied(version, attempt);
        } else {
            store.unmarkMarkedRan(version, attempt);
        }
        // the FAKE audit event of rollback --fake (Appendix A #14): at the reverse marker write
        emitAuditEvent(context, MigrationEventType.FAKE, version, LedgerStates.PENDING, 0L, null);

        MigrationResult result = new MigrationResult();
        MigrationRecord record = new MigrationRecord();
        record.setVersion(version);
        record.setDescription(row.getDescription());
        record.setType(row.getType());
        record.setState(LedgerStates.PENDING);
        record.setAttempt(row.getAttempt());
        record.setAttemptKind(row.getAttemptKind());
        record.setApplyAttempt(row.getApplyAttempt());
        record.setExecutionTime(0L);
        result.addRecord(record);
        // PENDING is the intended terminal state of a cancelled marker, not a failure
        result.setSuccess(true);

        LOG.info("nop.db.migration.fake-unmarked: version={}, previousState={}, attempt={}, "
                        + "source={}, confirmed={}, installedBy={}",
                version, state, attempt, source, context.isFakeConfirmed(), context.getInstalledBy());
        return result;
    }

    private MigrationResult rollbackSelection(RollbackSelection selection, MigrationContext context) {
        return withCommandLock("rollback", context, coordinator -> coordinator.runSuspended(() -> {
            IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
            return doRollbackSelected(selection, context, renderer);
        }));
    }

    /**
     * Rollback of one applied migration addressed by its model (design 01 §5.3, design 04
     * §6.3, D10). It is the model-level entry of the rollback run: the history row must be
     * {@code SUCCEEDED}, the inverse set is resolved by the single resolver and each inverse
     * operation is a {@code ROLLBACK} change row that marks its forward row
     * {@code COMPENSATED}. The forward rows are never overwritten or deleted.
     */
    public MigrationResult rollback(DbMigrationModel migration, MigrationContext context) {
        Objects.requireNonNull(migration, "migration must not be null");
        validateModelForCommand(migration);
        return withCommandLock("rollback", context, coordinator -> coordinator.runSuspended(() -> {
            IMigrationRenderer renderer = newRenderer(context, coordinator.getDialect());
            MigrationHistoryManager historyManager = newHistoryManager(context);
            historyManager.ensureHistoryTableExists(context.getDialect());
            MigrationLedgerStore store = historyManager.getLedgerStore();
            String version = migration.getVersion();
            NopDbMigrationHistory historyRow = store.loadHistory(version);
            if (historyRow == null) {
                throw new NopException(ERR_DB_MIGRATION_ROLLBACK_WITHOUT_APPLIED_ATTEMPT)
                        .param(ARG_VERSION, version);
            }
            // only an applied row can be rolled back; DIRTY / ROLLED_BACK / RUNNING are typed
            // rejections (the state machine classifies the edge), never a silent no-op
            LedgerStateMachine.requireHistoryTransition(version, historyRow.getState(),
                    LedgerStates.ROLLING_BACK, false);
            MigrationCommandSession session = newCommandSession(context, store);
            RollbackRun run = new RollbackRun(false);
            buildRollbackTarget(historyRow, false, run, context, store, renderer, session, false,
                    Collections.singletonList(migration));
            if (run.hasBlockingFindings()) {
                throw run.firstBlockingError();
            }
            MigrationResult result = new MigrationResult();
            for (RollbackTarget target : run.targets) {
                MigrationResult one = executeRollbackTarget(target, context, renderer, store);
                mergeRollbackResult(result, one);
                if (!one.isSuccess()) {
                    return result;
                }
            }
            return result;
        }));
    }

    /**
     * The latest applied version of the ledger, or {@code null} when no version is applied.
     * The order is the migration version order (not the raw string order), and a history
     * state the state machine does not know is a typed failure, never "not applied".
     */
    protected String latestAppliedVersion(MigrationLedgerStore store) {
        String latest = null;
        for (NopDbMigrationHistory row : store.loadAllHistory()) {
            LedgerStateMachine.requireKnownHistoryState(row.getState(), MigrationLedgerModel.HISTORY_TABLE_NAME);
            if (!LedgerStates.isApplied(row.getState())) {
                continue;
            }
            if (latest == null || MigrationVersionComparator.compareVersions(row.getVersion(), latest) > 0) {
                latest = row.getVersion();
            }
        }
        return latest;
    }

    private static void requireRollbackSelection(RollbackSelection selection) {
        if (selection == null) {
            throw new NopException(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID)
                    .param(ARG_DETAIL, "no rollback selector was given");
        }
        if (selection.getKind() == RollbackSelection.Kind.COUNT && selection.getCount() < 1) {
            throw new NopException(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID)
                    .param(ARG_DETAIL, "the count must be at least 1: " + selection.getCount());
        }
    }

    private RollbackPlan doPlanRollback(RollbackSelection selection, MigrationContext context,
                                        IDialect dialect) {
        // the same read-only upgrade gate as the real command: a half-upgraded ledger is
        // rejected, but the preview never bootstraps (no DDL, no marker table)
        MigrationLedgerUpgrade.checkNoIncompleteUpgrade(context.getJdbcTemplate(),
                context.getQuerySpace(), MigrationLedgerModel.load());
        MigrationLedgerStore store = new MigrationLedgerStore(context.getJdbcTemplate(),
                context.getQuerySpace());
        MigrationCommandSession session = newCommandSession(context, store);
        IMigrationRenderer renderer = newRenderer(context, dialect);
        return buildRollbackRun(selection, context, store, renderer, session, true).toPlan();
    }

    private MigrationResult doRollbackSelected(RollbackSelection selection, MigrationContext context,
                                               IMigrationRenderer renderer) {
        MigrationHistoryManager historyManager = newHistoryManager(context);
        // read-only gate first: a rejected command must not touch the ledger, not even the
        // bootstrap DDL
        MigrationLedgerUpgrade.checkNoIncompleteUpgrade(context.getJdbcTemplate(),
                context.getQuerySpace(), historyManager.getLedgerModel());
        MigrationLedgerStore store = historyManager.getLedgerStore();
        MigrationCommandSession session = newCommandSession(context, store);

        RollbackRun run = buildRollbackRun(selection, context, store, renderer, session, false);
        if (run.hasBlockingFindings()) {
            throw run.firstBlockingError();
        }
        for (String note : run.notes) {
            LOG.info("nop.db.migration.rollback-selection: {}", note);
        }

        // bootstrap only once the command is known to be executable: a rejected
        // selection/precheck writes zero ledger rows and zero DDL
        historyManager.ensureHistoryTableExists(context.getDialect());

        MigrationResult result = new MigrationResult();
        for (RollbackTarget target : run.targets) {
            MigrationResult one = executeRollbackTarget(target, context, renderer, store);
            mergeRollbackResult(result, one);
            if (!one.isSuccess()) {
                // DIRTY always stops: earlier versions are never rolled back, and failFast /
                // failOnError can not cross it (design 04 §6.1, plan D10)
                return result;
            }
        }
        return result;
    }

    private static void mergeRollbackResult(MigrationResult target, MigrationResult one) {
        // a ROLLED_BACK record is not an "applied" state, so MigrationRecord.isSuccess()
        // is false for it; the run result carries the command outcome explicitly and the
        // merge must not downgrade a successful rollback run to a failed one
        target.getRecords().addAll(one.getRecords());
        if (!one.isSuccess()) {
            target.setSuccess(false);
        }
        if (one.getErrorMessage() != null) {
            target.setErrorMessage(one.getErrorMessage());
        }
    }

    // ------------------------------------------------------------------
    // selection, state gate and precheck (plan D8/D9)
    // ------------------------------------------------------------------

    private RollbackRun buildRollbackRun(RollbackSelection selection, MigrationContext context,
                                         MigrationLedgerStore store, IMigrationRenderer renderer,
                                         MigrationCommandSession session, boolean dryRun) {
        RollbackRun run = new RollbackRun(dryRun);
        List<NopDbMigrationHistory> all = store.loadAllHistory();
        for (NopDbMigrationHistory row : all) {
            LedgerStateMachine.requireKnownHistoryState(row.getState(),
                    MigrationLedgerModel.HISTORY_TABLE_NAME);
        }

        List<NopDbMigrationHistory> eligible = new ArrayList<>();
        for (NopDbMigrationHistory row : all) {
            if (Boolean.TRUE.equals(row.getBaseline())) {
                // a baseline row is a marker of an existing schema, not an executed migration:
                // it never participates in a rollback and never blocks one (design 04 §7.3)
                run.note("baseline " + row.getVersion() + " is excluded from the rollback selection");
                continue;
            }
            eligible.add(row);
        }
        eligible.sort((a, b) -> MigrationVersionComparator.compareVersions(
                b.getVersion(), a.getVersion()));
        List<NopDbMigrationHistory> applied = new ArrayList<>();
        for (NopDbMigrationHistory row : eligible) {
            if (LedgerStates.isApplied(row.getState())) {
                applied.add(row);
            }
        }

        List<NopDbMigrationHistory> selected = new ArrayList<>();
        NopDbMigrationHistory resumeRow = null;
        String lowerBound = null;
        boolean lowerInclusive = true;
        List<DbMigrationModel> migrations = null;
        // selection findings are reported only after the state gate: a residual row
        // (DIRTY / RUNNING / fake) is the more specific reason for the same rejection
        List<NopException> deferredSelectionErrors = new ArrayList<>();

        switch (selection.getKind()) {
            case LAST: {
                if (applied.isEmpty()) {
                    deferredSelectionErrors.add(
                            selectionError("--last selects nothing: no applied migration exists"));
                    break;
                }
                selected.add(applied.get(0));
                lowerBound = applied.get(0).getVersion();
                break;
            }
            case COUNT: {
                int count = selection.getCount();
                if (applied.size() < count) {
                    deferredSelectionErrors.add(selectionError("--count " + count + " exceeds the "
                            + applied.size() + " applied migration(s)"));
                    break;
                }
                selected.addAll(applied.subList(0, count));
                lowerBound = selected.get(selected.size() - 1).getVersion();
                break;
            }
            case TO: {
                String version = selection.getVersion();
                if (StringHelper.isBlank(version)) {
                    run.block(new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED));
                    break;
                }
                migrations = resolveMigrationsForRollback(context, run, dryRun);
                if (migrations == null) {
                    break;
                }
                boolean known = false;
                for (NopDbMigrationHistory row : all) {
                    if (version.equals(row.getVersion())) {
                        known = true;
                        break;
                    }
                }
                for (DbMigrationModel migration : migrations) {
                    if (version.equals(migration.getVersion())) {
                        known = true;
                        break;
                    }
                }
                if (!known) {
                    run.block(selectionError("--to " + version + " names no known version "
                            + "(neither applied in the ledger nor present in the migration locations)"));
                    break;
                }
                for (NopDbMigrationHistory row : applied) {
                    if (MigrationVersionComparator.compareVersions(row.getVersion(), version) > 0) {
                        selected.add(row);
                    }
                }
                if (selected.isEmpty()) {
                    deferredSelectionErrors.add(selectionError("--to " + version
                            + " selects no applied migration above it"));
                }
                lowerBound = version;
                lowerInclusive = false;
                break;
            }
            case VERSION:
            default: {
                String version = selection.getVersion();
                if (StringHelper.isBlank(version)) {
                    run.block(new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_REQUIRED));
                    break;
                }
                // the legacy entry keeps its critical section order: latest check, model
                // resolution, latest check again (a writer that bypassed the lock is rejected)
                NopException rejected = rollbackCandidateError(version, store.loadHistory(version),
                        latestAppliedVersion(store));
                if (rejected != null) {
                    run.block(rejected);
                    break;
                }
                migrations = resolveMigrationsForRollback(context, run, dryRun);
                if (migrations == null) {
                    break;
                }
                NopDbMigrationHistory row = store.loadHistory(version);
                rejected = rollbackCandidateError(version, row, latestAppliedVersion(store));
                if (rejected != null) {
                    run.block(rejected);
                    break;
                }
                if (LedgerStates.ROLLING_BACK.equals(row.getState())) {
                    NopException notResumable = rollbackResumeError(version, row, store);
                    if (notResumable != null) {
                        run.block(notResumable);
                        break;
                    }
                    resumeRow = row;
                }
                selected.add(row);
                lowerBound = version;
                lowerInclusive = false;
                break;
            }
        }

        for (NopDbMigrationHistory row : eligible) {
            int compared = lowerBound == null ? 1
                    : MigrationVersionComparator.compareVersions(row.getVersion(), lowerBound);
            boolean gated = lowerInclusive ? compared >= 0 : compared > 0;
            if (gated) {
                gateRollbackHistoryRow(row, row == resumeRow, run);
            }
        }
        if (run.errors.isEmpty()) {
            for (NopException deferred : deferredSelectionErrors) {
                run.block(deferred);
            }
        }
        if (run.hasBlockingFindings()) {
            return run;
        }
        if (migrations == null) {
            migrations = resolveMigrationsForRollback(context, run, dryRun);
            if (migrations == null) {
                return run;
            }
        }
        for (NopDbMigrationHistory row : selected) {
            buildRollbackTarget(row, row == resumeRow, run, context, store, renderer, session,
                    dryRun, migrations);
        }
        return run;
    }

    private List<DbMigrationModel> resolveMigrationsForRollback(MigrationContext context,
                                                                RollbackRun run, boolean dryRun) {
        try {
            return resolveMigrations(context);
        } catch (RuntimeException e) {
            if (!dryRun) {
                throw e;
            }
            run.block(new NopException(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID)
                    .param(ARG_DETAIL, "the migration locations can not be resolved: " + e.getMessage()));
            return null;
        }
    }

    private NopException rollbackCandidateError(String version, NopDbMigrationHistory row,
                                                String latestVersion) {
        if (row == null) {
            return new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED)
                    .param(ARG_VERSION, version)
                    .param(ARG_STATE, "none")
                    .param(ARG_DETAIL, "no history row exists for the version");
        }
        String state = row.getState();
        if (LedgerStates.ROLLING_BACK.equals(state)) {
            // re-entry into a crashed rollback run is decided by rollbackResumeError
            return null;
        }
        if (!LedgerStates.isApplied(state)) {
            if (LedgerStates.DIRTY.equals(state)) {
                return new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY)
                        .param(ARG_VERSION, version)
                        .param(ARG_STATE, state)
                        .param(ARG_ATTEMPT, row.getAttempt())
                        .param(ARG_DETAIL, "the version is DIRTY: run repair (--compensate / "
                                + "--remove-failed / --mark-applied) or --resume before rolling back");
            }
            return new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_APPLIED)
                    .param(ARG_VERSION, version)
                    .param(ARG_STATE, state)
                    .param(ARG_DETAIL, "the history row is not in an applied state");
        }
        if (Boolean.TRUE.equals(row.getFake()) || LedgerStates.MARKED_RAN.equals(state)) {
            return rollbackStateError(version, state,
                    "the row was marked as applied without executing it (fake)",
                    "if the database really has no effect, cancel the marker with "
                            + "`rollback --fake --version " + version + "` (a SUCCEEDED+fake row "
                            + "also needs --confirm), or have a DBA correct the ledger with an "
                            + "audit record");
        }
        if (!version.equals(latestVersion)) {
            return new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_NOT_LATEST)
                    .param(ARG_VERSION, version)
                    .param(ARG_LATEST_VERSION, latestVersion == null ? "none" : latestVersion);
        }
        return null;
    }

    /**
     * The {@code --version} re-entry into a crashed rollback (plan D10): the history row is
     * {@code ROLLING_BACK} of a ROLLBACK run and no inverse operation is left {@code RUNNING}.
     */
    private NopException rollbackResumeError(String version, NopDbMigrationHistory row,
                                             MigrationLedgerStore store) {
        if (!LedgerRunKind.ROLLBACK.name().equals(row.getAttemptKind())) {
            return rollbackStateError(version, row.getState(),
                    "the ROLLING_BACK row is not a rollback run (attempt_kind="
                            + row.getAttemptKind() + ")",
                    "run the recovery of the migration (repair) before rolling back");
        }
        if (row.getAttempt() == null || row.getAttempt() <= 0) {
            return rollbackStateError(version, row.getState(),
                    "the ROLLING_BACK row has no attempt to resume", "run repair");
        }
        for (NopDbMigrationChange change : store.loadChanges(version, row.getAttempt())) {
            if (!LedgerRunKind.ROLLBACK.name().equals(change.getRunKind())) {
                continue;
            }
            if (LedgerStates.RUNNING.equals(change.getState())) {
                return rollbackStateError(version, row.getState(),
                        "the inverse change " + change.getChangeId() + " is still RUNNING",
                        "resolve the RUNNING inverse row (repair / recovery) before resuming");
            }
            if (LedgerStates.FAILED.equals(change.getState())) {
                return rollbackStateError(version, row.getState(),
                        "the inverse change " + change.getChangeId() + " is FAILED",
                        "repair the failed rollback before resuming");
            }
        }
        return null;
    }

    /**
     * The state gate of one history row above the selection lower bound (plan D9). A
     * baseline row never reaches it; every other state is either explicitly allowed or a
     * typed rejection with an executable path.
     */
    private void gateRollbackHistoryRow(NopDbMigrationHistory row, boolean resumeRow,
                                        RollbackRun run) {
        String version = row.getVersion();
        String state = row.getState();
        if (Boolean.TRUE.equals(row.getFake()) || LedgerStates.MARKED_RAN.equals(state)) {
            run.block(rollbackStateError(version, state,
                    "the row was marked as applied without executing it (fake), so it has no "
                            + "database effect to compensate",
                    "if the database really has no effect, cancel the marker with "
                            + "`rollback --fake --version " + version + "` (a SUCCEEDED+fake row "
                            + "also needs --confirm), or have a DBA correct the ledger with an "
                            + "audit record"));
            return;
        }
        if (LedgerStates.SUCCEEDED.equals(state)) {
            return;
        }
        if (LedgerStates.ROLLED_BACK.equals(state) || LedgerStates.PENDING.equals(state)) {
            // not applied: no database effect of an applied attempt to undo
            run.note("history row " + version + " is " + state
                    + " and is not part of the applied set");
            return;
        }
        if (LedgerStates.DIRTY.equals(state)) {
            run.block(new NopException(ERR_DB_MIGRATION_MIGRATION_DIRTY)
                    .param(ARG_VERSION, version)
                    .param(ARG_STATE, state)
                    .param(ARG_ATTEMPT, row.getAttempt())
                    .param(ARG_DETAIL, "the version is DIRTY: it is not rolled back implicitly; "
                            + "run repair (--compensate / --remove-failed / --mark-applied) or --resume first"));
            return;
        }
        if (LedgerStates.ROLLING_BACK.equals(state)) {
            if (resumeRow) {
                return;
            }
            run.block(rollbackStateError(version, state,
                    "another rollback run of the version is unfinished",
                    "resume it with `rollback --version " + version
                            + "` (or resolve it with repair) before rolling back a newer version"));
            return;
        }
        if (LedgerStates.RUNNING.equals(state)) {
            run.block(rollbackStateError(version, state,
                    "the migration is RUNNING", "resolve the RUNNING row (repair / recovery) first"));
            return;
        }
        if (LedgerStates.FAILED.equals(state)) {
            run.block(rollbackStateError(version, state,
                    "the migration is FAILED", "run repair (--remove-failed / --resume) first"));
            return;
        }
        run.block(rollbackStateError(version, state, "the state is not rollbackable", "run repair"));
    }

    private void buildRollbackTarget(NopDbMigrationHistory history, boolean resume,
                                     RollbackRun run, MigrationContext context,
                                     MigrationLedgerStore store, IMigrationRenderer renderer,
                                     MigrationCommandSession session, boolean dryRun,
                                     List<DbMigrationModel> migrations) {
        String version = history.getVersion();
        int forwardAttempt = history.getApplyAttempt() != null
                ? history.getApplyAttempt() : requireAttempt(history);

        List<NopDbMigrationChange> forwardRows = new ArrayList<>(
                store.loadChanges(version, forwardAttempt));
        forwardRows.removeIf(row -> !LedgerRunKind.APPLY.name().equals(row.getRunKind()));
        forwardRows.sort(Comparator.comparingInt(
                row -> row.getChangeOrder() == null ? 0 : row.getChangeOrder()));

        for (int i = 0; i < forwardRows.size(); i++) {
            NopDbMigrationChange row = forwardRows.get(i);
            if (row.getChangeOrder() == null || row.getChangeOrder() != i) {
                run.block(targetError(version, row.getChangeId(),
                        "the forward change rows are not contiguous from position 0: expected "
                                + i + " but found " + row.getChangeOrder(),
                        "repair the ledger before rolling back"));
                return;
            }
        }

        Set<Integer> skipped = new java.util.LinkedHashSet<>();
        for (NopDbMigrationChange row : forwardRows) {
            String state = row.getState();
            if (LedgerStates.ALREADY_SATISFIED.equals(state)
                    || (resume && LedgerStates.COMPENSATED.equals(state))) {
                // already consumed at apply time / already compensated: no inverse, no state change
                skipped.add(row.getChangeOrder());
                continue;
            }
            if (LedgerStates.SUCCEEDED.equals(state)) {
                continue;
            }
            run.block(targetError(version, row.getChangeId(),
                    "the forward change is " + state + ", not SUCCEEDED / ALREADY_SATISFIED",
                    "repair the attempt before rolling it back"));
            return;
        }

        DbMigrationModel migration = null;
        int matches = 0;
        for (DbMigrationModel candidate : migrations) {
            if (version.equals(candidate.getVersion())) {
                matches++;
                if (migration == null) {
                    migration = candidate;
                }
            }
        }
        if (matches > 1) {
            run.block(new NopException(ERR_DB_MIGRATION_ROLLBACK_VERSION_AMBIGUOUS)
                    .param(ARG_VERSION, version)
                    .param(ARG_DETAIL, matches + " migration models share the version; use a "
                            + "single migration location for a version-addressed rollback"));
            return;
        }
        if (migration == null) {
            run.block(rollbackImpossible(version, "no migration model is available for the version"));
            return;
        }

        // the preview computes the plan as an authorized run would see it; a destructive
        // inverse is then only annotated, never silently permitted
        boolean allowDestructive = dryRun || context.isAllowDestructiveRollback();
        InverseChangeResolver resolver = new InverseChangeResolver(handlerRegistry);
        InverseResolutionContext resolutionContext = new InverseResolutionContext(forwardAttempt,
                allowDestructive, session.getBeforeImageProvider(),
                context.getOrmTemplate() == null ? null : context.getOrmTemplate().getOrmModel(),
                skipped);
        InverseResolution resolution;
        if (forwardRows.isEmpty()) {
            // imported v1 history row: no forward change rows, only an explicit <rollback>
            resolution = resolver.resolveImported(migration, resolutionContext);
        } else {
            List<DbChangeModel> changeset = migration.getChangeset() == null
                    ? Collections.emptyList() : migration.getChangeset();
            resolution = resolver.resolve(migration, changeset, forwardRows.size(),
                    resolutionContext);
        }

        if (resolution.hasIssues()) {
            run.block(inverseResolutionFailed(version, resolution));
        } else {
            for (int i = 0; i < resolution.getInverseChanges().size(); i++) {
                DbChangeModel inverse = resolution.getInverseChanges().get(i);
                IMigrationChangeHandler handler = handlerRegistry.get(inverse.getType());
                if (handler instanceof IExecutionOnlyProbe
                        && ((IExecutionOnlyProbe) handler).isExecutionOnlyProbe()) {
                    // the legacy probe seam executes directly and renders no statement
                    continue;
                }
                try {
                    renderer.render(inverse, version, resolution.getPairingPositions().get(i));
                } catch (RuntimeException e) {
                    run.block(targetError(version, inverse.getId(),
                            "the inverse can not be rendered: " + e,
                            "declare an explicit <rollback> or remove the unsupported change").cause(e));
                }
            }
        }

        RollbackTarget target = new RollbackTarget(migration, history, forwardAttempt,
                resume ? history.getAttempt() : 0, resume, forwardRows, resolution);
        run.targets.add(target);
        if (dryRun) {
            addRollbackPlanEntries(run, target, context, session);
        }
    }

    private void addRollbackPlanEntries(RollbackRun run, RollbackTarget target,
                                        MigrationContext context, MigrationCommandSession session) {
        String version = target.getMigration().getVersion();
        List<NopDbMigrationChange> forwardRows = target.getForwardRows();
        InverseResolution resolution = target.getResolution();
        int size = forwardRows.size();
        for (int position = size - 1; position >= 0; position--) {
            NopDbMigrationChange forward = forwardRows.get(position);
            int forwardIndex = size - 1 - position;
            DbChangeModel inverse = resolution.inverseFor(forwardIndex, size);
            boolean satisfied = LedgerStates.ALREADY_SATISFIED.equals(forward.getState());
            boolean compensated = LedgerStates.COMPENSATED.equals(forward.getState());
            boolean destructive = resolution.isDestructiveAt(forwardIndex);
            String problem = null;
            if (satisfied || compensated) {
                run.note("version " + version + " position " + position + " is "
                        + forward.getState() + ": no inverse runs and the forward row is not changed");
            } else if (inverse == null) {
                problem = inverseIssueDetail(resolution, forward.getChangeId());
            } else if (destructive && !context.isAllowDestructiveRollback()) {
                problem = "the real run would be rejected: the destructive inverse of "
                        + forward.getChangeId() + " needs allow-destructive-rollback";
            }
            run.entries.add(new RollbackPlan.Entry(version, target.getForwardAttempt(), position,
                    forward.getChangeId(), forward.getChangeType(), forward.getState(),
                    inverse == null ? null : inverse.getId(),
                    inverse == null ? null : inverseType(inverse),
                    destructive,
                    beforeImageStatus(session, version, target.getForwardAttempt(), forward),
                    problem));
        }
    }

    private static String inverseType(DbChangeModel inverse) {
        return inverse instanceof InverseDataChange
                ? ((InverseDataChange) inverse).getDeclaredInverseType() : inverse.getType();
    }

    private static String inverseIssueDetail(InverseResolution resolution, String changeId) {
        for (CompensabilityIssue issue : resolution.getIssues()) {
            if (changeId != null && changeId.equals(issue.getChangeId())) {
                return issue.getReason().name() + ": " + issue.getDetail();
            }
        }
        CompensabilityIssue first = resolution.getFirstIssue();
        return first == null ? "no inverse was resolved for the position without a specific reason"
                : first.getReason().name() + ": " + first.getDetail();
    }

    private String beforeImageStatus(MigrationCommandSession session, String version,
                                     int applyAttempt, NopDbMigrationChange forward) {
        IMigrationChangeHandler handler = handlerRegistry.get(forward.getChangeType());
        if (handler == null) {
            return null;
        }
        BeforeImageRequirement required = handler.getDeclarations().getBeforeImageRequirement();
        if (required == null || required == BeforeImageRequirement.NONE) {
            return null;
        }
        BeforeImage image = session.getBeforeImageProvider().lookup(
                new BeforeImageKey(version, applyAttempt, forward.getChangeId()), required);
        return image == null ? null : image.getStatus().name();
    }

    // ------------------------------------------------------------------
    // per-version execution (plan D10)
    // ------------------------------------------------------------------

    private MigrationResult executeRollbackTarget(RollbackTarget target, MigrationContext context,
                                                   IMigrationRenderer renderer,
                                                   MigrationLedgerStore store) {
        long startTime = CoreMetrics.currentTimeMillis();
        MigrationResult result = new MigrationResult();
        String version = target.getMigration().getVersion();
        int forwardAttempt = target.getForwardAttempt();
        List<NopDbMigrationChange> forwardRows = target.getForwardRows();
        List<PreparedChange> inverse = prepareChanges(version,
                target.getResolution().getInverseChanges());
        List<Integer> positions = target.getResolution().getPairingPositions();

        int rollbackAttempt;
        if (target.isResume()) {
            rollbackAttempt = target.getExistingRollbackAttempt();
        } else {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("installedBy", context.getInstalledBy());
            metadata.put("installedOn", now());
            metadata.put("errorCode", null);
            metadata.put("errorMessage", null);
            MigrationLockSession.checkBoundary();
            rollbackAttempt = store.beginRollback(version, requireAttempt(target.getHistory()), metadata);
        }

        int failedIndex = -1;
        Exception failure = null;
        for (int i = 0; i < inverse.size(); i++) {
            MigrationLockSession.checkBoundary();
            PreparedChange pc = inverse.get(i);
            int position = positions.get(i);
            NopDbMigrationChange forward = position < forwardRows.size()
                    ? forwardRows.get(forwardRows.size() - 1 - position) : null;

            // re-entrant skip: a succeeded inverse row of an earlier run for the same apply
            // attempt, or a forward row a previous run already compensated. A skip of a
            // succeeded inverse only completes the missing forward marker (never re-executes).
            if (store.existsChange(version, forwardAttempt, pc.getChangeId(),
                    LedgerRunKind.ROLLBACK.name(), LedgerStates.SUCCEEDED)) {
                if (forward != null && LedgerStates.SUCCEEDED.equals(forward.getState())) {
                    store.markCompensated(forward,
                            succeededInverseAttempt(store, version, forwardAttempt,
                                    pc.getChangeId(), rollbackAttempt));
                    emitChangeEvent(context, MigrationEventType.CHANGE_COMPENSATED, version,
                            forward.getChangeId(), forward.getChangeType(), forward.getState(),
                            LedgerStates.COMPENSATED, null, null);
                }
                continue;
            }
            if (forward != null && LedgerStates.COMPENSATED.equals(forward.getState())) {
                continue;
            }

            NopDbMigrationChange changeRow = newChangeRow(store, version, rollbackAttempt,
                    forwardAttempt, LedgerRunKind.ROLLBACK, position, pc, LedgerStates.RUNNING);
            store.insertChange(changeRow);
            emitChangeEvent(context, MigrationEventType.CHANGE_STARTED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), "-", LedgerStates.RUNNING,
                    null, null);
            long changeStart = CoreMetrics.currentTimeMillis();
            try {
                executeChange(pc.getChange(), context, renderer, version, position);
            } catch (Exception e) {
                if (MigrationLockSession.isLockLost(e)) {
                    // blocking: no result row, no compensation marking
                    throw NopException.adapt(e);
                }
                store.finishChange(changeRow, LedgerStates.FAILED,
                        CoreMetrics.currentTimeMillis() - changeStart, errorCode(e), errorMessage(e));
                emitChangeEvent(context, MigrationEventType.CHANGE_FAILED, version,
                        changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                        LedgerStates.FAILED, CoreMetrics.currentTimeMillis() - changeStart,
                        errorCode(e));
                if (forward != null) {
                    // a failed compensation never writes compensated_by_attempt
                    store.markCompensationFailed(forward);
                }
                failure = e;
                failedIndex = i;
                break;
            }
            // a lease lost during the inverse change is detected before its result is recorded
            MigrationLockSession.checkBoundary();
            store.finishChange(changeRow, LedgerStates.SUCCEEDED,
                    CoreMetrics.currentTimeMillis() - changeStart, null, null);
            emitChangeEvent(context, MigrationEventType.CHANGE_SUCCEEDED, version,
                    changeRow.getChangeId(), changeRow.getChangeType(), LedgerStates.RUNNING,
                    LedgerStates.SUCCEEDED, CoreMetrics.currentTimeMillis() - changeStart, null);
            if (forward != null) {
                // compensated_by_attempt lives on the forward row, which is never overwritten
                store.markCompensated(forward, rollbackAttempt);
                emitChangeEvent(context, MigrationEventType.CHANGE_COMPENSATED, version,
                        forward.getChangeId(), forward.getChangeType(), forward.getState(),
                        LedgerStates.COMPENSATED, null, null);
            }
        }

        long executionTime = CoreMetrics.currentTimeMillis() - startTime;
        if (failure != null) {
            if (MigrationLockSession.isLockLost(failure)) {
                throw NopException.adapt(failure);
            }
            insertSkippedInverse(store, version, rollbackAttempt, forwardAttempt, inverse,
                    positions, failedIndex + 1);
            store.finishRollback(version, rollbackAttempt, LedgerStates.DIRTY, executionTime,
                    errorCode(failure), errorMessage(failure));
            // the ROLLBACK audit event (Appendix A #11): replaces MIGRATION_* on the rollback
            // path (migration-level mutual exclusion)
            emitAuditEvent(context, MigrationEventType.ROLLBACK, version, LedgerStates.DIRTY,
                    executionTime, errorCode(failure));
            result.addRecord(rollbackRecord(target.getMigration(), rollbackAttempt, forwardAttempt,
                    LedgerStates.DIRTY, executionTime, failure, context.getInstalledBy()));
            return result;
        }

        // the commit point is a boundary too: a lost lease never writes ROLLED_BACK
        MigrationLockSession.checkBoundary();
        store.finishRollback(version, rollbackAttempt, LedgerStates.ROLLED_BACK, executionTime,
                null, null);
        emitAuditEvent(context, MigrationEventType.ROLLBACK, version, LedgerStates.ROLLED_BACK,
                executionTime, null);
        result.addRecord(rollbackRecord(target.getMigration(), rollbackAttempt, forwardAttempt,
                LedgerStates.ROLLED_BACK, executionTime, null, context.getInstalledBy()));
        result.setSuccess(true);
        return result;
    }

    private static int succeededInverseAttempt(MigrationLedgerStore store, String version,
                                               int applyAttempt, String changeId,
                                               int fallbackAttempt) {
        for (NopDbMigrationChange row : store.loadChangesByApplyAttempt(version, applyAttempt,
                LedgerRunKind.ROLLBACK.name())) {
            if (changeId.equals(row.getChangeId()) && LedgerStates.SUCCEEDED.equals(row.getState())) {
                return row.getAttempt();
            }
        }
        return fallbackAttempt;
    }

    private void insertSkippedInverse(MigrationLedgerStore store, String version, int attempt,
                                      int applyAttempt, List<PreparedChange> prepared,
                                      List<Integer> positions, int fromIndex) {
        for (int i = fromIndex; i < prepared.size(); i++) {
            store.insertChange(newChangeRow(store, version, attempt, applyAttempt,
                    LedgerRunKind.ROLLBACK, positions.get(i), prepared.get(i), LedgerStates.SKIPPED));
        }
    }

    private static NopException selectionError(String detail) {
        return new NopException(ERR_DB_MIGRATION_ROLLBACK_SELECTION_INVALID).param(ARG_DETAIL, detail);
    }

    private static NopException rollbackStateError(String version, String state, String detail,
                                                    String action) {
        return new NopException(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID)
                .param(ARG_VERSION, version)
                .param(ARG_DETAIL, detail + " (history state: " + (state == null ? "none" : state) + ")")
                .param(ARG_ACTION, action);
    }

    private static NopException targetError(String version, String changeId, String detail,
                                            String action) {
        return new NopException(ERR_DB_MIGRATION_ROLLBACK_STATE_INVALID)
                .param(ARG_VERSION, version)
                .param(ARG_DETAIL, detail + (changeId == null ? "" : " (change: " + changeId + ")"))
                .param(ARG_ACTION, action);
    }

    private static NopException inverseResolutionFailed(String version, InverseResolution resolution) {
        StringBuilder detail = new StringBuilder();
        for (CompensabilityIssue issue : resolution.getIssues()) {
            if (detail.length() > 0) {
                detail.append("; ");
            }
            detail.append(issue.getReason().name());
            if (issue.getChangeId() != null) {
                detail.append(" at change ").append(issue.getChangeId());
            }
            detail.append(": ").append(issue.getDetail());
        }
        return rollbackImpossible(version, detail.toString());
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
        // the inverse row's instant, from the same command clock (D6/M11)
        record.setInstalledOn(new java.util.Date(CoreMetrics.currentTimeMillis()));
        if (failure != null) {
            record.setErrorCode(errorCode(failure));
            record.setErrorMessage(errorMessage(failure));
        }
        return record;
    }

    /**
     * The selected versions and the outcome of the shared selection/precheck pipeline.
     */
    private static final class RollbackRun {
        final boolean dryRun;
        final List<RollbackTarget> targets = new ArrayList<>();
        final List<NopException> errors = new ArrayList<>();
        final List<RollbackPlan.Entry> entries = new ArrayList<>();
        final List<String> notes = new ArrayList<>();

        RollbackRun(boolean dryRun) {
            this.dryRun = dryRun;
        }

        void block(NopException error) {
            errors.add(error);
        }

        void note(String note) {
            notes.add(note);
        }

        boolean hasBlockingFindings() {
            return !errors.isEmpty();
        }

        NopException firstBlockingError() {
            return errors.get(0);
        }

        RollbackPlan toPlan() {
            List<String> findings = new ArrayList<>();
            for (NopException error : errors) {
                findings.add(error.getMessage());
            }
            return new RollbackPlan(entries, findings, notes);
        }
    }

    /**
     * One selected version with its resolved inverse plan. The inverse set is in execution
     * order; {@code pairingPositions.get(i)} is the reverse position of inverse {@code i}.
     */
    private static final class RollbackTarget {
        private final DbMigrationModel migration;
        private final NopDbMigrationHistory history;
        private final int forwardAttempt;
        private final int existingRollbackAttempt;
        private final boolean resume;
        private final List<NopDbMigrationChange> forwardRows;
        private final InverseResolution resolution;

        RollbackTarget(DbMigrationModel migration, NopDbMigrationHistory history,
                       int forwardAttempt, int existingRollbackAttempt, boolean resume,
                       List<NopDbMigrationChange> forwardRows, InverseResolution resolution) {
            this.migration = migration;
            this.history = history;
            this.forwardAttempt = forwardAttempt;
            this.existingRollbackAttempt = existingRollbackAttempt;
            this.resume = resume;
            this.forwardRows = forwardRows;
            this.resolution = resolution;
        }

        DbMigrationModel getMigration() {
            return migration;
        }

        NopDbMigrationHistory getHistory() {
            return history;
        }

        int getForwardAttempt() {
            return forwardAttempt;
        }

        int getExistingRollbackAttempt() {
            return existingRollbackAttempt;
        }

        boolean isResume() {
            return resume;
        }

        List<NopDbMigrationChange> getForwardRows() {
            return forwardRows;
        }

        InverseResolution getResolution() {
            return resolution;
        }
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

    /**
     * The per-command before-image session: it owns the command's ledger store, ORM runtime
     * and the single provider every consumer of this command reads (plan D5/B1). It is a
     * command object, never an engine field: there is no singleton provider and no public
     * setter.
     */
    protected MigrationCommandSession newCommandSession(MigrationContext context,
                                                        MigrationLedgerStore store) {
        return new MigrationCommandSession(context, store);
    }

    /**
     * The recovery gate of this command, enriched with the command session's before-image
     * provider. It keeps {@link #newRecoveryGate(MigrationLedgerStore)} as the overridable
     * seam so test gates stay in the production path.
     */
    protected MigrationRecoveryGate newRecoveryGate(MigrationLedgerStore store,
                                                    MigrationCommandSession session) {
        MigrationRecoveryGate gate = newRecoveryGate(store);
        gate.setBeforeImageProvider(session.getBeforeImageProvider());
        return gate;
    }

    /**
     * Captures the before-image of one change that is about to execute (plan D6): after its
     * {@code RUNNING} intent row and after the guard proved the effect absent, before the
     * statement. A non-captured result is recorded in the ledger; only a ledger write failure
     * escapes.
     */
    protected void captureBeforeImage(MigrationCommandSession session, MigrationLedgerStore store,
                                      NopDbMigrationChange changeRow, DbChangeModel change,
                                      String version, int changeOrder, MigrationContext context) {
        if (session == null || change == null) {
            return;
        }
        new BeforeImageCapturer(context, session, handlerRegistry)
                .captureAndStore(store, changeRow, change, version, changeOrder);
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
        // the record carries the same command-clock instant the history row stores
        // (D6/M11): the JSON encodes it as a Date instant directly in UTC
        record.setInstalledOn(new java.util.Date(CoreMetrics.currentTimeMillis()));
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
    static final class PreparedChange {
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
     * ones, so the summary always carries the typed errorCode plus the exception
     * class name.
     *
     * <p>design 04 §九 (WI22 audit): the ledger {@code errorMessage} is a persistent
     * channel — history rows are stored permanently. Raw exception text may embed SQL
     * fragments or bound values, so it is never persisted: only a typed summary
     * (errorCode + exception type) may reach the ledger, result records and logs.</p>
     */
    static String errorMessage(Throwable e) {
        return errorCode(e) + ":" + e.getClass().getSimpleName();
    }

    static String errorCode(Throwable e) {
        if (e instanceof NopException) {
            return ((NopException) e).getErrorCode();
        }
        return e.getClass().getName();
    }
}
