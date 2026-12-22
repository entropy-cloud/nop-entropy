/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.orm.schema;

import io.nop.api.core.exceptions.NopException;

import java.util.Locale;

import static io.nop.orm.OrmErrors.ARG_OWNER;
import static io.nop.orm.OrmErrors.ERR_ORM_SCHEMA_OWNER_INVALID;

/**
 * schema 演进路径的唯一 owner。同一 querySpace 同一时刻只允许一条路径修改 schema。
 */
public enum SchemaOwner {
    INIT("init"),
    AUTO_UPGRADE("auto-upgrade"),
    MIGRATE("migrate"),
    NONE("none");

    private final String configValue;

    SchemaOwner(String configValue) {
        this.configValue = configValue;
    }

    public String getConfigValue() {
        return configValue;
    }

    public static SchemaOwner fromConfig(String value) {
        String normalized = value == null ? null : value.trim().toLowerCase(Locale.ROOT);
        for (SchemaOwner owner : values()) {
            if (owner.configValue.equals(normalized))
                return owner;
        }
        throw new NopException(ERR_ORM_SCHEMA_OWNER_INVALID).param(ARG_OWNER, value);
    }
}
