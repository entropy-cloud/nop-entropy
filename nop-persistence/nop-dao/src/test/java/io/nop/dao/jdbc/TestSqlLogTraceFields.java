/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.dao.jdbc;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.DaoConfigs;
import io.nop.observability.trace.OtelTraceFacade;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI8（Plan 2626）：`nop.jdbc.run` 结构化日志 trace 字段验证——
 * 消息尾部含非空 traceId=/spanId=，且与门面取值一致（请求作用域内）。
 */
public class TestSqlLogTraceFields extends JdbcTestCase {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger sqlLog = (Logger) LoggerFactory.getLogger("io.nop.dao.sql");

    private void attach() {
        appender.list.clear();
        appender.start();
        sqlLog.addAppender(appender);
    }

    private void detach() {
        sqlLog.detachAppender(appender);
    }

    private List<ILoggingEvent> runSqlCaptureLog(String sqlText) {
        try {
            jdbc().executeUpdate(new SQL(sqlText));
        } catch (Exception e) {
            // 允许失败 SQL（错误路同样记录日志）
        }
        List<ILoggingEvent> ret = new ArrayList<>();
        for (ILoggingEvent e : appender.list)
            if (e.getLevel() == Level.INFO && e.getMessage().toString().startsWith("nop.jdbc.run"))
                ret.add(e);
        return ret;
    }

    @AfterEach
    void resetProvider() {
        AppConfig.getConfigProvider().updateConfigValue(DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED, null);
        TraceFacadeProvider.registerInstance(null);
    }

    /**
     * OTel 门面：请求作用域内的 SQL 日志尾部含非空 traceId=/spanId=，与门面取值一致。
     */
    @Test
    public void testTraceFieldsFromOtelFacade() {
        SdkTracerProvider provider = SdkTracerProvider.builder().build();
        OtelTraceFacade facade = OtelTraceFacade.forTesting(
                OpenTelemetrySdk.builder().setTracerProvider(provider).build());
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        AppConfig.getConfigProvider().updateConfigValue(DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED, false);
        attach();
        try (TraceScope ignored = facade.startSpan("request")) {
            String expectedTraceId = facade.currentTraceId();
            String expectedSpanId = facade.currentSpanId();

            List<ILoggingEvent> logs = runSqlCaptureLog("create table test_trace_fields_tmp(id int)");
            assertTrue(!logs.isEmpty(), "nop.jdbc.run 日志必须存在");
            String formatted = logs.get(0).getFormattedMessage();
            assertTrue(formatted.contains("traceId=" + expectedTraceId),
                    "expectedTraceId=" + expectedTraceId + ", message=" + formatted);
            assertTrue(formatted.contains("spanId=" + expectedSpanId),
                    "expectedSpanId=" + expectedSpanId + ", message=" + formatted);
        }
    }

    /**
     * no-op 门面：traceId/spanId 为局部生成器值（请求作用域内非空）——增强面。
     */
    @Test
    public void testTraceFieldsFromNoopFacade() {
        TraceFacadeProvider.registerInstance(null);
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());

        AppConfig.getConfigProvider().updateConfigValue(DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED, false);
        attach();
        try (TraceScope ignored = NoopTraceFacade.INSTANCE.startSpan("probe")) {
            String expectedTraceId = NoopTraceFacade.INSTANCE.currentTraceId();
            String expectedSpanId = NoopTraceFacade.INSTANCE.currentSpanId();

            List<ILoggingEvent> logs = runSqlCaptureLog("create table test_trace_fields_tmp2(id int)");
            assertTrue(!logs.isEmpty());
            String formatted = logs.get(0).getFormattedMessage();
            assertTrue(formatted.contains("traceId=" + expectedTraceId),
                    "expectedTraceId=" + expectedTraceId + ", message=" + formatted);
            assertTrue(formatted.contains("spanId=" + expectedSpanId),
                    "expectedSpanId=" + expectedSpanId + ", message=" + formatted);
        }
    }

    @Test
    public void testRequestIdFromCurrentContext() {
        SdkTracerProvider provider = SdkTracerProvider.builder().build();
        OtelTraceFacade facade = OtelTraceFacade.forTesting(
                OpenTelemetrySdk.builder().setTracerProvider(provider).build());
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);

        IContext ctx = ContextProvider.newContext();
        ctx.setRequestId("req-sql");
        attach();
        try (TraceScope ignored = facade.startSpan("request")) {
            List<ILoggingEvent> logs = runSqlCaptureLog("create table test_request_id_sql_tmp(id int)");
            assertTrue(!logs.isEmpty());
            String formatted = logs.get(0).getFormattedMessage();
            assertTrue(formatted.contains("requestId=req-sql"), formatted);
        } finally {
            ctx.close();
            ContextProvider.instance().detachContext();
        }
    }

    private static void assertSame(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertSame(expected, actual);
    }
}
