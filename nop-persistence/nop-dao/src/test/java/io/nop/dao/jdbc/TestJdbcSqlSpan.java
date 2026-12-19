/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.dao.jdbc;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.core.lang.sql.SQL;
import io.nop.dao.DaoConfigs;
import io.nop.observability.trace.OtelTraceFacade;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI5（Plan 2623）SQL 边界 span 验证：真实 H2 SQL 执行经单一收口点
 * `runWithConnection` 产生 span（属性/错误/开关）；teardown 回 no-op 防同 JVM 污染。
 */
public class TestJdbcSqlSpan extends JdbcTestCase {

    static final class InMemoryExporter implements SpanExporter {
        final List<SpanData> spans = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableResultCode export(Collection<SpanData> batch) {
            spans.addAll(batch);
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode flush() {
            return CompletableResultCode.ofSuccess();
        }

        @Override
        public CompletableResultCode shutdown() {
            return CompletableResultCode.ofSuccess();
        }
    }

    private OtelTraceFacade registerFacade(InMemoryExporter exporter) {
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        OtelTraceFacade facade = OtelTraceFacade.forTesting(sdk);
        TraceFacadeProvider.registerInstance(null);
        TraceFacadeProvider.registerInstance(facade);
        return facade;
    }

    @AfterEach
    void resetProviderAndConfig() {
        TraceFacadeProvider.registerInstance(null);
        AppConfig.getConfigProvider().updateConfigValue(DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED, null);
    }

    /**
     * (a) 真实 H2 SQL：span 导出含 db.statement/db.querySpace，span 名 = 执行点 title。
     */
    @Test
    public void testRealSqlSpansExported() {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        jdbc().executeUpdate(new SQL("create table test_sql_span_tmp(id int)"));
        jdbc().executeUpdate(new SQL("insert into test_sql_span_tmp values (1)"));
        jdbc().findAll(new SQL("select id from test_sql_span_tmp"));

        assertTrue(exporter.spans.size() >= 3);
        boolean hasQuery = false;
        for (SpanData s : exporter.spans) {
            if (s.getName().equals("jdbc.executeQuery")) {
                hasQuery = true;
                assertNotNull(s.getAttributes().get(stringKey("db.statement")));
                assertEquals("default", s.getAttributes().get(stringKey("db.querySpace")));
            }
        }
        assertTrue(hasQuery, "必须捕获 executeQuery span");
    }

    /**
     * (b) SQL 异常 → recordError + span 仍结束（导出）+ 异常透传。
     */
    @Test
    public void testErrorPathRecordsAndEndsSpan() {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        assertThrows(Exception.class, () -> jdbc().executeUpdate(
                new SQL("update not_exist_table set x=1")));

        assertEquals(1, exporter.spans.size());
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR,
                exporter.spans.get(0).getStatus().getStatusCode());
    }

    /**
     * (c) 开关关闭 → 零 span（关闭路径无门面调用）。
     */
    @Test
    public void testDisabledSwitchProducesNoSpan() {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);
        AppConfig.getConfigProvider().updateConfigValue(DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED, false);
        try {
            jdbc().executeUpdate(new SQL("create table test_sql_span_tmp2(id int)"));
            jdbc().findAll(new SQL("select id from test_sql_span_tmp2"));
        } finally {
            AppConfig.getConfigProvider().updateConfigValue(DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED, null);
        }
        assertEquals(0, exporter.spans.size());
    }

    /**
     * (e) sql=null 的元数据探查调用（existsTable 走 sql=null 路径）：不 NPE、span 名 = title。
     * 通过 jdbc().runWithConnection 公共入口直接验证 null-SQL 分支。
     */
    @Test
    public void testNullSqlMetadataPathNoNpe() {
        InMemoryExporter exporter = new InMemoryExporter();
        registerFacade(exporter);

        // 公共入口 runWithConnection(SQL=null)：span 建立但无 db.statement 属性
        Integer result = jdbc().runWithConnection(null, conn -> 42);
        assertEquals(42, result);
        assertEquals(1, exporter.spans.size());
        assertEquals("jdbc.runWithConnection", exporter.spans.get(0).getName());
    }

    /**
     * (d) no-op 门面：行为与现状一致（SQL 执行正常、无跨测试污染）。
     */
    @Test
    public void testNoopFacadeUnchanged() {
        TraceFacadeProvider.registerInstance(null);
        assertSame(NoopTraceFacade.INSTANCE, TraceFacadeProvider.instance());
        jdbc().executeUpdate(new SQL("create table test_sql_span_tmp3(id int)"));
        jdbc().executeUpdate(new SQL("insert into test_sql_span_tmp3 values (3)"));
        TraceFacadeProvider.registerInstance(null);
    }

}
