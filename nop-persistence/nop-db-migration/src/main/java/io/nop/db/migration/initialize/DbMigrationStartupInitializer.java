/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.initialize;

import io.nop.api.core.exceptions.NopException;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.api.IMigrationEngine;
import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationContextFactory;
import io.nop.db.migration.core.MigrationEntryConfig;
import io.nop.db.migration.core.MigrationQuerySpaceOrder;
import io.nop.db.migration.core.MigrationRecord;
import io.nop.db.migration.core.MigrationResult;
import io.nop.db.migration.core.MigrationStartupStatus;
import io.nop.orm.OrmConfigs;
import io.nop.orm.IOrmTemplate;
import io.nop.orm.schema.ISchemaOwnerResolver;
import io.nop.orm.schema.SchemaOwner;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_LOST;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_TIMEOUT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH;
import static io.nop.db.migration.core.MigrationStartupStatus.FailureKind.CONFIGURATION;
import static io.nop.db.migration.core.MigrationStartupStatus.FailureKind.MIGRATION_EXECUTION;

/**
 * 启动期迁移入口（D1/D2/D14）：普通 IoC bean + {@code @PostConstruct}，不是
 * {@code ICoreInitializer}（后者在 IoC 之前运行，无法注入）。
 *
 * <p>Bean 条件只由 {@code nop.db.migration.startup.enabled} 控制（与 CLI 使用的
 * {@code nop.db.migration.enabled} 解耦），并 {@code ioc:after} ORM session factory、
 * ORM init / dbtool upgrade 两条 initializer 与 nop-orm 的 schema owner 仲裁器。</p>
 *
 * <p>前置断言（代码内，不是 bean 条件）：{@code nop.db.migration.enabled=true} 且仲裁器
 * 已解析出 owner={@code migrate}。owner 由 nop-orm 仲裁器判定，本 bean 只消费结果，
 * 不重新读取开关。任一不满足即类型化拒绝，绝不静默跳过。</p>
 *
 * <p>每个 querySpace 经共享的 {@link MigrationContextFactory} 构建 context，并调用同一个
 * {@link IMigrationEngine} 的 {@code migrate}。失败按 {@code fail-fast} 决定是否继续下一个
 * querySpace；{@code nop.db.migration.startup-fail-policy} 决定最终是否让启动失败。
 * {@code warn} 只覆盖迁移执行失败：配置、预检与锁错误永远让启动失败。两种策略都写
 * {@link MigrationStartupStatus}。</p>
 */
public class DbMigrationStartupInitializer {
    private static final Logger LOG = LoggerFactory.getLogger(DbMigrationStartupInitializer.class);

    private static final String DEFAULT_QUERY_SPACE = MigrationQuerySpaceOrder.DEFAULT_QUERY_SPACE;

    /**
     * Failures of the entry itself (configuration, precheck, lock). They are never
     * downgraded by the {@code warn} policy; only a migration execution failure is.
     */
    private static final Set<String> CONFIGURATION_ERROR_CODES = Set.of(
            ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(),
            ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID.getErrorCode(),
            ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING.getErrorCode(),
            ERR_DB_MIGRATION_DIALECT_UNAVAILABLE.getErrorCode(),
            ERR_DB_MIGRATION_DIALECT_MISMATCH.getErrorCode(),
            ERR_DB_MIGRATION_QUERY_SPACE_MISMATCH.getErrorCode(),
            ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(),
            ERR_DB_MIGRATION_LOCK_TIMEOUT.getErrorCode(),
            ERR_DB_MIGRATION_LOCK_LOST.getErrorCode());

    /** The programming API facade: the concrete engine is never the declared dependency. */
    @Inject
    protected IMigrationEngine migrationEngine;

    /**
     * The nop-orm arbiter's read-only resolution. It is consumed as is: the owner is
     * never re-decided here.
     */
    @Inject
    protected ISchemaOwnerResolver schemaOwnerResolver;

    @Inject
    protected MigrationEntryConfig entryConfig;

    @Inject
    protected MigrationContextFactory contextFactory;

    @Inject
    protected MigrationStartupStatus startupStatus;

    @Inject
    protected IJdbcTemplate jdbcTemplate;

    /**
     * The ORM runtime of the application, when the container provides one. It is passed
     * through the shared context factory; its absence is not an error (a DATA before-image
     * becomes a typed {@code NOT_CAPTURED}), and the entry never builds one itself.
     */
    @Inject
    @Nullable
    protected IOrmTemplate ormTemplate;

    /**
     * The startup entry itself (bean lifecycle, {@code ioc:force-init}).
     */
    @PostConstruct
    public void startup() {
        startupStatus.begin();
        try {
            requireMigrationPathEnabled();
            requireMigrateOwner();
            runQuerySpaces();
        } catch (RuntimeException e) {
            // the run is sealed even when the policy aborts the startup
            if (!startupStatus.hasFailure()) {
                // e.g. an invalid policy value: the typed error is kept and the run is
                // never reported as a success
                startupStatus.recordFailure(DEFAULT_QUERY_SPACE, e);
            }
            finishRun();
            throw e;
        }
        finishRun();
    }

    private void requireMigrationPathEnabled() {
        if (entryConfig.isEnabled()) {
            return;
        }
        handleConfigurationFailure(new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                .param(ARG_CONFIG_KEY, MigrationEntryConfig.CONFIG_ENABLED)
                .param(ARG_CONFIG_VALUE, "false")
                .param(ARG_DETAIL, "the startup migration bean requires "
                        + MigrationEntryConfig.CONFIG_ENABLED + "=true; it never enables the "
                        + "migration path implicitly"));
    }

    private void requireMigrateOwner() {
        SchemaOwner owner = schemaOwnerResolver == null ? null : schemaOwnerResolver.getSchemaOwner();
        if (owner == SchemaOwner.MIGRATE) {
            return;
        }
        handleConfigurationFailure(new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                .param(ARG_CONFIG_KEY, OrmConfigs.CFG_ORM_SCHEMA_OWNER.getName())
                .param(ARG_CONFIG_VALUE, owner == null ? "unset" : owner.getConfigValue())
                .param(ARG_DETAIL, "the startup migration bean requires the schema owner 'migrate' "
                        + "resolved by the nop-orm arbiter; it never re-decides the owner"));
    }

    private void handleConfigurationFailure(NopException error) {
        startupStatus.handleFailure(entryConfig.getStartupFailPolicy(), CONFIGURATION,
                DEFAULT_QUERY_SPACE, error);
    }

    /**
     * Runs the querySpaces in order. {@code fail-fast} decides whether a failure stops the
     * remaining querySpaces; the policy is applied afterwards to the collected failures
     * (D2): {@code warn} records and logs every one of them, {@code fail} rethrows the
     * first original error. A configuration or precheck failure is never collected: it is
     * handled immediately (and always aborts).
     */
    private void runQuerySpaces() {
        List<String> querySpaces = contextFactory.querySpaces();
        boolean failFast = entryConfig.isFailFast();
        Map<String, RuntimeException> failures = new LinkedHashMap<>();
        for (String querySpace : querySpaces) {
            try {
                runOne(querySpace);
                startupStatus.recordSuccess(querySpace);
            } catch (RuntimeException e) {
                if (failureKind(e) == CONFIGURATION) {
                    startupStatus.handleFailure(entryConfig.getStartupFailPolicy(), CONFIGURATION,
                            querySpace, e);
                }
                failures.put(querySpace, e);
                if (failFast) {
                    break;
                }
            }
        }
        for (Map.Entry<String, RuntimeException> failure : failures.entrySet()) {
            startupStatus.handleFailure(entryConfig.getStartupFailPolicy(),
                    MIGRATION_EXECUTION, failure.getKey(), failure.getValue());
        }
    }

    /**
     * Runs exactly one {@code migrate} of one querySpace through the shared context
     * factory and the engine facade.
     */
    private void runOne(String querySpace) {
        MigrationContext context = contextFactory.create(querySpace, jdbcTemplate, ormTemplate);
        MigrationResult result = migrationEngine.migrate(context);
        if (result == null || !result.isSuccess()) {
            throw executionFailure(result);
        }
    }

    private static NopException executionFailure(MigrationResult result) {
        String version = "";
        String message = null;
        if (result != null) {
            message = result.getErrorMessage();
            for (MigrationRecord record : result.getRecords()) {
                if (!record.isSuccess()) {
                    version = record.getVersion() == null ? "" : record.getVersion();
                    if (message == null) {
                        message = record.getErrorMessage();
                    }
                    break;
                }
            }
        }
        NopException error = new NopException(ERR_DB_MIGRATION_EXECUTION_FAILED)
                .param(ARG_VERSION, version);
        if (message != null) {
            error.param(ARG_DETAIL, message);
        }
        return error;
    }

    /**
     * Classifies a failure: the entry's own configuration / precheck / lock errors are
     * never downgraded by the {@code warn} policy.
     */
    static MigrationStartupStatus.FailureKind failureKind(Throwable error) {
        String errorCode = errorCodeOf(error);
        if (errorCode != null && CONFIGURATION_ERROR_CODES.contains(errorCode)) {
            return CONFIGURATION;
        }
        return MIGRATION_EXECUTION;
    }

    static String errorCodeOf(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NopException) {
                return ((NopException) current).getErrorCode();
            }
            current = current.getCause();
        }
        return null;
    }

    private void finishRun() {
        if (!startupStatus.isCompleted()) {
            startupStatus.finish();
            LOG.info("nop.db.migration.startup-finished: outcome={}, errorCode={}, querySpace={}",
                    startupStatus.getOutcome(), startupStatus.getErrorCode(), startupStatus.getQuerySpace());
        }
    }
}
