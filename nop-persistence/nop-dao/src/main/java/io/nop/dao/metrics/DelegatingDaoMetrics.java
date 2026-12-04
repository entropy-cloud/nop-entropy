/**
 * Copyright (c) 2026 Nop Platform. All rights reserved.
 */
package io.nop.dao.metrics;

import io.nop.api.core.beans.LongRangeBean;
import io.nop.core.lang.sql.SQL;

/**
 * plan 2598 Phase 1：IDaoMetrics 委托链节点。
 *
 * <p>dao-defaults.beans.xml 中的 {@code nopDaoMetricsChain}（ioc:default="true"）缺省
 * 直接委托既有 {@code nopDaoMetrics}（DaoMetricsImpl，保留原名不动以维持存量业务
 * 同名覆盖契约），行为零变化。录制模块（plan 2598 Phase 3 RecordingDaoMetricsWrapper）
 * 经 {@code ioc:allow-override="true"} 覆盖本 bean 注入带 SQL 轨迹旁路的装饰实现，
 * 从而解耦 nopTransactionManager / nopJdbcTemplate 对具体 metrics 实现的直接引用。
 */
public class DelegatingDaoMetrics implements IDaoMetrics {
    private IDaoMetrics target;

    public IDaoMetrics getTarget() {
        return target;
    }

    public void setTarget(IDaoMetrics target) {
        this.target = target;
    }

    @Override
    public void onQueryCacheHit(SQL sql, LongRangeBean range, long rowCount) {
        target.onQueryCacheHit(sql, range, rowCount);
    }

    @Override
    public void onObtainConnection() {
        target.onObtainConnection();
    }

    @Override
    public Object beginQuery(SQL sql, LongRangeBean range) {
        return target.beginQuery(sql, range);
    }

    @Override
    public void endQuery(SQL sql, Object meter, long readCount, Exception error) {
        target.endQuery(sql, meter, readCount, error);
    }

    @Override
    public Object beginExecuteUpdate(SQL sql) {
        return target.beginExecuteUpdate(sql);
    }

    @Override
    public void endExecuteUpdate(SQL sql, Object meter, long updateCount, Exception error) {
        target.endExecuteUpdate(sql, meter, updateCount, error);
    }

    @Override
    public Object beginBatchUpdate(String sql) {
        return target.beginBatchUpdate(sql);
    }

    @Override
    public void endBatchUpdate(String sql, Object meter, long batchCount, Exception error) {
        target.endBatchUpdate(sql, meter, batchCount, error);
    }

    @Override
    public void onTransactionOpen(String txnGroup) {
        target.onTransactionOpen(txnGroup);
    }

    @Override
    public void onTransactionSuccess(String txnGroup) {
        target.onTransactionSuccess(txnGroup);
    }

    @Override
    public void onTransactionFailure(String txnGroup) {
        target.onTransactionFailure(txnGroup);
    }
}
