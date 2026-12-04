/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.recorder;

import io.nop.api.core.beans.LongRangeBean;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.metrics.IDaoMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static io.nop.devtools.recorder.RecordingConstants.ATTR_RECORDING_CONTEXT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RecordingVarCollector} 属性槽隔离收集 与 {@link RecordingDaoMetricsWrapper}
 * SQL 轨迹 + 旁路对账登记（plan 2598 Phase 3，装配接线 deferred，见类注释）。
 */
class TestRecordingVarCollector {
    private RecordingSessionManager manager = new RecordingSessionManager();
    private IContext ctx;

    @BeforeEach
    void setUp() {
        ctx = ContextProvider.newContext(true);
    }

    @AfterEach
    void tearDown() {
        // 恢复全局 VarCollector 实例，避免污染其他测试
        VarCollectorHolder.reset();
        if (ctx != null)
            ctx.close();
        manager.shutdown();
    }

    private LiveRecordingSession attachSession(String userId) {
        LiveRecordingSession session = manager.create("gw-1", userId);
        ctx.setAttribute(ATTR_RECORDING_CONTEXT, new RecordingContext(session));
        ctx.setUserId(userId);
        return session;
    }

    private List<Map<String, Object>> kinds(LiveRecordingSession session, String kind) {
        return session.entriesSnapshot().stream()
                .filter(e -> kind.equals(e.get("kind"))).toList();
    }

    @Test
    void varCollectorIsolatedByRecordingContextSlot() {
        RecordingVarCollector collector = new RecordingVarCollector(manager);
        collector.install();

        // 非录制线程：空实现，无全局副作用
        collector.collectVar("outVar", 1);

        LiveRecordingSession session = attachSession("u1");
        collector.collectVar("genId", 42);
        collector.collectVar("nameProp", "user", "userName");

        List<Map<String, Object>> vars = kinds(session, "var");
        assertEquals(2, vars.size());
        assertEquals("genId", vars.get(0).get("name"));
        assertEquals("42", vars.get(0).get("value"));
        assertEquals("nameProp", vars.get(1).get("name"));
        assertEquals("userName", vars.get(1).get("propName"));
        assertEquals("user", vars.get(1).get("value"));

        // install/restore 生命周期：恢复先前实例
        collector.restore();
        assertSame(VarCollectorHolder.original(), io.nop.core.unittest.VarCollector.instance());
    }

    @Test
    void varCollectorFailureIsIsolated() {
        RecordingVarCollector collector = new RecordingVarCollector(manager);
        collector.install();
        LiveRecordingSession session = attachSession("u1");
        manager.stop(session.recordingSessionId());
        // 封存会话 append 抛状态机异常——collectVar 必须静默隔离
        collector.collectVar("v", 1);
    }

    // ==================== RecordingDaoMetricsWrapper ====================

    static class CountingMetrics implements IDaoMetrics {
        final AtomicInteger queries = new AtomicInteger();
        final AtomicInteger updates = new AtomicInteger();

        @Override
        public void onObtainConnection() {
        }

        @Override
        public Object beginQuery(SQL sql, LongRangeBean range) {
            return new Object();
        }

        @Override
        public void endQuery(SQL sql, Object meter, long readCount, Exception error) {
            queries.incrementAndGet();
        }

        @Override
        public Object beginExecuteUpdate(SQL sql) {
            return new Object();
        }

        @Override
        public void endExecuteUpdate(SQL sql, Object meter, long updateCount, Exception error) {
            updates.incrementAndGet();
        }

        @Override
        public Object beginBatchUpdate(String sql) {
            return new Object();
        }

        @Override
        public void endBatchUpdate(String sql, Object meter, long batchCount, Exception error) {
        }

        @Override
        public void onTransactionOpen(String txnGroup) {
        }

        @Override
        public void onTransactionSuccess(String txnGroup) {
        }

        @Override
        public void onTransactionFailure(String txnGroup) {
        }
    }

    private SQL sql(String text) {
        return new SQL(text);
    }

    @Test
    void metricsWrapperDelegatesAndTracesSql() {
        LiveRecordingSession session = attachSession("u1");
        CountingMetrics delegate = new CountingMetrics();
        RecordingDaoMetricsWrapper wrapper = new RecordingDaoMetricsWrapper(delegate, manager);

        Object meter = wrapper.beginQuery(sql("select * from sys_user where id = 1"), new LongRangeBean(0, 100));
        wrapper.endQuery(sql("select * from sys_user where id = 1"), meter, 1, null);
        wrapper.beginExecuteUpdate(sql("update sys_user set name = 'a' where id = 1"));
        wrapper.endExecuteUpdate(sql("update sys_user set name = 'a' where id = 1"), meter, 1, null);

        // 委托行为零变化
        assertEquals(1, delegate.queries.get());
        assertEquals(1, delegate.updates.get());

        assertEquals(2, kinds(session, "sql-trace").size());
    }

    @Test
    void rawJdbcWriteWithoutOrmFramesRegistersCaptureGap() {
        LiveRecordingSession session = attachSession("u1");
        CountingMetrics delegate = new CountingMetrics();
        RecordingDaoMetricsWrapper wrapper = new RecordingDaoMetricsWrapper(delegate, manager);

        Object meter = wrapper.beginExecuteUpdate(sql("update other_table set v = 1"));
        wrapper.endExecuteUpdate(sql("update other_table set v = 1"), meter, 1, null);

        List<Map<String, Object>> gaps = kinds(session, "capture-gap");
        assertEquals(1, gaps.size());
        assertEquals("raw-jdbc-write", gaps.get(0).get("gap"));
    }

    @Test
    void noRecordingContextDelegatesOnly() {
        CountingMetrics delegate = new CountingMetrics();
        RecordingDaoMetricsWrapper wrapper = new RecordingDaoMetricsWrapper(delegate, manager);
        Object meter = wrapper.beginQuery(sql("select 1"), new LongRangeBean(0, 100));
        wrapper.endQuery(sql("select 1"), meter, 0, null);
        assertEquals(1, delegate.queries.get());
        assertNull(manager.find("none"));
    }

    @Test
    void sqlMaskTruncatesLongText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3000; i++)
            sb.append('a');
        String masked = RecordingDaoMetricsWrapper.mask(sb.toString());
        assertTrue(masked.length() < 2100);
        assertTrue(masked.endsWith("(truncated)"));
    }

    /** 测试内局部辅助：避免全局实例泄漏到其他测试类。 */
    static class VarCollectorHolder {
        static volatile io.nop.core.unittest.VarCollector original = io.nop.core.unittest.VarCollector.instance();

        static void reset() {
            io.nop.core.unittest.VarCollector originalRef = original;
            if (originalRef != null)
                io.nop.core.unittest.VarCollector.registerInstance(originalRef);
        }

        static io.nop.core.unittest.VarCollector original() {
            return original;
        }
    }
}
