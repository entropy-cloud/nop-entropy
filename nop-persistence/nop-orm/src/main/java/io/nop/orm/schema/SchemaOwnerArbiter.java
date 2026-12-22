/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.schema;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.exceptions.NopException;
import io.nop.orm.OrmConfigs;
import io.nop.orm.initialize.DataBaseSchemaInitializer;
import jakarta.annotation.PostConstruct;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import static io.nop.orm.OrmErrors.ARG_CLASS_NAME;
import static io.nop.orm.OrmErrors.ARG_CONFIG_VALUES;
import static io.nop.orm.OrmErrors.ARG_CONFLICT_KEYS;
import static io.nop.orm.OrmErrors.ARG_MODULE;
import static io.nop.orm.OrmErrors.ARG_OWNER;
import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_CONFLICT;
import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_MODULE_MISSING;

/**
 * schema 演进路径 owner 的常驻仲裁器。
 *
 * <p>平台有三条会修改 schema 的路径：ORM init（{@code nop.orm.init-database-schema}）、
 * dbtool auto-upgrade（{@code nop.orm.db-differ.auto-upgrade-database}）与迁移引擎
 * （{@code nop.db.migration.enabled}）。同一 querySpace 只允许一个 owner，由
 * {@code nop.orm.schema-owner = init | auto-upgrade | migrate | none} 显式声明；
 * 未显式声明时由已启用的开关推导。</p>
 *
 * <p>本 bean 在 {@code orm-defaults.beans.xml} 中常驻、force-init，并
 * {@code ioc:before} 两条 initializer，因此冲突配置在任何 schema 变更之前让启动失败。
 * 解析结果只读暴露给启动入口等消费方。</p>
 */
public class SchemaOwnerArbiter implements ISchemaOwnerResolver {
    public static final String OWNER_UNSET = "unset";
    public static final String VALUE_UNSET = "<unset>";

    public static final String CLASS_INIT_DATABASE_SCHEMA = DataBaseSchemaInitializer.class.getName();
    public static final String CLASS_AUTO_UPGRADE_INITIALIZER =
            "io.nop.dbtool.core.initialize.DataBaseUpgradeInitializer";
    public static final String CLASS_MIGRATION_ENGINE = "io.nop.db.migration.core.MigrationEngine";

    public static final String MODULE_NOP_DBTOOL_CORE = "nop-dbtool-core";
    public static final String MODULE_NOP_DB_MIGRATION = "nop-db-migration";

    /**
     * 路径开关 → owner。迭代顺序固定为 init、auto-upgrade、migrate，错误信息因此稳定。
     */
    static final Map<String, SchemaOwner> SWITCH_OWNERS;

    static {
        Map<String, SchemaOwner> map = new LinkedHashMap<>();
        map.put(OrmConfigs.CFG_INIT_DATABASE_SCHEMA.getName(), SchemaOwner.INIT);
        map.put(OrmConfigs.CFG_DB_DIFFER_AUTO_UPGRADE_DATABASE.getName(), SchemaOwner.AUTO_UPGRADE);
        map.put(OrmConfigs.CFG_DB_MIGRATION_ENABLED.getName(), SchemaOwner.MIGRATE);
        SWITCH_OWNERS = Collections.unmodifiableMap(map);
    }

    static final List<String> SWITCH_KEYS =
            Collections.unmodifiableList(new ArrayList<>(SWITCH_OWNERS.keySet()));

    private final Function<String, Object> configValueGetter;
    private final Predicate<String> classPresenceChecker;

    private volatile SchemaOwnerResolution resolution;

    public SchemaOwnerArbiter() {
        this(AppConfig::var, SchemaOwnerArbiter::isClassPresent);
    }

    SchemaOwnerArbiter(Function<String, Object> configValueGetter,
                       Predicate<String> classPresenceChecker) {
        this.configValueGetter = Objects.requireNonNull(configValueGetter, "configValueGetter");
        this.classPresenceChecker = Objects.requireNonNull(classPresenceChecker, "classPresenceChecker");
    }

    @PostConstruct
    public void init() {
        getSchemaOwnerResolution();
    }

    @Override
    public SchemaOwner getSchemaOwner() {
        return getSchemaOwnerResolution().getOwner();
    }

    @Override
    public SchemaOwnerResolution getSchemaOwnerResolution() {
        SchemaOwnerResolution result = resolution;
        if (result == null) {
            synchronized (this) {
                result = resolution;
                if (result == null) {
                    result = resolve();
                    resolution = result;
                }
            }
        }
        return result;
    }

    SchemaOwnerResolution resolve() {
        Map<String, String> switchValues = new LinkedHashMap<>();
        Set<String> enabledSwitches = new LinkedHashSet<>();
        for (String switchName : SWITCH_KEYS) {
            Object value = configValueGetter.apply(switchName);
            switchValues.put(switchName, displayValue(value));
            if (isSwitchEnabled(value))
                enabledSwitches.add(switchName);
        }

        String ownerText = ConvertHelper.toString(
                configValueGetter.apply(OrmConfigs.CFG_ORM_SCHEMA_OWNER.getName()));
        boolean explicit = ownerText != null && !ownerText.trim().isEmpty();

        SchemaOwner owner;
        if (!explicit) {
            if (enabledSwitches.size() >= 2)
                throw newConflict(OWNER_UNSET, enabledSwitches, switchValues);
            if (enabledSwitches.isEmpty()) {
                owner = SchemaOwner.NONE;
            } else {
                owner = Objects.requireNonNull(SWITCH_OWNERS.get(enabledSwitches.iterator().next()),
                        "owner of enabled switch");
            }
        } else {
            owner = SchemaOwner.fromConfig(ownerText);
            Set<String> expectedSwitches = switchesOf(owner);
            Set<String> conflictKeys = new LinkedHashSet<>();
            for (String switchName : SWITCH_KEYS) {
                if (enabledSwitches.contains(switchName) != expectedSwitches.contains(switchName))
                    conflictKeys.add(switchName);
            }
            if (!conflictKeys.isEmpty())
                throw newConflict(owner.getConfigValue(), conflictKeys, switchValues);
        }

        checkModulePresent(owner);
        return new SchemaOwnerResolution(owner, explicit, switchValues, enabledSwitches);
    }

    void checkModulePresent(SchemaOwner owner) {
        String module;
        String className;
        if (owner == SchemaOwner.AUTO_UPGRADE) {
            module = MODULE_NOP_DBTOOL_CORE;
            className = CLASS_AUTO_UPGRADE_INITIALIZER;
        } else if (owner == SchemaOwner.MIGRATE) {
            module = MODULE_NOP_DB_MIGRATION;
            className = CLASS_MIGRATION_ENGINE;
        } else {
            // init 的实现在 nop-orm 内恒在；none 不需要任何实现
            return;
        }

        if (!classPresenceChecker.test(className))
            throw new NopException(ERR_ORM_SCHEMA_OWNER_MODULE_MISSING)
                    .param(ARG_OWNER, owner.getConfigValue())
                    .param(ARG_MODULE, module)
                    .param(ARG_CLASS_NAME, className);
    }

    static Set<String> switchesOf(SchemaOwner owner) {
        Set<String> switches = new LinkedHashSet<>();
        for (Map.Entry<String, SchemaOwner> entry : SWITCH_OWNERS.entrySet()) {
            if (entry.getValue() == owner)
                switches.add(entry.getKey());
        }
        return switches;
    }

    /**
     * 与 {@code if-property} 完全相同的布尔判定：读取最终配置值，转成字符串后精确等于
     * {@code "true"} 才算启用（{@code if-property} 缺省比较值就是 {@code "true"}，
     * 且 {@code enableIfMissing=false}）。不做 {@code TRUE}/{@code 1}/{@code y} 之类的宽松
     * 转换，否则会出现“仲裁认为启用、bean 实际未创建”的假冲突。
     *
     * <p>YAML 布尔字面量在配置源中已是 {@link Boolean#TRUE}，转字符串为 {@code "true"}，
     * 因此启用；以字符串形式出现的 {@code "TRUE"}/{@code "1"}/{@code "y"} 不启用。</p>
     */
    static boolean isSwitchEnabled(Object configValue) {
        String value = ConvertHelper.toString(configValue);
        if (value == null || value.isEmpty())
            return false;
        return value.equals("true");
    }

    static String displayValue(Object configValue) {
        String value = ConvertHelper.toString(configValue);
        return value == null ? VALUE_UNSET : value;
    }

    static boolean isClassPresent(String className) {
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null && canLoad(className, contextLoader))
            return true;
        ClassLoader ownLoader = SchemaOwnerArbiter.class.getClassLoader();
        return ownLoader != contextLoader && canLoad(className, ownLoader);
    }

    private static boolean canLoad(String className, ClassLoader loader) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    NopException newConflict(String ownerText, Set<String> conflictKeys, Map<String, String> switchValues) {
        return new NopException(ERR_ORM_SCHEMA_OWNER_CONFLICT)
                .param(ARG_OWNER, ownerText)
                .param(ARG_CONFLICT_KEYS, new LinkedHashSet<>(conflictKeys))
                .param(ARG_CONFIG_VALUES, new LinkedHashMap<>(switchValues));
    }
}
