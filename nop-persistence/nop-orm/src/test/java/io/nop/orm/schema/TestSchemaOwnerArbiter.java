/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.schema;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.config.IConfigProvider;
import io.nop.api.core.config.SimpleConfigProvider;
import io.nop.api.core.exceptions.NopException;
import io.nop.orm.OrmConfigs;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import static io.nop.orm.OrmErrors.ARG_CLASS_NAME;
import static io.nop.orm.OrmErrors.ARG_CONFIG_VALUES;
import static io.nop.orm.OrmErrors.ARG_CONFLICT_KEYS;
import static io.nop.orm.OrmErrors.ARG_MODULE;
import static io.nop.orm.OrmErrors.ARG_OWNER;
import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_CONFLICT;
import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_INVALID;
import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_MODULE_MISSING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * schema owner 仲裁矩阵：缺省推导、显式 owner 一致性、冲突参数、布尔语义（与 if-property 一致）、
 * 模块可达性、只读结果。
 */
public class TestSchemaOwnerArbiter {
    private static final String INIT = OrmConfigs.CFG_INIT_DATABASE_SCHEMA.getName();
    private static final String AUTO_UPGRADE =
            OrmConfigs.CFG_DB_DIFFER_AUTO_UPGRADE_DATABASE.getName();
    private static final String MIGRATE = OrmConfigs.CFG_DB_MIGRATION_ENABLED.getName();
    private static final String OWNER = OrmConfigs.CFG_ORM_SCHEMA_OWNER.getName();

    private static SchemaOwnerArbiter arbiter(Map<String, Object> config, String... presentClasses) {
        Set<String> present = new LinkedHashSet<>(Arrays.asList(presentClasses));
        return new SchemaOwnerArbiter(config::get, present::contains);
    }

    private static SchemaOwnerArbiter arbiter(Map<String, Object> config) {
        return arbiter(config, new String[0]);
    }

    private static Map<String, Object> config(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    // ---- 缺省推导 ----

    @Test
    public void testAllOffDerivesNone() {
        SchemaOwnerResolution resolution = arbiter(Collections.emptyMap()).getSchemaOwnerResolution();
        assertEquals(SchemaOwner.NONE, resolution.getOwner());
        assertFalse(resolution.isExplicit());
        assertTrue(resolution.getEnabledSwitches().isEmpty());
        assertEquals(SchemaOwnerArbiter.VALUE_UNSET, resolution.getSwitchValues().get(INIT));
    }

    @Test
    public void testSingleSwitchDerivesItsOwner() {
        assertEquals(SchemaOwner.INIT, arbiter(config(INIT, "true")).getSchemaOwner());
        assertEquals(SchemaOwner.AUTO_UPGRADE, arbiter(config(AUTO_UPGRADE, "true"),
                SchemaOwnerArbiter.CLASS_AUTO_UPGRADE_INITIALIZER).getSchemaOwner());
        assertEquals(SchemaOwner.MIGRATE, arbiter(config(MIGRATE, "true"),
                SchemaOwnerArbiter.CLASS_MIGRATION_ENGINE).getSchemaOwner());
    }

    @Test
    public void testMultipleSwitchesWithoutOwnerFails() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(INIT, "true", MIGRATE, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), e.getErrorCode());
        assertEquals(SchemaOwnerArbiter.OWNER_UNSET, e.getParam(ARG_OWNER));
        assertEquals(new LinkedHashSet<>(Arrays.asList(INIT, MIGRATE)),
                e.getParam(ARG_CONFLICT_KEYS));

        @SuppressWarnings("unchecked")
        Map<String, String> values = (Map<String, String>) e.getParam(ARG_CONFIG_VALUES);
        assertEquals("true", values.get(INIT));
        assertEquals("true", values.get(MIGRATE));
        assertEquals(SchemaOwnerArbiter.VALUE_UNSET, values.get(AUTO_UPGRADE));
    }

    @Test
    public void testAllThreeSwitchesWithoutOwnerReportsAllOfThem() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(INIT, "true", AUTO_UPGRADE, "true", MIGRATE, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), e.getErrorCode());
        assertEquals(new LinkedHashSet<>(Arrays.asList(INIT, AUTO_UPGRADE, MIGRATE)),
                e.getParam(ARG_CONFLICT_KEYS));
        assertTrue(e.getMessage().contains(INIT));
        assertTrue(e.getMessage().contains(AUTO_UPGRADE));
        assertTrue(e.getMessage().contains(MIGRATE));
    }

    // ---- 显式 owner ----

    @Test
    public void testExplicitOwnerMatchingSwitches() {
        SchemaOwnerResolution init = arbiter(config(OWNER, "init", INIT, "true"))
                .getSchemaOwnerResolution();
        assertEquals(SchemaOwner.INIT, init.getOwner());
        assertTrue(init.isExplicit());

        assertEquals(SchemaOwner.AUTO_UPGRADE, arbiter(config(OWNER, "auto-upgrade", AUTO_UPGRADE, "true"),
                SchemaOwnerArbiter.CLASS_AUTO_UPGRADE_INITIALIZER).getSchemaOwner());
        assertEquals(SchemaOwner.MIGRATE, arbiter(config(OWNER, "migrate", MIGRATE, "true"),
                SchemaOwnerArbiter.CLASS_MIGRATION_ENGINE).getSchemaOwner());
        assertEquals(SchemaOwner.NONE, arbiter(config(OWNER, "none")).getSchemaOwner());
    }

    @Test
    public void testExplicitOwnerIsTrimmedAndCaseInsensitive() {
        assertEquals(SchemaOwner.INIT, arbiter(config(OWNER, "  INIT ", INIT, "true")).getSchemaOwner());
        assertEquals(SchemaOwner.AUTO_UPGRADE, arbiter(config(OWNER, "Auto-Upgrade", AUTO_UPGRADE, "true"),
                SchemaOwnerArbiter.CLASS_AUTO_UPGRADE_INITIALIZER).getSchemaOwner());
    }

    @Test
    public void testExplicitOwnerMismatchFails() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "init")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), e.getErrorCode());
        assertEquals("init", e.getParam(ARG_OWNER));
        assertEquals(Collections.singleton(INIT), e.getParam(ARG_CONFLICT_KEYS));

        // owner=init 但 auto-upgrade 开关也开着：一次报告 owner 与全部冲突键
        NopException both = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "init", AUTO_UPGRADE, "true")).getSchemaOwner());
        assertEquals(new LinkedHashSet<>(Arrays.asList(INIT, AUTO_UPGRADE)),
                both.getParam(ARG_CONFLICT_KEYS));
    }

    @Test
    public void testExplicitNoneRejectsAnyEnabledSwitch() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "none", INIT, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), e.getErrorCode());
        assertEquals("none", e.getParam(ARG_OWNER));
        assertEquals(Collections.singleton(INIT), e.getParam(ARG_CONFLICT_KEYS));
    }

    @Test
    public void testExplicitOwnerMatchingOneOfThreeReportsTheOtherTwo() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "init", INIT, "true", AUTO_UPGRADE, "true", MIGRATE, "true"))
                        .getSchemaOwner());
        assertEquals(new LinkedHashSet<>(Arrays.asList(AUTO_UPGRADE, MIGRATE)),
                e.getParam(ARG_CONFLICT_KEYS));
    }

    @Test
    public void testInvalidOwnerValueFails() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "bogus")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_INVALID.getErrorCode(), e.getErrorCode());
        assertEquals("bogus", e.getParam(ARG_OWNER));

        NopException blankIsDerived = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "   ", INIT, "true", MIGRATE, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_CONFLICT.getErrorCode(), blankIsDerived.getErrorCode());
    }

    // ---- 布尔语义：与 if-property 的精确字符串判定一致 ----

    @Test
    public void testOnlyExactStringTrueEnables() {
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled(null));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled(""));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled("TRUE"));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled("True"));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled("1"));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled("y"));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled("yes"));
        assertFalse(SchemaOwnerArbiter.isSwitchEnabled(Boolean.FALSE));
        assertTrue(SchemaOwnerArbiter.isSwitchEnabled("true"));
        assertTrue(SchemaOwnerArbiter.isSwitchEnabled(Boolean.TRUE));
    }

    @Test
    public void testLooseBooleanStringsDoNotChangeDerivedOwner() {
        assertEquals(SchemaOwner.NONE, arbiter(config(INIT, "TRUE")).getSchemaOwner());
        assertEquals(SchemaOwner.NONE, arbiter(config(INIT, "1")).getSchemaOwner());
        assertEquals(SchemaOwner.NONE, arbiter(config(INIT, "y")).getSchemaOwner());
        // YAML 布尔字面量在配置源中已是 Boolean true
        assertEquals(SchemaOwner.INIT, arbiter(config(INIT, Boolean.TRUE)).getSchemaOwner());
    }

    /**
     * 用独立 provider 观察配置源原始值：全局 provider 已注册 Boolean 类型引用时，
     * assignConfigValue 会把字符串先转换成 Boolean，无法复现 if-property 的原始字符串比较。
     */
    @Test
    public void testAssignConfigValueStringValuesDoNotEnable() {
        for (String value : Arrays.asList("TRUE", "1", "y")) {
            withFreshConfigProvider(() -> {
                AppConfig.getConfigProvider().assignConfigValue(INIT, value);
                assertEquals(SchemaOwner.NONE, new SchemaOwnerArbiter().getSchemaOwner(),
                        "string value must not enable the path: " + value);
            });
        }
    }

    @Test
    public void testAssignConfigValueYamlBooleanTrueEnables() {
        withFreshConfigProvider(() -> {
            AppConfig.getConfigProvider().assignConfigValue(INIT, Boolean.TRUE);
            assertEquals(SchemaOwner.INIT, new SchemaOwnerArbiter().getSchemaOwner());
        });
    }

    private static void withFreshConfigProvider(Runnable action) {
        IConfigProvider old = AppConfig.getConfigProvider();
        AppConfig.registerConfigProvider(new SimpleConfigProvider());
        try {
            action.run();
        } finally {
            AppConfig.registerConfigProvider(old);
        }
    }

    // ---- 模块可达性 ----

    @Test
    public void testMissingAutoUpgradeModuleFails() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(AUTO_UPGRADE, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_MODULE_MISSING.getErrorCode(), e.getErrorCode());
        assertEquals("auto-upgrade", e.getParam(ARG_OWNER));
        assertEquals(SchemaOwnerArbiter.MODULE_NOP_DBTOOL_CORE, e.getParam(ARG_MODULE));
        assertEquals(SchemaOwnerArbiter.CLASS_AUTO_UPGRADE_INITIALIZER, e.getParam(ARG_CLASS_NAME));
    }

    @Test
    public void testMissingMigrationModuleFails() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(MIGRATE, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_MODULE_MISSING.getErrorCode(), e.getErrorCode());
        assertEquals("migrate", e.getParam(ARG_OWNER));
        assertEquals(SchemaOwnerArbiter.MODULE_NOP_DB_MIGRATION, e.getParam(ARG_MODULE));
        assertEquals(SchemaOwnerArbiter.CLASS_MIGRATION_ENGINE, e.getParam(ARG_CLASS_NAME));
    }

    @Test
    public void testInitAndNoneNeedNoOptionalModule() {
        assertEquals(SchemaOwner.INIT, arbiter(config(INIT, "true")).getSchemaOwner());
        assertEquals(SchemaOwner.NONE, arbiter(Collections.emptyMap()).getSchemaOwner());
    }

    @Test
    public void testExplicitOwnerMissingModuleFails() {
        NopException e = assertThrows(NopException.class,
                () -> arbiter(config(OWNER, "migrate", MIGRATE, "true")).getSchemaOwner());
        assertEquals(ERR_ORM_SCHEMA_OWNER_MODULE_MISSING.getErrorCode(), e.getErrorCode());
    }

    // ---- 只读结果 ----

    @Test
    public void testResolutionIsStableAndReadOnly() {
        SchemaOwnerArbiter arbiter = arbiter(config(INIT, "true"));
        SchemaOwnerResolution resolution = arbiter.getSchemaOwnerResolution();
        assertSame(resolution, arbiter.getSchemaOwnerResolution());
        assertNotNull(resolution);

        assertThrows(UnsupportedOperationException.class,
                () -> resolution.getSwitchValues().put("x", "y"));
        assertThrows(UnsupportedOperationException.class,
                () -> resolution.getEnabledSwitches().add("x"));
    }
}
