/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.cli.commands;

import io.nop.db.migration.core.MigrationContext;
import io.nop.db.migration.core.MigrationEntryConfig;
import picocli.CommandLine;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared option surface of the {@code db-migration} subcommands (plan D4).
 *
 * <p>The options only expose parameters the migration engine already has: the mixin
 * copies them onto the shared {@link MigrationEntryConfig} before the Phase 2 context
 * factory builds the context, so the CLI does not grow a second configuration parser.
 * {@code --lock-provider} is the exception: it is a global configuration value applied
 * before the engine is resolved (D14), never a context field.</p>
 *
 * <p>The command tree is {@code db-migration {migrate|validate|info|baseline|rollback|repair|
 * upgrade-ledger}}. The other subcommands of design 04 §8.2 ({@code plan}, {@code generate})
 * are owned by later work items and are deliberately not registered: an unknown subcommand is
 * a picocli usage error (exit code 2), never a successful no-op. The {@code fake} variants are
 * options of {@code migrate} / {@code rollback}.</p>
 */
public class DbMigrationOptions {

    /** The global configuration key of the lock carrier, also exposed as a CLI option. */
    public static final String OPTION_LOCK_PROVIDER = "--lock-provider";

    @CommandLine.Option(names = "--query-space", paramLabel = "QS",
            description = "querySpace to run against (repeatable; normalized, deduplicated and ordered)")
    protected List<String> querySpaces;

    @CommandLine.Option(names = "--locations", paramLabel = "PATH",
            description = "Migration location (repeatable; overrides the configured locations)")
    protected List<String> locations;

    @CommandLine.Option(names = "--location-mode", paramLabel = "PATH=MODE",
            description = "Per-location parse mode, strict or legacy (repeatable)")
    protected List<String> locationModes;

    @CommandLine.Option(names = "--context", paramLabel = "CTX",
            description = "Active migration contexts (comma separated)")
    protected String context;

    @CommandLine.Option(names = "--label", paramLabel = "LABEL",
            description = "Active migration label (repeatable)")
    protected List<String> labels;

    @CommandLine.Option(names = "--parse-mode", paramLabel = "MODE",
            description = "Default parse mode of unlisted locations: strict or legacy")
    protected String parseMode;

    @CommandLine.Option(names = "--fail-fast", arity = "0..1", fallbackValue = "true",
            paramLabel = "true|false", description = "Stop after the first failed querySpace")
    protected Boolean failFast;

    @CommandLine.Option(names = "--sql-escape-hatch", paramLabel = "POLICY",
            description = "Policy of raw sql changes: forbid or allow")
    protected String sqlEscapeHatch;

    @CommandLine.Option(names = "--allow-destructive-rollback", arity = "0..1", fallbackValue = "true",
            paramLabel = "true|false", description = "Allow a rollback that loses data")
    protected Boolean allowDestructiveRollback;

    @CommandLine.Option(names = "--capture-before-image", paramLabel = "POLICY",
            description = "Before-image capture policy: never, destructive (default) or always")
    protected String captureBeforeImage;

    @CommandLine.Option(names = OPTION_LOCK_PROVIDER, paramLabel = "PROVIDER",
            description = "Lock carrier: auto, resource-lock or guard-table "
                    + "(applied to the global configuration before the engine is resolved)")
    protected String lockProvider;

    @CommandLine.Option(names = "--lock-wait-timeout", paramLabel = "DURATION",
            description = "Maximum wait for the migration lock (for example 30s)")
    protected String lockWaitTimeout;

    @CommandLine.Option(names = "--lock-lease-time", paramLabel = "DURATION",
            description = "Lease of the migration lock (for example 60s)")
    protected String lockLeaseTime;

    @CommandLine.Option(names = "--installed-by", paramLabel = "NAME",
            description = "Value recorded as installedBy (default: nop.application.name)")
    protected String installedBy;

    public List<String> getQuerySpaces() {
        return querySpaces;
    }

    public List<String> getLocations() {
        return locations;
    }

    public List<String> getLocationModes() {
        return locationModes;
    }

    public String getContext() {
        return context;
    }

    public List<String> getLabels() {
        return labels;
    }

    public String getParseMode() {
        return parseMode;
    }

    public Boolean getFailFast() {
        return failFast;
    }

    public String getSqlEscapeHatch() {
        return sqlEscapeHatch;
    }

    public Boolean getAllowDestructiveRollback() {
        return allowDestructiveRollback;
    }

    public String getCaptureBeforeImage() {
        return captureBeforeImage;
    }

    public String getLockProvider() {
        return lockProvider;
    }

    public String getLockWaitTimeout() {
        return lockWaitTimeout;
    }

    public String getLockLeaseTime() {
        return lockLeaseTime;
    }

    public String getInstalledBy() {
        return installedBy;
    }

    /**
     * Copies the parsed options onto the shared entry configuration. Only options that
     * were actually given are applied: an absent option keeps the configured value, so
     * the CLI never invents a second default.
     */
    public void applyTo(MigrationEntryConfig config) {
        if (querySpaces != null) {
            config.setQuerySpaces(querySpaces);
        }
        if (locations != null) {
            config.setLocations(locations);
        }
        if (locationModes != null) {
            config.setLocationModes(locationModes);
        }
        if (parseMode != null) {
            config.setParseMode(parseMode);
        }
        if (failFast != null) {
            config.setFailFast(failFast);
        }
        if (sqlEscapeHatch != null) {
            config.setSqlEscapeHatch(sqlEscapeHatch);
        }
        if (allowDestructiveRollback != null) {
            config.setAllowDestructiveRollback(allowDestructiveRollback);
        }
        if (captureBeforeImage != null) {
            config.setCaptureBeforeImage(captureBeforeImage);
        }
        if (lockWaitTimeout != null) {
            config.setLockWaitTimeout(lockWaitTimeout);
        }
        if (lockLeaseTime != null) {
            config.setLockLeaseTime(lockLeaseTime);
        }
    }

    /**
     * Copies the context-only options (they are not global configuration keys) onto the
     * context built by the shared factory.
     */
    public void applyTo(MigrationContext context) {
        if (installedBy != null) {
            context.setInstalledBy(installedBy);
        }
        if (this.context != null) {
            context.setContext(this.context);
        }
        if (labels != null) {
            context.setLabels(new ArrayList<>(labels));
        }
    }
}
