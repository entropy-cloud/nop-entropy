/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.dao.jdbc;

import io.nop.api.core.time.IEstimatedClock;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.api.ISqlExecutor;
import io.nop.dao.dialect.IDialect;
import io.nop.dao.dialect.IDialectProvider;
import io.nop.dao.metrics.IDaoMetrics;
import io.nop.dao.txn.ITransactionTemplate;
import io.nop.dataset.IDataSetMeta;
import jakarta.annotation.Nonnull;

import java.sql.Connection;
import java.sql.Timestamp;
import java.util.List;
import java.util.function.Function;

public interface IJdbcTemplate extends ISqlExecutor, IDialectProvider {

    IDialect getDialectForQuerySpace(String querySpace);

    IDaoMetrics getDaoMetrics();

    ITransactionTemplate txn();

    Connection currentConnection(String querySpace);

    Connection openConnection(String querySpace);

    <T> T runWithConnection(SQL sql, Function<Connection, T> callback);

    /**
     * 调用数据库函数。sql必须为 {? = call func(...)} 形式的callable语句，
     * 返回第一个OUT参数的值（由框架自动注册），而不是更新计数。
     * OUT参数以VARCHAR类型注册；IN参数marker自动自JDBC位置2起绑定（位置1为OUT返回），
     * 带参与零参形态均无需手工偏移。
     */
    Object callFunc(@Nonnull SQL sql);

    boolean existsTable(String querySpace, String tableName);

    default boolean existsTable(String querySpace, String schemaName, String tableName) {
        return existsTable(querySpace, tableName);
    }

    default boolean existsColumn(String querySpace, String schemaName, String tableName, String columnName) {
        throw new UnsupportedOperationException();
    }

    default boolean existsIndex(String querySpace, String schemaName, String tableName, String indexName) {
        throw new UnsupportedOperationException();
    }

    default boolean existsForeignKey(String querySpace, String schemaName, String tableName, String foreignKeyName) {
        throw new UnsupportedOperationException();
    }

    default boolean existsSequence(String querySpace, String schemaName, String sequenceName) {
        throw new UnsupportedOperationException();
    }

    default boolean existsView(String querySpace, String schemaName, String viewName) {
        throw new UnsupportedOperationException();
    }

    /**
     * 调用数据库的current_timestamp函数来返回数据库当前时间
     *
     * @return 当前时间戳
     */
    Timestamp getDbCurrentTimestamp(String querySpace);

    /**
     * 从数据库获取时间戳本身需要消耗一定的时间，因此返回的是一个时间范围。time = dbTime + now - [fetchBeginTime, fetchEndTime]
     */
    IEstimatedClock getDbEstimatedClock(String querySpace);

    boolean isQuerySpaceDefined(String querySpace);

    IDataSetMeta getTableMeta(String querySpace, String tableName);

    /**
     * WI11 批量 upsert 原语（执行面）：按 querySpace 的方言生成单语句原子 upsert 并执行。
     *
     * <p>方言有原生 upsert（postgresql/pg、mysql/mariadb、h2 三族名前缀）时，在同一个
     * REQUIRED 事务内逐行执行同一条 upsert 语句文本（行级原子由单语句保证，批级一致性
     * 由事务保证）。方言无原生 upsert 时按 {@code policy} 显式分流——
     * {@link UpsertPolicy#NATIVE_ONLY} 抛 {@code nop.err.dao.sql.feature-not-supported}；
     * {@link UpsertPolicy#FALLBACK_INSERT_UPDATE} 逐行走"INSERT 单独事务 → 重复键判定 →
     * UPDATE 新事务"回落（批级仅行级原子，见设计契约不保证项）。
     *
     * <p>标识符统一经 {@link IDialect#escapeSQLName(String)} 转义；重复键判定复用既有
     * {@code ERR_SQL_DUPLICATE_KEY} 翻译链（见 {@link UpsertStatements#isDuplicateKeyException}）。
     *
     * @param querySpace      目标数据源
     * @param sqlName         SQL 名（可观测性；回落 UPDATE 语句名为 sqlName + "Update"）
     * @param tableName       目标表名
     * @param columns         有序列集（占位符顺序）
     * @param conflictColumns 冲突键列集（非空，须对应表上唯一约束，⊆ columns）
     * @param updateColumns   撞键时被覆写的列（⊆ columns；执行面要求非空——空集是
     *                        {@link UpsertStatements#buildNativeUpsertSqlText} 静态面的 key-only 形态）
     * @param rows            行批数据，每行按 columns 对齐
     * @param policy          无原生 upsert 时的显式行为（必填，无默认值）
     */
    /**
     * Executes a batch of parameterless SQL statements on the current connection /
     * transaction of the query space (v3 WI1, loadData chunk execution). The default
     * implementation falls back to sequential {@link #executeUpdate(SQL)} calls;
     * JDBC implementations may use one JDBC {@code Statement} batch.
     *
     * <p>All SQL texts must be parameterless; the batch preserves statement order.
     * Failures are translated by the dialect SQL exception translator of the first
     * statement.</p>
     */
    default void executeBatch(List<SQL> sqlList) {
        if (sqlList == null) {
            return;
        }
        for (SQL sql : sqlList) {
            executeUpdate(sql);
        }
    }

    default void upsertBatch(String querySpace, String sqlName, String tableName,
                             List<String> columns, List<String> conflictColumns, List<String> updateColumns,
                             List<Object[]> rows, UpsertPolicy policy) {
        UpsertExecutors.upsertBatch(this, querySpace, sqlName, tableName, columns, conflictColumns, updateColumns,
                rows, policy);
    }
}