/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.ledger;

import io.nop.core.lang.sql.SQL;
import io.nop.dao.jdbc.IJdbcTemplate;

import java.util.Locale;

/**
 * WI17 T3（plan 2679 Phase 3 修正项）：JDBC 元数据回读在部分真库方言上漏报已存在的对象
 * （oracle-free：getIndexInfo/getColumns 系对 null schema 返回空，renameColumn 守卫与
 * ledger heal 因此得到假阴性），本类用数据库目录探测兜底。每个探测只在其目录存在的方言
 * 家族上成功，其他方言失败时保留主答案——无误报，本类不出现方言分支。
 *
 * <p>只读探测；经 {@link IJdbcTemplate} 执行（零裸 JDBC 门禁），不写任何 DDL。
 */
public final class CatalogProbeFallback {

    private CatalogProbeFallback() {
    }

    public static boolean columnExists(IJdbcTemplate jdbc, String querySpace, String tableName,
                                       String columnName) {
        try {
            Long count = jdbc.findLong(SQL.begin().querySpace(querySpace).sql(
                            "select count(*) from user_tab_columns where table_name = ? and column_name = ?",
                            upper(tableName), upper(columnName)).end(), 0L);
            return count != null && count > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static boolean indexExists(IJdbcTemplate jdbc, String querySpace, String tableName,
                                      String indexName, String firstIndexedColumn) {
        if (jdbc.existsIndex(querySpace, null, tableName, indexName)) {
            return true;
        }
        try {
            // oracle 家族：user_indexes 按名精确匹配（getIndexInfo 对 null schema 返回空）。
            // mssql 的 sys.indexes 探测实测不需要（wi17-phase3-fixer 独立核对：fixer 的
            // 修复让建表成功后 existsIndex 自然通过），保持探测面最小。
            Long count = jdbc.findLong(SQL.begin().querySpace(querySpace).sql(
                            "select count(*) from user_indexes where index_name = ?",
                            upper(indexName)).end(), 0L);
            if (count != null && count > 0) {
                return true;
            }
        } catch (RuntimeException e) {
            // user_indexes not available on this dialect
        }
        if (firstIndexedColumn == null) {
            return false;
        }
        try {
            // oracle 家族：功能等价的索引可能顶着系统生成名（如 PK 覆盖的列组，ORA-01408）
            Long count = jdbc.findLong(SQL.begin().querySpace(querySpace).sql(
                            "select count(*) from user_ind_columns where table_name = ? and column_name = ?",
                            upper(tableName), upper(firstIndexedColumn)).end(), 0L);
            return count != null && count > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static boolean viewExists(IJdbcTemplate jdbc, String querySpace, String viewName) {
        if (jdbc.existsView(querySpace, null, viewName)) {
            return true;
        }
        try {
            Long count = jdbc.findLong(SQL.begin().querySpace(querySpace).sql(
                            "select count(*) from user_views where view_name = ?",
                            upper(viewName)).end(), 0L);
            return count != null && count > 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String upper(String name) {
        return name == null ? null : name.toUpperCase(Locale.ROOT);
    }
}
