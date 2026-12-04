/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.beans.LongRangeBean;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.metrics.IDaoMetrics;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SQL 轨迹 + 旁路对账装饰器（plan 2598 Phase 3）：委托既有 {@link IDaoMetrics}，
 * 录制活跃时把脱敏 SQL 轨迹记入当前录制会话；ORM 层无对应变更帧的 JDBC 写/读
 * 登记为 {@code raw-jdbc-write} / {@code raw-jdbc-read} {@code captureGaps}。
 *
 * <p><b>装配状态（plan 2598 Phase 1 接线完成后）</b>：经 recorder-defaults.beans.xml
 * 以 {@code ioc:allow-override="true"} 覆盖 Phase 1 引入的 {@code nopDaoMetricsChain}
 * 装配（nop.devtools.recorder.enabled 门控，未启用时保持缺省 DelegatingDaoMetrics
 * 直连 nopDaoMetrics，行为零变化）。{@code IDaoMetrics.onQueryCacheHit} 默认方法
 * 已由 Phase 1 落地，本类覆写并登记 {@code query-cache-hit} 轨迹条目。
 *
 * <p>防御性隔离：轨迹采集任何故障不影响指标统计本身的正确性与业务执行。
 */
public class RecordingDaoMetricsWrapper implements IDaoMetrics {
    private final IDaoMetrics delegate;
    private final RecordingSessionManager sessionManager;

    public RecordingDaoMetricsWrapper(IDaoMetrics delegate, RecordingSessionManager sessionManager) {
        this.delegate = delegate;
        this.sessionManager = sessionManager;
    }

    public IDaoMetrics delegate() {
        return delegate;
    }

    @Override
    public void onObtainConnection() {
        delegate.onObtainConnection();
    }

    @Override
    public Object beginQuery(SQL sql, LongRangeBean range) {
        return delegate.beginQuery(sql, range);
    }

    @Override
    public void endQuery(SQL sql, Object meter, long readCount, Exception error) {
        delegate.endQuery(sql, meter, readCount, error);
        try {
            if (sql != null)
                recordSql(sql, "query", readCount, error, "raw-jdbc-read");
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public Object beginExecuteUpdate(SQL sql) {
        return delegate.beginExecuteUpdate(sql);
    }

    @Override
    public void endExecuteUpdate(SQL sql, Object meter, long updateCount, Exception error) {
        delegate.endExecuteUpdate(sql, meter, updateCount, error);
        try {
            if (sql != null)
                recordSql(sql, "update", updateCount, error, "raw-jdbc-write");
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public Object beginBatchUpdate(String sql) {
        return delegate.beginBatchUpdate(sql);
    }

    @Override
    public void endBatchUpdate(String sql, Object meter, long batchCount, Exception error) {
        delegate.endBatchUpdate(sql, meter, batchCount, error);
        try {
            if (sql != null)
                recordSqlText(sql, "batch-update", batchCount, error, "raw-jdbc-write");
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void onQueryCacheHit(SQL sql, LongRangeBean range, long rowCount) {
        delegate.onQueryCacheHit(sql, range, rowCount);
        try {
            if (sql != null) {
                RecordingContext recording = RecordingSlots.currentRecordingContext();
                if (recording == null)
                    return;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("kind", "query-cache-hit");
                entry.put("recordingSessionId", recording.recordingSessionId());
                entry.put("serverSeq", recording.session().nextServerSeq());
                entry.put("sql", mask(sql.getFormattedText()));
                entry.put("rowCount", rowCount);
                recording.append(entry);
            }
        } catch (Throwable e) {
            // 防御性隔离
        }
    }

    @Override
    public void onTransactionOpen(String txnGroup) {
        delegate.onTransactionOpen(txnGroup);
    }

    @Override
    public void onTransactionSuccess(String txnGroup) {
        delegate.onTransactionSuccess(txnGroup);
    }

    @Override
    public void onTransactionFailure(String txnGroup) {
        delegate.onTransactionFailure(txnGroup);
    }

    private void recordSql(SQL sql, String op, long rowCount, Exception error, String gapKind) {
        recordSqlText(sql.getFormattedText(), op, rowCount, error, gapKind, sql.getQuerySpace());
    }

    private void recordSqlText(String text, String op, long rowCount, Exception error, String gapKind) {
        recordSqlText(text, op, rowCount, error, gapKind, null);
    }

    private void recordSqlText(String text, String op, long rowCount, Exception error, String gapKind,
                               String querySpace) {
        RecordingContext recording = RecordingSlots.currentRecordingContext();
        if (recording == null)
            return;

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("kind", "sql-trace");
        entry.put("recordingSessionId", recording.recordingSessionId());
        entry.put("serverSeq", recording.session().nextServerSeq());
        entry.put("op", op);
        entry.put("sql", mask(text));
        entry.put("rowCount", rowCount);
        entry.put("error", error == null ? null : error.getMessage());
        if (querySpace != null)
            entry.put("querySpace", querySpace);
        recording.append(entry);

        // 旁路对账：本请求无任何 ORM 变更/读取帧时登记 captureGap（FT3.6，plan 2605：
        // gap 加性扩 requestId/tableHint 归属字段；read 与 write 双侧对称）
        boolean hasOrmFrames = recording.attribute(RecordingOrmCollector.ATTR_TXN_BUFFERS) != null
                && !recording.attribute(RecordingOrmCollector.ATTR_TXN_BUFFERS).isEmpty();
        boolean rawWrite = "raw-jdbc-write".equals(gapKind);
        boolean rawRead = "raw-jdbc-read".equals(gapKind);
        if ((rawWrite || rawRead) && !hasOrmFrames) {
            Map<String, Object> gap = new LinkedHashMap<>();
            gap.put("kind", "capture-gap");
            gap.put("recordingSessionId", recording.recordingSessionId());
            gap.put("gap", gapKind);
            gap.put("sql", mask(text));
            gap.put("requestId", recording.requestId());
            gap.put("tableHint", querySpace);
            recording.append(gap);
        }
    }

    /** 轻量脱敏：截断长 SQL；字面量级脱敏策略由 Phase 4 导出器统一执行。 */
    static String mask(String text) {
        if (text == null)
            return null;
        String trimmed = text.trim();
        return trimmed.length() > 2000 ? trimmed.substring(0, 2000) + "...(truncated)" : trimmed;
    }
}
