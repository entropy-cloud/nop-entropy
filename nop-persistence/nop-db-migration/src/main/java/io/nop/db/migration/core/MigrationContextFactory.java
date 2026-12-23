/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.ApiConfigs;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.MigrationParseMode;
import io.nop.orm.IOrmTemplate;
import jakarta.inject.Inject;

import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCATION;
import static io.nop.db.migration.DbMigrationErrors.ARG_QUERY_SPACE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DIALECT_UNAVAILABLE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING;

/**
 * Builds the {@link MigrationContext} of one querySpace from the shared
 * {@link MigrationEntryConfig}. Every entry point (startup bean, CLI, API) uses this
 * factory, so the defaults and the validation rules are written once.
 *
 * <p>The factory performs no database access: it resolves the dialect from the JDBC seam
 * (metadata only), validates the locations against the VFS and copies the options into
 * the context. Opening a connection, locking or executing SQL is the command's job.</p>
 *
 * <p>The lock provider is deliberately not written into the context: {@code --lock-provider}
 * must be applied to the global configuration before the engine is first created (D14),
 * never smuggled through the context. The wait/lease overrides are per-command timings and
 * may be passed through the context.</p>
 */
public class MigrationContextFactory {

    @Inject
    protected MigrationEntryConfig entryConfig;

    /**
     * The default {@code installedBy} value: the application name. A CLI can override it on
     * the context after creation.
     */
    protected Supplier<String> applicationName = ApiConfigs.CFG_APPLICATION_NAME::get;

    public MigrationContextFactory() {
    }

    public MigrationContextFactory(MigrationEntryConfig entryConfig) {
        this.entryConfig = entryConfig;
    }

    public MigrationEntryConfig getEntryConfig() {
        return entryConfig;
    }

    public void setEntryConfig(MigrationEntryConfig entryConfig) {
        this.entryConfig = entryConfig;
    }

    public void setApplicationName(Supplier<String> applicationName) {
        this.applicationName = applicationName;
    }

    /**
     * The querySpaces of one command in execution order: normalized, deduplicated and
     * lexicographically sorted; an empty configuration means the {@code default}
     * querySpace (D9).
     */
    public List<String> querySpaces() {
        List<String> ordered = MigrationQuerySpaceOrder.ordered(entryConfig.getQuerySpaces());
        if (ordered.isEmpty()) {
            return Collections.singletonList(MigrationQuerySpaceOrder.DEFAULT_QUERY_SPACE);
        }
        return ordered;
    }

    /**
     * The configured locations after normalization. When the migration path is enabled
     * every location must be a non-empty absolute VFS path that exists and is a
     * directory: the scanner only lists directories ({@code getChildren}), so a missing
     * path or a plain file would otherwise be silently treated as "no migrations"
     * (D9).
     */
    public List<String> validatedLocations() {
        List<String> locations = entryConfig.getLocations();
        if (!entryConfig.isEnabled()) {
            return locations;
        }
        if (locations.isEmpty()) {
            throw locationInvalid("", "at least one location is required when "
                    + MigrationEntryConfig.CONFIG_ENABLED + "=true");
        }
        for (String location : locations) {
            if (!location.startsWith("/")) {
                throw locationInvalid(location, "the location must be an absolute VFS path");
            }
            IResource resource = VirtualFileSystem.instance().getResource(location);
            if (resource == null || !resource.exists()) {
                throw locationInvalid(location, "the location does not exist");
            }
            if (!resource.isDirectory()) {
                throw locationInvalid(location, "the location is not a directory");
            }
        }
        return locations;
    }

    /**
     * Builds the context of one querySpace.
     *
     * @param querySpace   the querySpace (null/blank means {@code default})
     * @param jdbcTemplate the JDBC seam of that querySpace; it is never opened here
     */
    public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate) {
        return doCreate(querySpace, jdbcTemplate);
    }

    /**
     * Builds the context of one querySpace with the command's ORM runtime.
     *
     * @param querySpace   the querySpace (null/blank means {@code default})
     * @param jdbcTemplate the JDBC seam of that querySpace; it is never opened here
     * @param ormTemplate  the ORM runtime of the command, or {@code null} when the entry
     *                     point has none (a DATA before-image then becomes a typed
     *                     {@code NOT_CAPTURED}, never a current-database rebuild)
     */
    public MigrationContext create(String querySpace, IJdbcTemplate jdbcTemplate,
                                   IOrmTemplate ormTemplate) {
        // the two-argument method stays the overridable assembly seam; the ORM runtime is
        // attached to its result (it is a per-command object, never a factory field)
        MigrationContext context = create(querySpace, jdbcTemplate);
        context.setOrmTemplate(ormTemplate);
        return context;
    }

    private MigrationContext doCreate(String querySpace, IJdbcTemplate jdbcTemplate) {
        String effectiveQuerySpace = MigrationQuerySpaceOrder.normalize(querySpace);
        if (jdbcTemplate == null) {
            throw new NopException(ERR_DB_MIGRATION_JDBC_TEMPLATE_MISSING)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace);
        }

        IDialect dialect = jdbcTemplate.getDialectForQuerySpace(effectiveQuerySpace);
        if (dialect == null) {
            throw new NopException(ERR_DB_MIGRATION_DIALECT_UNAVAILABLE)
                    .param(ARG_QUERY_SPACE, effectiveQuerySpace);
        }

        List<String> locations = validatedLocations();
        MigrationParseMode parseMode = entryConfig.getParseMode();

        MigrationContext context = new MigrationContext();
        context.setMigrationPaths(locations);
        context.setJdbcTemplate(jdbcTemplate);
        context.setDialect(dialect);
        context.setQuerySpace(effectiveQuerySpace);
        context.setInstalledBy(applicationName.get());
        context.setFailFast(entryConfig.isFailFast());
        context.setParseMode(parseMode);
        context.setLocationModes(MigrationLocationModes.parse(entryConfig.getLocationModes(), locations));
        context.setSqlEscapeHatchPolicy(entryConfig.getSqlEscapeHatchPolicy());
        context.setAllowDestructiveRollback(entryConfig.isAllowDestructiveRollback());
        context.setOutOfOrderPolicy(entryConfig.getOutOfOrderPolicy());
        context.setBaselineVersion(entryConfig.getBaselineVersion());
        context.setCaptureBeforeImage(entryConfig.getCaptureBeforeImagePolicy());
        context.setBeforeImageLimits(new BeforeImageLimits(entryConfig.getBeforeImageMaxRows(),
                entryConfig.getBeforeImageMaxBytes(), BeforeImageLimits.clobCapacity(dialect)));

        Long waitTimeMillis = entryConfig.getLockWaitTimeoutMillis();
        if (waitTimeMillis != null) {
            context.setLockWaitTimeoutMillis(waitTimeMillis);
        }
        Long leaseTimeMillis = entryConfig.getLockLeaseTimeMillis();
        if (leaseTimeMillis != null) {
            context.setLockLeaseTimeMillis(leaseTimeMillis);
        }
        return context;
    }

    private static NopException locationInvalid(String location, String detail) {
        return new NopException(ERR_DB_MIGRATION_ENTRY_LOCATION_INVALID)
                .param(ARG_CONFIG_KEY, MigrationEntryConfig.CONFIG_LOCATIONS)
                .param(ARG_LOCATION, location)
                .param(ARG_DETAIL, detail);
    }
}
