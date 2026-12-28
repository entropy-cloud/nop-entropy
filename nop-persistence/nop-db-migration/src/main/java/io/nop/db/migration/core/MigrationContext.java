/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.commons.concurrent.lock.IResourceLockManager;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.orm.IOrmTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MigrationContext {
    
    private List<String> migrationPaths = new ArrayList<>();
    private List<DbMigrationModel> migrations;
    private String installedBy;
    private String context;
    private List<String> labels = new ArrayList<>();
    private IJdbcTemplate jdbcTemplate;
    private IDialect dialect;
    private String querySpace = "default";
    private boolean validateChecksum = true;
    private boolean failFast = true;
    private MigrationParseMode parseMode = MigrationParseMode.STRICT;
    private Map<String, MigrationParseMode> locationModes = Collections.emptyMap();
    private SqlEscapeHatchPolicy sqlEscapeHatchPolicy = SqlEscapeHatchPolicy.FORBID;
    private IResourceLockManager lockManager;
    private MigrationLockProvider lockProvider;
    private Long lockWaitTimeoutMillis;
    private Long lockLeaseTimeMillis;
    private boolean allowDestructiveRollback;
    private MigrationOutOfOrderPolicy outOfOrderPolicy = MigrationOutOfOrderPolicy.DEFAULT;
    private String baselineVersion;
    private boolean allowExisting;
    private boolean fake;
    private String fakeVersion;
    private boolean fakeConfirmed;
    private boolean dryRun;
    private IOrmTemplate ormTemplate;
    private BeforeImageCapturePolicy captureBeforeImage = BeforeImageCapturePolicy.DESTRUCTIVE;
    private boolean sqlPreview;
    private MigrationChangeMetrics changeMetrics;
    private MigrationFileFingerprint verifiedSourceFingerprint;
    private String verifiedSourceResourcePath;
    private BeforeImageLimits beforeImageLimits = new BeforeImageLimits(
            BeforeImageLimits.DEFAULT_MAX_ROWS, BeforeImageLimits.DEFAULT_MAX_BYTES,
            BeforeImageLimits.DEFAULT_MAX_BYTES);
    
    public List<String> getMigrationPaths() {
        return migrationPaths;
    }
    
    public void setMigrationPaths(List<String> migrationPaths) {
        this.migrationPaths = migrationPaths;
    }
    
    public List<DbMigrationModel> getMigrations() {
        return migrations;
    }
    
    public void setMigrations(List<DbMigrationModel> migrations) {
        this.migrations = migrations;
    }
    
    public String getInstalledBy() {
        return installedBy;
    }
    
    public void setInstalledBy(String installedBy) {
        this.installedBy = installedBy;
    }
    
    public String getContext() {
        return context;
    }
    
    public void setContext(String context) {
        this.context = context;
    }
    
    public List<String> getLabels() {
        return labels;
    }
    
    public void setLabels(List<String> labels) {
        this.labels = labels;
    }
    
    public IJdbcTemplate getJdbcTemplate() {
        return jdbcTemplate;
    }
    
    public void setJdbcTemplate(IJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }
    
    public IDialect getDialect() {
        return dialect;
    }
    
    public void setDialect(IDialect dialect) {
        this.dialect = dialect;
    }
    
    public String getQuerySpace() {
        return querySpace;
    }
    
    public void setQuerySpace(String querySpace) {
        this.querySpace = querySpace;
    }
    
    public boolean isValidateChecksum() {
        return validateChecksum;
    }
    
    public void setValidateChecksum(boolean validateChecksum) {
        this.validateChecksum = validateChecksum;
    }
    
    public boolean isFailFast() {
        return failFast;
    }
    
    public void setFailFast(boolean failFast) {
        this.failFast = failFast;
    }

    public MigrationParseMode getParseMode() {
        return parseMode;
    }

    public void setParseMode(MigrationParseMode parseMode) {
        this.parseMode = parseMode == null ? MigrationParseMode.STRICT : parseMode;
    }

    /**
     * Per-location parse mode overrides (D13). A location that is not listed uses
     * {@link #getParseMode()}.
     */
    public Map<String, MigrationParseMode> getLocationModes() {
        return locationModes;
    }

    public void setLocationModes(Map<String, MigrationParseMode> locationModes) {
        if (locationModes == null || locationModes.isEmpty()) {
            this.locationModes = Collections.emptyMap();
        } else {
            this.locationModes = Collections.unmodifiableMap(new LinkedHashMap<>(locationModes));
        }
    }

    /**
     * The parse mode of one location: its explicit override, otherwise the global
     * {@link #getParseMode()} (never null).
     */
    public MigrationParseMode getParseModeForLocation(String location) {
        MigrationParseMode mode = locationModes.get(location);
        return mode == null ? parseMode : mode;
    }

    /**
     * Policy of the {@code sql} escape hatch and of legacy SQL {@code <where>}
     * predicates. The default is {@link SqlEscapeHatchPolicy#FORBID}; an
     * explicit ALLOW is required to render such statements.
     */
    public SqlEscapeHatchPolicy getSqlEscapeHatchPolicy() {
        return sqlEscapeHatchPolicy;
    }

    public void setSqlEscapeHatchPolicy(SqlEscapeHatchPolicy sqlEscapeHatchPolicy) {
        this.sqlEscapeHatchPolicy = sqlEscapeHatchPolicy == null
                ? SqlEscapeHatchPolicy.FORBID : sqlEscapeHatchPolicy;
    }

    /**
     * Optional platform lock manager for the command-level migration lock. When absent,
     * the engine uses its injected lock manager (if any).
     */
    public IResourceLockManager getLockManager() {
        return lockManager;
    }

    public void setLockManager(IResourceLockManager lockManager) {
        this.lockManager = lockManager;
    }

    /**
     * The carrier resolved by the engine. It is written by the engine once the carrier is
     * resolved and is read-only for downstream components: a command never re-resolves or
     * switches the carrier (D17).
     */
    public MigrationLockProvider getLockProvider() {
        return lockProvider;
    }

    public void setLockProvider(MigrationLockProvider lockProvider) {
        this.lockProvider = lockProvider;
    }

    /**
     * Per-command override of the lock wait time (milliseconds); {@code null} keeps the
     * engine configuration. It only bounds the lock acquisition, never the command duration.
     */
    public Long getLockWaitTimeoutMillis() {
        return lockWaitTimeoutMillis;
    }

    public void setLockWaitTimeoutMillis(Long lockWaitTimeoutMillis) {
        this.lockWaitTimeoutMillis = lockWaitTimeoutMillis;
    }

    /**
     * Per-command override of the lock lease time (milliseconds); {@code null} keeps the
     * engine configuration.
     */
    public Long getLockLeaseTimeMillis() {
        return lockLeaseTimeMillis;
    }

    public void setLockLeaseTimeMillis(Long lockLeaseTimeMillis) {
        this.lockLeaseTimeMillis = lockLeaseTimeMillis;
    }

    /**
     * Whether a destructive inverse operation (a {@code LOSSY} inverse or an explicit
     * {@code <rollback>} of an {@code IMPOSSIBLE} change) may run. The default is
     * {@code false}: a compensation or rollback that would lose data needs an explicit
     * permission, never a default.
     */
    public boolean isAllowDestructiveRollback() {
        return allowDestructiveRollback;
    }

    public void setAllowDestructiveRollback(boolean allowDestructiveRollback) {
        this.allowDestructiveRollback = allowDestructiveRollback;
    }

    /**
     * How a migration whose version is lower than the highest applied version is treated
     * (design 04 §7.4, plan D7). The default is {@code fail}; the value is never null.
     */
    public MigrationOutOfOrderPolicy getOutOfOrderPolicy() {
        return outOfOrderPolicy;
    }

    public void setOutOfOrderPolicy(MigrationOutOfOrderPolicy outOfOrderPolicy) {
        this.outOfOrderPolicy = outOfOrderPolicy == null
                ? MigrationOutOfOrderPolicy.DEFAULT : outOfOrderPolicy;
    }

    /**
     * The configured baseline lower bound ({@code nop.db.migration.baseline-version}), or
     * {@code null}. It is an in-memory bound only: migrations at or below it are taken over
     * (never executed and never seeded) but no ledger row is written for it (plan D5). The
     * effective baseline also includes the explicit {@code baseline=true} history rows.
     */
    public String getBaselineVersion() {
        return baselineVersion;
    }

    public void setBaselineVersion(String baselineVersion) {
        this.baselineVersion = baselineVersion;
    }

    /**
     * Whether {@code migrate} may proceed on a database whose schema is already non-empty
     * while the ledger does not exist (plan D6). The default is {@code false}: the takeover
     * requires an explicit {@code --allow-existing} or a {@code baseline} row. The flag
     * never writes a baseline row itself.
     */
    public boolean isAllowExisting() {
        return allowExisting;
    }

    public void setAllowExisting(boolean allowExisting) {
        this.allowExisting = allowExisting;
    }

    /**
     * Whether the command runs in fake mode (design 04 §7.6, plan D9): {@code migrate}
     * writes one {@code SUCCEEDED+fake} ledger row without executing SQL and without a
     * change row; {@code rollback} cancels such a marker (or a non-baseline
     * {@code MARKED_RAN} row) without executing an inverse operation. Every other entry
     * ignores the flag.
     */
    public boolean isFake() {
        return fake;
    }

    public void setFake(boolean fake) {
        this.fake = fake;
    }

    /**
     * The explicit version addressed by {@code migrate --fake}. Fake mode never uses a
     * target selector: without a version the command is a usage error (plan D9/F10).
     */
    public String getFakeVersion() {
        return fakeVersion;
    }

    public void setFakeVersion(String fakeVersion) {
        this.fakeVersion = fakeVersion;
    }

    /**
     * Explicit confirmation for {@code rollback --fake}: cancelling any
     * {@code SUCCEEDED+fake} row requires it, while cancelling a non-baseline
     * {@code MARKED_RAN} row does not (plan D9/F11).
     */
    public boolean isFakeConfirmed() {
        return fakeConfirmed;
    }

    public void setFakeConfirmed(boolean fakeConfirmed) {
        this.fakeConfirmed = fakeConfirmed;
    }

    /**
     * Whether {@code migrate} runs as the lock-precise dry-run preview (plan D4): the
     * whole-command lock is taken, the newest ledger is read and the same
     * preparation / precondition / guard judgements run, but nothing is rendered into
     * execution and no ledger or business write happens. It is mutually exclusive with
     * {@link #isFake()}; the engine rejects the combination typed (m6).
     */
    public boolean isDryRun() {
        return dryRun;
    }

    public void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }

    /**
     * The ORM runtime of this command, or {@code null} when the entry point has none. It is
     * the only source of data-row before-images: without it a DATA capture is a typed
     * {@code NOT_CAPTURED}, never a query against the current database.
     */
    public IOrmTemplate getOrmTemplate() {
        return ormTemplate;
    }

    public void setOrmTemplate(IOrmTemplate ormTemplate) {
        this.ormTemplate = ormTemplate;
    }

    /** When a change's before-image is captured at apply time (plan D7). */
    public BeforeImageCapturePolicy getCaptureBeforeImage() {
        return captureBeforeImage;
    }

    /**
     * Whether the command must render the ordered statements in addition to the
     * classification ({@code plan --sql}, and {@code migrate --dry-run --sql}). Rendering is
     * on demand: without this flag no statement is produced by the plan.
     */
    public boolean isSqlPreview() {
        return sqlPreview;
    }

    public void setSqlPreview(boolean sqlPreview) {
        this.sqlPreview = sqlPreview;
    }

    public void setCaptureBeforeImage(BeforeImageCapturePolicy captureBeforeImage) {
        this.captureBeforeImage = captureBeforeImage == null
                ? BeforeImageCapturePolicy.DESTRUCTIVE : captureBeforeImage;
    }

    /** Row/byte bounds of one before-image capture (plan D6). */
    public BeforeImageLimits getBeforeImageLimits() {
        return beforeImageLimits;
    }

    public void setBeforeImageLimits(BeforeImageLimits beforeImageLimits) {
        this.beforeImageLimits = beforeImageLimits == null
                ? new BeforeImageLimits(BeforeImageLimits.DEFAULT_MAX_ROWS,
                BeforeImageLimits.DEFAULT_MAX_BYTES, BeforeImageLimits.DEFAULT_MAX_BYTES)
                : beforeImageLimits;
    }

    /**
     * A shallow copy of this context with another {@link IJdbcTemplate}.
     *
     * <p>Transitional rendering uses it to capture the SQL a legacy executor
     * would have executed: everything else (dialect, querySpace, command
     * filters) stays the command's live value.</p>
     */
    public MigrationContext withJdbcTemplate(IJdbcTemplate jdbcTemplate) {
        MigrationContext copy = new MigrationContext();
        copy.migrationPaths = this.migrationPaths;
        copy.migrations = this.migrations;
        copy.installedBy = this.installedBy;
        copy.context = this.context;
        copy.labels = this.labels;
        copy.jdbcTemplate = jdbcTemplate;
        copy.dialect = this.dialect;
        copy.querySpace = this.querySpace;
        copy.validateChecksum = this.validateChecksum;
        copy.failFast = this.failFast;
        copy.parseMode = this.parseMode;
        copy.locationModes = this.locationModes;
        copy.sqlEscapeHatchPolicy = this.sqlEscapeHatchPolicy;
        copy.lockManager = this.lockManager;
        copy.lockProvider = this.lockProvider;
        copy.lockWaitTimeoutMillis = this.lockWaitTimeoutMillis;
        copy.lockLeaseTimeMillis = this.lockLeaseTimeMillis;
        copy.allowDestructiveRollback = this.allowDestructiveRollback;
        copy.outOfOrderPolicy = this.outOfOrderPolicy;
        copy.baselineVersion = this.baselineVersion;
        copy.allowExisting = this.allowExisting;
        copy.fake = this.fake;
        copy.fakeVersion = this.fakeVersion;
        copy.fakeConfirmed = this.fakeConfirmed;
        copy.dryRun = this.dryRun;
        copy.ormTemplate = this.ormTemplate;
        copy.captureBeforeImage = this.captureBeforeImage;
        copy.beforeImageLimits = this.beforeImageLimits;
        copy.sqlPreview = this.sqlPreview;
        return copy;
    }
    
    public boolean hasLabel(String label) {
        return labels != null && labels.contains(label);
    }
    
    /** Terminal numeric metrics of the currently executing change; cleared around execution. */
    public MigrationChangeMetrics getChangeMetrics() {
        return changeMetrics;
    }

    public void setChangeMetrics(MigrationChangeMetrics changeMetrics) {
        this.changeMetrics = changeMetrics;
    }

    /**
     * v3 F17: the fingerprint computed from the exact byte stream consumed by the
     * successful execution pass. Evidence capture must persist this value and never
     * re-read the source file after execution.
     */
    public MigrationFileFingerprint getVerifiedSourceFingerprint() {
        return verifiedSourceFingerprint;
    }

    public void setVerifiedSourceFingerprint(MigrationFileFingerprint verifiedSourceFingerprint) {
        this.verifiedSourceFingerprint = verifiedSourceFingerprint;
    }

    public String getVerifiedSourceResourcePath() {
        return verifiedSourceResourcePath;
    }

    public void setVerifiedSourceResourcePath(String verifiedSourceResourcePath) {
        this.verifiedSourceResourcePath = verifiedSourceResourcePath;
    }

    public boolean matchesContext(String targetContext) {
        if (targetContext == null || targetContext.trim().isEmpty()) {
            return true;
        }
        Set<String> active = getContextSet();
        if (active.isEmpty()) {
            return true;
        }
        return ContextExpression.parse(targetContext).matches(active);
    }

    /**
     * Active contexts, comma separated in the {@code context} value. Kept as a derived
     * view so the existing single-string API stays compatible.
     */
    public Set<String> getContextSet() {
        Set<String> set = new LinkedHashSet<>();
        if (context != null) {
            for (String part : context.split(",")) {
                String value = part.trim();
                if (!value.isEmpty()) {
                    set.add(value);
                }
            }
        }
        return set;
    }
}
