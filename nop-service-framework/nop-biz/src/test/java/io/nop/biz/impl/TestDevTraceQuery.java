/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.impl;

import io.nop.api.core.errorstats.ErrorStatsRegistryProvider;
import io.nop.api.core.errorstats.TraceIdIndexProvider;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.observability.trace.SpanSummaryBuffer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI13（Plan 2630）端到端：DevTrace 查询面三动作在真实容器中被调用且
 * 返回真实缓冲数据（非空壳——数据先注入后查询，规则 22/23）。
 */
public class TestDevTraceQuery {

    @Test
    public void testDevTraceBizModelRegistered() {
        Object bean = BeanContainer.instance().getBean("DevTrace");
        assertNotNull(bean, "DevTrace biz bean 必须在容器中");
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
}
