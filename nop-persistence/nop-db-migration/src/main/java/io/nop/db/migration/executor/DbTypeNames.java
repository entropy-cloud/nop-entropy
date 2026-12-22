/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.executor;

/**
 * Normalizes a database type name to the nop-dao dialect name.
 *
 * <p>The xdef documentation advertised "sqlserver" while the dialect registry
 * names it "mssql", so values written as "sqlserver" never matched. This is the
 * single normalization used by the sql change and the dbTypeFilter handler.</p>
 */
public final class DbTypeNames {
    private DbTypeNames() {
    }

    public static String normalizeDbType(String dbType) {
        if (dbType == null) {
            return null;
        }
        String name = dbType.trim().toLowerCase();
        if ("sqlserver".equals(name)) {
            return "mssql";
        }
        return name;
    }
}
