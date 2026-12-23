/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.api.core.exceptions.NopException;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.SqlEscapeHatchPolicy;
import io.nop.orm.OrmConfigs;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_CONFIG_KEY;
import static io.nop.db.migration.DbMigrationErrors.ARG_LOCK_CONFIG_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOCK_FAILED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The entry configuration carrier: defaults of every WI9 key, the boolean semantics shared
 * with {@code if-property}, and typed failures for invalid values.
 */
class TestMigrationEntryConfig {

    private final MigrationEntryConfig config = new MigrationEntryConfig();

    @Test
    void testDefaults() {
        assertFalse(config.isEnabled());
        assertFalse(config.isStartupEnabled());
        assertEquals(List.of(), config.getLocations());
        assertEquals(List.of(), config.getQuerySpaces());
        assertTrue(config.isFailFast());
        assertEquals(MigrationStartupFailPolicy.FAIL, config.getStartupFailPolicy());
        assertFalse(config.isAllowDestructiveRollback());
        assertEquals(SqlEscapeHatchPolicy.FORBID, config.getSqlEscapeHatchPolicy());
        assertEquals(MigrationParseMode.STRICT, config.getParseMode());
        assertEquals(List.of(), config.getLocationModes());
        assertEquals(MigrationLockProvider.AUTO, config.getLockProvider());
        assertNull(config.getLockWaitTimeoutMillis(), "unset keeps the engine default");
        assertNull(config.getLockLeaseTimeMillis(), "unset keeps the engine default");
    }

    @Test
    void testPathSwitchesNeedTheExactStringTrue() {
        for (String value : List.of("TRUE", "True", "1", "y", "yes", "on")) {
            config.setEnabled(value);
            config.setStartupEnabled(value);
            assertFalse(config.isEnabled(), "enabled must not accept " + value);
            assertFalse(config.isStartupEnabled(), "startup.enabled must not accept " + value);
        }

        config.setEnabled("true");
        config.setStartupEnabled(Boolean.TRUE);
        assertTrue(config.isEnabled());
        assertTrue(config.isStartupEnabled(), "a YAML boolean literal arrives as Boolean true");
    }

    @Test
    void testInvalidCommandBooleanIsTyped() {
        config.setFailFast("maybe");
        NopException e = assertThrows(NopException.class, config::isFailFast);
        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_FAIL_FAST, e.getParam(ARG_CONFIG_KEY));
        assertEquals("maybe", e.getParam(ARG_CONFIG_VALUE));

        config.setFailFast("false");
        assertFalse(config.isFailFast());

        config.setFailFast("TRUE");
        assertThrows(NopException.class, config::isFailFast, "no loose conversion for command options");

        config.setAllowDestructiveRollback("yes");
        NopException destructive = assertThrows(NopException.class, config::isAllowDestructiveRollback);
        assertEquals(MigrationEntryConfig.CONFIG_ALLOW_DESTRUCTIVE_ROLLBACK,
                destructive.getParam(ARG_CONFIG_KEY));
        assertEquals("yes", destructive.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testInvalidEnumValuesAreTyped() {
        config.setStartupFailPolicy("boom");
        NopException policy = assertThrows(NopException.class, config::getStartupFailPolicy);
        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), policy.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_STARTUP_FAIL_POLICY, policy.getParam(ARG_CONFIG_KEY));
        assertEquals("boom", policy.getParam(ARG_CONFIG_VALUE));

        config.setStartupFailPolicy("WARN");
        assertEquals(MigrationStartupFailPolicy.WARN, config.getStartupFailPolicy());

        config.setParseMode("v2");
        NopException parseMode = assertThrows(NopException.class, config::getParseMode);
        assertEquals(MigrationEntryConfig.CONFIG_PARSE_MODE, parseMode.getParam(ARG_CONFIG_KEY));
        assertEquals("v2", parseMode.getParam(ARG_CONFIG_VALUE));

        config.setSqlEscapeHatch("sometimes");
        NopException escapeHatch = assertThrows(NopException.class, config::getSqlEscapeHatchPolicy);
        assertEquals(MigrationEntryConfig.CONFIG_SQL_ESCAPE_HATCH, escapeHatch.getParam(ARG_CONFIG_KEY));
        assertEquals("sometimes", escapeHatch.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testBaselineVersionIsOptionalAndStrictlyVersioned() {
        assertNull(config.getBaselineVersion(), "unset means no configured lower bound");

        config.setBaselineVersion("  V2.0.0__create_order  ");
        assertEquals("V2.0.0__create_order", config.getBaselineVersion(), "trimmed");

        config.setBaselineVersion("   ");
        assertNull(config.getBaselineVersion(), "blank means unset");

        config.setBaselineVersion("R__view");
        NopException e = assertThrows(NopException.class, config::getBaselineVersion,
                "a repeatable key can never be a baseline");
        assertEquals(ERR_DB_MIGRATION_ENTRY_CONFIG_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationEntryConfig.CONFIG_BASELINE_VERSION, e.getParam(ARG_CONFIG_KEY));
        assertEquals("R__view", e.getParam(ARG_CONFIG_VALUE));
    }

    @Test
    void testInvalidLockProviderKeepsTheLockErrorAndAddsTheKey() {
        config.setLockProvider("advisory");

        NopException e = assertThrows(NopException.class, config::getLockProvider);
        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), e.getErrorCode());
        assertEquals(MigrationLockConfig.CONFIG_LOCK_PROVIDER, e.getParam(ARG_LOCK_CONFIG_KEY));
        assertEquals("advisory", e.getParam(ARG_LOCK_CONFIG_VALUE));
    }

    @Test
    void testInvalidLockTimingsAreTyped() {
        config.setLockWaitTimeout("not-a-duration");
        NopException wait = assertThrows(NopException.class, config::getLockWaitTimeoutMillis);
        assertEquals(ERR_DB_MIGRATION_LOCK_FAILED.getErrorCode(), wait.getErrorCode());
        assertEquals(MigrationLockConfig.CONFIG_LOCK_WAIT_TIMEOUT, wait.getParam(ARG_LOCK_CONFIG_KEY));
        assertEquals("not-a-duration", wait.getParam(ARG_LOCK_CONFIG_VALUE));

        config.setLockWaitTimeout("");
        config.setLockLeaseTime("soon");
        NopException lease = assertThrows(NopException.class, config::getLockLeaseTimeMillis);
        assertEquals(MigrationLockConfig.CONFIG_LOCK_LEASE_TIME, lease.getParam(ARG_LOCK_CONFIG_KEY));
        assertEquals("soon", lease.getParam(ARG_LOCK_CONFIG_VALUE));

        config.setLockLeaseTime("2m");
        assertEquals(120_000L, config.getLockLeaseTimeMillis());
    }

    @Test
    void testLocationsAndQuerySpacesAreNormalized() {
        config.setLocations(Arrays.asList(" /a ", "", null, "/a", "/b"));
        assertEquals(List.of("/a", "/b"), config.getLocations(),
                "blank entries are dropped and duplicates are collapsed");

        config.setQuerySpaces(Arrays.asList(" zeta ", "alpha", "zeta", " "));
        assertEquals(Arrays.asList("zeta", "alpha", "zeta", ""), config.getQuerySpaces(),
                "entries are only trimmed here: normalization and order are MigrationQuerySpaceOrder's job");
    }

    @Test
    void testInjectedFieldsAreNotPrivateAndEnabledReusesTheOrmConstant() throws Exception {
        assertEquals(OrmConfigs.CFG_DB_MIGRATION_ENABLED.getName(), MigrationEntryConfig.CONFIG_ENABLED,
                "the enabled key has one Java constant declaration (M10)");

        for (Field field : MigrationEntryConfig.class.getDeclaredFields()) {
            if (field.isAnnotationPresent(InjectValue.class)) {
                assertFalse(Modifier.isPrivate(field.getModifiers()),
                        "@InjectValue field must not be private (NopIoC): " + field.getName());
            }
        }

        Field enabled = MigrationEntryConfig.class.getDeclaredField("enabled");
        InjectValue injectValue = enabled.getAnnotation(InjectValue.class);
        assertTrue(injectValue.value().startsWith("@cfg:" + MigrationEntryConfig.CONFIG_ENABLED),
                injectValue.value());
    }
}
