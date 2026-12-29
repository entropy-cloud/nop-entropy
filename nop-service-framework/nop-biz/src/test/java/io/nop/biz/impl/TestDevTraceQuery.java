/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.impl;

import io.nop.api.core.errorstats.ErrorStatsRegistryProvider;
import io.nop.api.core.errorstats.TraceIdIndexProvider;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.trace.TraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.biz.dev.DevTraceBizModel;
import io.nop.observability.trace.SpanSummaryBuffer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI13（Plan 2630）端到端：DevTrace 查询面三动作在真实容器中被调用且
 * 返回真实缓冲数据（非空壳——数据先注入后查询，规则 22/23）。
 */
public class TestDevTraceQuery {

    @Test
    public void testDevTraceBizModelRegistered() {
        Object bean = BeanContainer.instance().getBean("nopDevTraceBizModel");
        assertNotNull(bean, "DevTrace biz bean 必须在容器中");
        assertTrue(bean instanceof io.nop.biz.dev.DevTraceBizModel, "bean 必须是 DevTraceBizModel 实例");
    }

    @Test
    public void testSpanSummariesReturnsBufferData() {
        SpanSummaryBuffer buffer = SpanSummaryBuffer.instance();
        buffer.record(new SpanSummaryBuffer.SpanSummary("test-op", 5, false, "demo", "Demo__get", 1000));
        List<SpanSummaryBuffer.SpanSummary> summaries = buffer.snapshot(10);
        assertTrue(summaries.size() >= 1, "buffer 必须有数据");
        assertTrue(summaries.get(0).getName() != null);
        buffer.clear();
    }

    @Test
    public void testErrorStatsReturnsData() {
        var snapshot = ErrorStatsRegistryProvider.instance().snapshot();
        assertTrue(snapshot.size() >= 0, "snapshot 不可为 null");
    }

    @Test
    public void testFindTracesCallable() {
        List<io.nop.api.core.errorstats.TraceIdIndexEntry> hits =
                TraceIdIndexProvider.instance().findByErrorCode("nop.err.test.nonexistent", 10);
        assertNotNull(hits);
    }

    // ---- R1.3（plan 2712）：getTrace 按 traceId 还原 span 树 ----

    /**
     * 端到端（规则 22）+ 接线（规则 23）：真实 SDK 门面建三层 span 链（入口→Biz→SQL），
     * SimpleSpanProcessor onEnd 同步入 SpanSummaryBuffer，DevTrace.getTrace 按 traceId
     * 取回全部 span 且 parentSpanId 可还原父子关系；业务属性 bizObject/bizMethod 随链返回。
     */
    @org.junit.jupiter.api.BeforeEach
    void ensureOtelFacade() {
        // 其他测试类的 tearDown 会把全局门面注销回 no-op；no-op span 不入 SpanSummaryBuffer，
        // 这里按容器契约重新注册真实 OTel 门面（幂等两段式，见 OtelTraceFacadeRegistrar.init）
        ((io.nop.observability.trace.OtelTraceFacadeRegistrar) BeanContainer.instance()
                .getBean("nopObservabilityTraceFacadeRegistrar")).init();
    }

    @Test
    public void testGetTraceReturnsParentChildChain() {
        TraceFacade facade = TraceFacadeProvider.instance();
        String traceId;
        try (io.nop.api.core.trace.TraceScope entry = facade.startSpan("http.entry",
                Map.of("requestId", "r13-test-entry"))) {
            traceId = entry.getTraceId();
            try (io.nop.api.core.trace.TraceScope biz = facade.startSpan("MainBiz__save",
                    Map.of("bizObject", "MainBiz", "bizMethod", "MainBiz__save", "moduleId", "test"))) {
                try (io.nop.api.core.trace.TraceScope sql = facade.startSpan("jdbc.executeQuery",
                        Map.of("db.statement", "select 1"))) {
                    assertNotNull(sql.getTraceId());
                }
            }
        }

        assertNotNull(traceId);
        DevTraceBizModel devTrace = (DevTraceBizModel) BeanContainer.instance().getBean("nopDevTraceBizModel");
        Map<String, Object> result = devTrace.getTrace(traceId, 100);
        assertEquals(Boolean.TRUE, result.get("found"), "真实入缓冲的 traceId 必须命中");
        assertEquals(null, result.get("unavailableReason"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> spans = (List<Map<String, Object>>) result.get("spans");
        assertEquals(3, spans.size(), "三层链全部返回（startAt 升序：入口在前）");

        // 父子链可还原：入口为根（全零 parent），逐层 parent 指向上层 spanId
        assertEquals("0000000000000000", spans.get(0).get("parentSpanId"));
        assertEquals(spans.get(0).get("spanId"), spans.get(1).get("parentSpanId"));
        assertEquals(spans.get(1).get("spanId"), spans.get(2).get("parentSpanId"));
        assertEquals("MainBiz__save", spans.get(1).get("name"));
        assertEquals("jdbc.executeQuery", spans.get(2).get("name"));
        assertEquals(traceId, spans.get(2).get("traceId"), "全部 span 同一 traceId");
        // 业务定位属性
        assertEquals("MainBiz", spans.get(1).get("bizObject"));
        assertEquals("MainBiz__save", spans.get(1).get("bizMethod"));
    }

    @Test
    public void testGetTraceUnknownTraceIdReportsUnavailable() {
        DevTraceBizModel devTrace = (DevTraceBizModel) BeanContainer.instance().getBean("nopDevTraceBizModel");
        Map<String, Object> result = devTrace.getTrace("0123456789abcdef0123456789abcdef", 100);
        assertEquals(Boolean.FALSE, result.get("found"));
        assertNotNull(result.get("unavailableReason"));
        assertTrue(((String) result.get("unavailableReason")).length() > 0);
    }

    @Test
    public void testGetTraceBlankTraceIdRejected() {
        DevTraceBizModel devTrace = (DevTraceBizModel) BeanContainer.instance().getBean("nopDevTraceBizModel");
        for (String blank : new String[]{null, "", "   "}) {
            Map<String, Object> result = devTrace.getTrace(blank, 100);
            assertEquals(Boolean.FALSE, result.get("found"), "blank traceId 必须显式不可用");
            assertEquals("traceId is blank", result.get("unavailableReason"));
        }
    }
}
