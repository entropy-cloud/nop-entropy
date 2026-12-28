/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration;

import io.nop.dao.dialect.IDialect;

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

    /** The normalized current dialect name used for selector and filter evidence. */
    public static String currentDbType(IDialect dialect) {
        return dialect == null ? null : normalizeDbType(dialect.getName());
    }

    /**
     * The single safety whitelist for judging a zero-prefix JDBC failure: H2
     * requires a semicolon between top-level commands and the splitter consumes
     * that separator, so a split H2 unit cannot hide an already committed command.
     */
    public static boolean isH2Dialect(IDialect dialect) {
        return "h2".equals(currentDbType(dialect));
    }
}
