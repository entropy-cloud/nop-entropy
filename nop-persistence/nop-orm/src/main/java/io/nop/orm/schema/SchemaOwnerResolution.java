/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.schema;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * schema owner 仲裁的只读结果：解析出的 owner、owner 是否显式配置、三个路径开关的最终配置值
 * 以及被判定为启用的开关集合。
 *
 * <p>构造后不可变，集合视图不可修改；消费方（启动入口等）只读取，不重新判定 owner。</p>
 */
public final class SchemaOwnerResolution {
    private final SchemaOwner owner;
    private final boolean explicit;
    private final Map<String, String> switchValues;
    private final Set<String> enabledSwitches;

    public SchemaOwnerResolution(SchemaOwner owner, boolean explicit,
                                 Map<String, String> switchValues, Set<String> enabledSwitches) {
        this.owner = owner;
        this.explicit = explicit;
        this.switchValues = Collections.unmodifiableMap(new LinkedHashMap<>(switchValues));
        this.enabledSwitches = Collections.unmodifiableSet(new LinkedHashSet<>(enabledSwitches));
    }

    public SchemaOwner getOwner() {
        return owner;
    }

    public boolean isExplicit() {
        return explicit;
    }

    /**
     * 三个路径开关的最终配置字符串；未配置的键以 {@code <unset>} 表示。
     */
    public Map<String, String> getSwitchValues() {
        return switchValues;
    }

    public Set<String> getEnabledSwitches() {
        return enabledSwitches;
    }

    public boolean isSwitchEnabled(String switchName) {
        return enabledSwitches.contains(switchName);
    }
}
