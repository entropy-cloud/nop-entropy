/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

/**
 * The DDL category carried by a {@link DdlStatement}'s identity (D2).
 */
public enum DdlKind {
    CREATE_TABLE,
    DROP_TABLE,
    RENAME_TABLE,
    RENAME_COLUMN,
    ADD_COLUMN,
    DROP_COLUMN,
    ALTER_COLUMN,
    CREATE_INDEX,
    DROP_INDEX,
    CREATE_VIEW,
    DROP_VIEW;

    /**
     * The DDL category of a change type, or {@code null} when the change is not
     * a structural DDL change (data / sql / customChange / eql / dbTypeFilter).
     */
    public static DdlKind forChangeType(String changeType) {
        if (changeType == null) {
            return null;
        }
        switch (changeType) {
            case "createTable":
                return CREATE_TABLE;
            case "dropTable":
                return DROP_TABLE;
            case "renameTable":
                return RENAME_TABLE;
            case "renameColumn":
                return RENAME_COLUMN;
            case "addColumn":
                return ADD_COLUMN;
            case "dropColumn":
                return DROP_COLUMN;
            case "alterColumn":
                return ALTER_COLUMN;
            case "createIndex":
                return CREATE_INDEX;
            case "dropIndex":
                return DROP_INDEX;
            case "createView":
                return CREATE_VIEW;
            case "dropView":
                return DROP_VIEW;
            default:
                return null;
        }
    }
}
