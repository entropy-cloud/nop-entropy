/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.api;

import io.nop.dao.jdbc.IJdbcTemplate;
import io.nop.db.migration.ledger.CatalogProbeFallback;
import io.nop.dataset.IDataSetMeta;

import java.util.Objects;

/**
 * What a guard may inspect (D5): the platform JDBC seam, the effective
 * querySpace and the change identity.
 *
 * <p>A guard never writes its own metadata query. It only calls
 * {@code IJdbcTemplate.exists*} / {@code getTableMeta}; the platform decides how
 * those are answered for a dialect.</p>
 */
public final class GuardEvaluationContext {
    private final IJdbcTemplate jdbcTemplate;
    private final String querySpace;
    private final String version;
    private final String changeId;
    private final String changeType;

    public GuardEvaluationContext(IJdbcTemplate jdbcTemplate, String querySpace, String version,
                                  String changeId, String changeType) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
        this.querySpace = querySpace;
        this.version = version;
        this.changeId = changeId;
        this.changeType = changeType;
    }

    public IJdbcTemplate getJdbcTemplate() {
        return jdbcTemplate;
    }

    public String getQuerySpace() {
        return querySpace;
    }

    public String getVersion() {
        return version;
    }

    public String getChangeId() {
        return changeId;
    }

    public String getChangeType() {
        return changeType;
    }

    public boolean existsTable(String schemaName, String tableName) {
        return jdbcTemplate.existsTable(querySpace, schemaName, tableName);
    }

    public boolean existsColumn(String schemaName, String tableName, String columnName) {
        // 目录探测兜底见 CatalogProbeFallback（oracle 家族 JDBC 元数据回读漏报存在的列）
        return jdbcTemplate.existsColumn(querySpace, schemaName, tableName, columnName)
                || io.nop.db.migration.ledger.CatalogProbeFallback.columnExists(jdbcTemplate, querySpace, tableName, columnName);
    }

    public boolean existsIndex(String schemaName, String tableName, String indexName) {
        return io.nop.db.migration.ledger.CatalogProbeFallback.indexExists(jdbcTemplate, querySpace, tableName, indexName, null);
    }

    /** dropIndex 守卫携带索引列，目录探测可按列组识别功能等价索引。 */
    public boolean existsIndex(String schemaName, String tableName, String indexName,
                               String firstIndexedColumn) {
        return io.nop.db.migration.ledger.CatalogProbeFallback.indexExists(jdbcTemplate, querySpace, tableName, indexName,
                firstIndexedColumn);
    }

    public boolean existsView(String schemaName, String viewName) {
        return jdbcTemplate.existsView(querySpace, schemaName, viewName)
                || io.nop.db.migration.ledger.CatalogProbeFallback.viewExists(jdbcTemplate, querySpace, viewName);
    }

    public IDataSetMeta getTableMeta(String tableName) {
        return jdbcTemplate.getTableMeta(querySpace, tableName);
    }
}
