/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.orm.OrmConfigs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;

/**
 * The WI9 entry configuration carrier: one class binds every key of the configuration
 * contract that the migration entry points (startup bean, CLI, programmatic API) share.
 *
 * <p>Injection follows the NopIoC rule that injected fields must not be {@code private};
 * the fields are {@code protected} and the value getters do the semantic parsing. The
 * fields are raw values on purpose: a boolean key is judged from the final configuration
 * string exactly like {@code if-property} does, so {@code TRUE} / {@code 1} / {@code y}
 * never enable a switch (a YAML boolean literal already arrives as {@code true} from the
 * configuration source).</p>
 *
 * <p>{@link #isEnabled()} and {@link #isStartupEnabled()} are path switches consumed by
 * {@code if-property}; they keep the exact-string rule without an error for other
 * spellings. The command options ({@code fail-fast}, {@code allow-destructive-rollback})
 * are strict: an unrecognized boolean spelling is a typed failure instead of silently
 * falling back to the default.</p>
 *
 * <p>{@code enabled} reuses {@link OrmConfigs#CFG_DB_MIGRATION_ENABLED}: the semantic owner
 * of the key is this module, but nop-orm's schema owner arbiter also reads it, so the
 * constant is declared exactly once in nop-orm (M10).</p>
 */
public class MigrationEntryConfig {

    public static final String CONFIG_ENABLED = OrmConfigs.CFG_DB_MIGRATION_ENABLED.getName();
    public static final String CONFIG_STARTUP_ENABLED = "nop.db.migration.startup.enabled";
    public static final String CONFIG_LOCATIONS = "nop.db.migration.locations";
    public static final String CONFIG_QUERY_SPACES = "nop.db.migration.query-spaces";
    public static final String CONFIG_FAIL_FAST = "nop.db.migration.fail-fast";
    public static final String CONFIG_STARTUP_FAIL_POLICY = "nop.db.migration.startup-fail-policy";
    public static final String CONFIG_ALLOW_DESTRUCTIVE_ROLLBACK = "nop.db.migration.allow-destructive-rollback";
    public static final String CONFIG_SQL_ESCAPE_HATCH = "nop.db.migration.sql-escape-hatch";
    public static final String CONFIG_PARSE_MODE = "nop.db.migration.parse-mode";
    public static final String CONFIG_LOCATION_MODES = "nop.db.migration.location-modes";
    public static final String CONFIG_CAPTURE_BEFORE_IMAGE = "nop.db.migration.capture-before-image";
    public static final String CONFIG_BEFORE_IMAGE_MAX_ROWS = "nop.db.migration.before-image.max-rows";
    public static final String CONFIG_BEFORE_IMAGE_MAX_BYTES = "nop.db.migration.before-image.max-bytes";
    public static final String CONFIG_OUT_OF_ORDER = "nop.db.migration.out-of-order";
    public static final String CONFIG_BASELINE_VERSION = "nop.db.migration.baseline-version";

    public static final String DEFAULT_STARTUP_FAIL_POLICY = "fail";

    @InjectValue("@cfg:nop.db.migration.enabled|false")
    protected Object enabled = Boolean.FALSE;

    @InjectValue("@cfg:" + CONFIG_STARTUP_ENABLED + "|false")
    protected Object startupEnabled = Boolean.FALSE;

    @InjectValue("@cfg:" + CONFIG_LOCATIONS + "|")
    protected List<String> locations = Collections.emptyList();

    @InjectValue("@cfg:" + CONFIG_QUERY_SPACES + "|")
    protected List<String> querySpaces = Collections.emptyList();

    @InjectValue("@cfg:" + CONFIG_FAIL_FAST + "|true")
    protected Object failFast = Boolean.TRUE;

    @InjectValue("@cfg:" + CONFIG_STARTUP_FAIL_POLICY + "|" + DEFAULT_STARTUP_FAIL_POLICY)
    protected String startupFailPolicy = DEFAULT_STARTUP_FAIL_POLICY;

    @InjectValue("@cfg:" + CONFIG_ALLOW_DESTRUCTIVE_ROLLBACK + "|false")
    protected Object allowDestructiveRollback = Boolean.FALSE;

    @InjectValue("@cfg:" + CONFIG_SQL_ESCAPE_HATCH + "|forbid")
    protected String sqlEscapeHatch = "forbid";

    @InjectValue("@cfg:" + CONFIG_PARSE_MODE + "|strict")
    protected String parseMode = "strict";

    @InjectValue("@cfg:" + CONFIG_LOCATION_MODES + "|")
    protected List<String> locationModes = Collections.emptyList();

    @InjectValue("@cfg:" + CONFIG_CAPTURE_BEFORE_IMAGE + "|destructive")
    protected String captureBeforeImage = "destructive";

    @InjectValue("@cfg:" + CONFIG_BEFORE_IMAGE_MAX_ROWS + "|" + BeforeImageLimits.DEFAULT_MAX_ROWS)
    protected String beforeImageMaxRows = String.valueOf(BeforeImageLimits.DEFAULT_MAX_ROWS);

    @InjectValue("@cfg:" + CONFIG_BEFORE_IMAGE_MAX_BYTES + "|" + BeforeImageLimits.DEFAULT_MAX_BYTES)
    protected String beforeImageMaxBytes = String.valueOf(BeforeImageLimits.DEFAULT_MAX_BYTES);

    @InjectValue("@cfg:" + CONFIG_OUT_OF_ORDER + "|fail")
    protected String outOfOrder = "fail";

    @InjectValue("@cfg:" + CONFIG_BASELINE_VERSION + "|")
    protected String baselineVersion = "";

    @InjectValue("@cfg:" + MigrationLockConfig.CONFIG_LOCK_PROVIDER + "|auto")
    protected String lockProvider = MigrationLockProvider.AUTO.configName();

    @InjectValue("@cfg:" + MigrationLockConfig.CONFIG_LOCK_WAIT_TIMEOUT + "|")
    protected String lockWaitTimeout = "";

    @InjectValue("@cfg:" + MigrationLockConfig.CONFIG_LOCK_LEASE_TIME + "|")
    protected String lockLeaseTime = "";

    /**
     * The migration path switch. Exact {@code if-property} semantics: only the string
     * {@code "true"} enables it.
     */
    public boolean isEnabled() {
        return isExactTrue(enabled);
    }

    /**
     * The startup-bean switch, independent of {@link #isEnabled()} (D1/D14). Exact
     * {@code if-property} semantics.
     */
    public boolean isStartupEnabled() {
        return isExactTrue(startupEnabled);
    }

    /**
     * The configured locations, trimmed, without blanks and duplicates, in declaration
     * order.
     */
    public List<String> getLocations() {
        return normalizeList(locations);
    }

    /**
     * The configured querySpaces, trimmed but otherwise raw (a blank entry stays blank).
     * {@link MigrationQuerySpaceOrder#ordered} owns the normalization (blank means
     * {@code default}), deduplication and execution order.
     */
    public List<String> getQuerySpaces() {
        if (querySpaces == null || querySpaces.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> entries = new ArrayList<>(querySpaces.size());
        for (String querySpace : querySpaces) {
            entries.add(querySpace == null ? "" : querySpace.trim());
        }
        return Collections.unmodifiableList(entries);
    }

    /**
     * Whether a failure of one migration stops the remaining migrations and querySpaces.
     */
    public boolean isFailFast() {
        return parseBoolean(CONFIG_FAIL_FAST, failFast, true);
    }

    public MigrationStartupFailPolicy getStartupFailPolicy() {
        return parseEnum(MigrationStartupFailPolicy.class, CONFIG_STARTUP_FAIL_POLICY,
                startupFailPolicy, MigrationStartupFailPolicy.FAIL);
    }

    public boolean isAllowDestructiveRollback() {
        return parseBoolean(CONFIG_ALLOW_DESTRUCTIVE_ROLLBACK, allowDestructiveRollback, false);
    }

    public SqlEscapeHatchPolicy getSqlEscapeHatchPolicy() {
        return parseEnum(SqlEscapeHatchPolicy.class, CONFIG_SQL_ESCAPE_HATCH,
                sqlEscapeHatch, SqlEscapeHatchPolicy.FORBID);
    }

    public MigrationParseMode getParseMode() {
        return parseEnum(MigrationParseMode.class, CONFIG_PARSE_MODE,
                parseMode, MigrationParseMode.STRICT);
    }

    /**
     * The {@code capture-before-image} policy: {@code never} / {@code destructive}
     * (default) / {@code always}. An unknown value is a typed configuration error, never
     * a fallback to the default.
     */
    public BeforeImageCapturePolicy getCaptureBeforeImagePolicy() {
        return BeforeImageCapturePolicy.parse(captureBeforeImage, CONFIG_CAPTURE_BEFORE_IMAGE);
    }

    /** Row bound of one before-image capture (default 10000). */
    public int getBeforeImageMaxRows() {
        return parsePositiveInt(CONFIG_BEFORE_IMAGE_MAX_ROWS, beforeImageMaxRows,
                BeforeImageLimits.DEFAULT_MAX_ROWS);
    }

    /** Byte bound of one serialized before-image document (default 1 MiB). */
    public int getBeforeImageMaxBytes() {
        return parsePositiveInt(CONFIG_BEFORE_IMAGE_MAX_BYTES, beforeImageMaxBytes,
                BeforeImageLimits.DEFAULT_MAX_BYTES);
    }

    /**
     * The raw {@code path=mode} entries of {@code nop.db.migration.location-modes}; the
     * parsing/validation contract is {@link MigrationLocationModes}.
     */
    public List<String> getLocationModes() {
        if (locationModes == null) {
            return Collections.emptyList();
        }
        List<String> entries = new ArrayList<>(locationModes.size());
        for (String entry : locationModes) {
            if (entry == null || entry.trim().isEmpty()) {
                continue;
            }
            entries.add(entry.trim());
        }
        return Collections.unmodifiableList(entries);
    }

    public MigrationLockProvider getLockProvider() {
        try {
            return MigrationLockProvider.parse(lockProvider);
        } catch (NopException e) {
            e.param(ARG_LOCK_CONFIG_KEY, MigrationLockConfig.CONFIG_LOCK_PROVIDER);
            throw e;
        }
    }

    /**
     * The per-command lock wait override, or {@code null} when unset (the engine default
     * applies). Invalid durations are a typed {@code LOCK_FAILED} carrying the key and the
     * value.
     */
    public Long getLockWaitTimeoutMillis() {
        return parseOptionalMillis(lockWaitTimeout, MigrationLockConfig.CONFIG_LOCK_WAIT_TIMEOUT);
    }

    /**
     * The per-command lock lease override, or {@code null} when unset (the engine default
     * applies).
     */
    public Long getLockLeaseTimeMillis() {
        return parseOptionalMillis(lockLeaseTime, MigrationLockConfig.CONFIG_LOCK_LEASE_TIME);
    }

    /**
     * The out-of-order policy ({@code fail} / {@code ignore} / {@code execute}, default
     * {@code fail}). An unknown value is a typed configuration error, never a fallback.
     */
    public MigrationOutOfOrderPolicy getOutOfOrderPolicy() {
        return MigrationOutOfOrderPolicy.parse(outOfOrder);
    }

    /**
     * The optional baseline lower bound. It is an in-memory bound (plan D5): migrations at or
     * below it are taken over but no ledger row is written for it. A repeatable version key
     * can not be a baseline, so it is a typed configuration error.
     */
    public String getBaselineVersion() {
        if (baselineVersion == null || baselineVersion.trim().isEmpty()) {
            return null;
        }
        String value = baselineVersion.trim();
        if (MigrationVersionComparator.isRepeatable(value)) {
            throw invalidConfig(CONFIG_BASELINE_VERSION, baselineVersion,
                    "the baseline must be a versioned migration key, not a repeatable one");
        }
        return value;
    }

    public void setEnabled(Object enabled) {
        this.enabled = enabled;
    }

    public void setStartupEnabled(Object startupEnabled) {
        this.startupEnabled = startupEnabled;
    }

    public void setLocations(List<String> locations) {
        this.locations = locations;
    }

    public void setQuerySpaces(List<String> querySpaces) {
        this.querySpaces = querySpaces;
    }

    public void setFailFast(Object failFast) {
        this.failFast = failFast;
    }

    public void setStartupFailPolicy(String startupFailPolicy) {
        this.startupFailPolicy = startupFailPolicy;
    }

    public void setAllowDestructiveRollback(Object allowDestructiveRollback) {
        this.allowDestructiveRollback = allowDestructiveRollback;
    }

    public void setSqlEscapeHatch(String sqlEscapeHatch) {
        this.sqlEscapeHatch = sqlEscapeHatch;
    }

    public void setParseMode(String parseMode) {
        this.parseMode = parseMode;
    }

    public void setLocationModes(List<String> locationModes) {
        this.locationModes = locationModes;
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

    public void setCaptureBeforeImage(String captureBeforeImage) {
        this.captureBeforeImage = captureBeforeImage;
    }

    public void setBeforeImageMaxRows(String beforeImageMaxRows) {
        this.beforeImageMaxRows = beforeImageMaxRows;
    }

    public void setBeforeImageMaxBytes(String beforeImageMaxBytes) {
        this.beforeImageMaxBytes = beforeImageMaxBytes;
    }

    public void setOutOfOrder(String outOfOrder) {
        this.outOfOrder = outOfOrder;
    }

    public void setBaselineVersion(String baselineVersion) {
        this.baselineVersion = baselineVersion;
    }

    private static int parsePositiveInt(String configKey, String value, int defaultValue) {
        if (value == null || value.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 1) {
                throw invalidConfig(configKey, value, "the value must be a positive integer");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw invalidConfig(configKey, value, "the value must be a positive integer");
        }
    }

    private static Long parseOptionalMillis(String value, String configKey) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        return MigrationLockConfig.parseMillis(value, configKey);
    }

    /**
     * Exact {@code if-property} comparison: the final value as a string must be
     * {@code "true"}. No loose conversion, so {@code TRUE} / {@code 1} / {@code y} do not
     * enable the switch.
     */
    static boolean isExactTrue(Object value) {
        String text = ConvertHelper.toString(value);
        return "true".equals(text);
    }

    static boolean parseBoolean(String configKey, Object value, boolean defaultValue) {
        String text = ConvertHelper.toString(value);
        if (text == null || text.isEmpty()) {
            return defaultValue;
        }
        if ("true".equals(text)) {
            return true;
        }
        if ("false".equals(text)) {
            return false;
        }
        throw invalidConfig(configKey, text, "expected true or false");
    }

    static <E extends Enum<E>> E parseEnum(Class<E> type, String configKey, String value, E defaultValue) {
        String text = value == null ? null : value.trim();
        if (text == null || text.isEmpty()) {
            return defaultValue;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(text)) {
                return constant;
            }
        }
        throw invalidConfig(configKey, value,
                "expected one of " + Arrays.toString(type.getEnumConstants()));
    }

    static NopException invalidConfig(String configKey, Object value, String detail) {
        return new NopException(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID)
                .param(ARG_CONFIG_KEY, configKey)
                .param(ARG_CONFIG_VALUE, ConvertHelper.toString(value))
                .param(ARG_DETAIL, detail);
    }

    private static List<String> normalizeList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            if (!trimmed.isEmpty() && !normalized.contains(trimmed)) {
                normalized.add(trimmed);
            }
        }
        return Collections.unmodifiableList(normalized);
    }
}
