/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.testing.trace.TestSpanData;
import io.opentelemetry.sdk.trace.data.StatusData;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2651 Phase 2（F-04）红→绿：export 从 span 属性抽取摘要字段必须取裸字符串值。
 * 修复前 {@code String.valueOf(AttributeValue)} 产出 {@code ValueString{value=...}}
 * 包装前缀 → moduleId/bizMethod 失真 → 红。
 */
public class TestSpanSummaryBuffer {

    private static SpanData spanData(Attributes attributes, StatusCode status) {
        return TestSpanData.builder()
                .setName("demo-op")
                .setKind(SpanKind.INTERNAL)
                .setSpanContext(SpanContext.create(
                        "0102030405060708090a0b0c0d0e0f10", "0102030405060708",
                        TraceFlags.getSampled(), TraceState.getDefault()))
                .setParentSpanContext(io.opentelemetry.api.trace.SpanContext.getInvalid())
                .setResource(Resource.getDefault())
                .setInstrumentationScopeInfo(InstrumentationScopeInfo.empty())
                .setEvents(List.of())
                .setLinks(List.of())
                .setStartEpochNanos(1_000_000_000L)
                .setEndEpochNanos(3_000_000_000L)
                .setAttributes(attributes)
                .setStatus(StatusData.create(status, "desc"))
                .setHasEnded(true)
                .build();
    }

    @Test
    public void testExportStoresRawAttributeValues() {
        SpanSummaryBuffer buffer = new SpanSummaryBuffer(8);
        Attributes attributes = Attributes.builder()
                .put("moduleId", "demo-mod")
                .put("bizMethod", "demoMethod")
                .put("errorCode", "ERR_DEMO")
                .build();
        buffer.export(List.of(spanData(attributes, StatusCode.OK)));

        assertEquals(1, buffer.size());
        SpanSummaryBuffer.SpanSummary summary = buffer.snapshot(1).get(0);
        assertEquals("demo-mod", summary.getModuleId(), "moduleId 必须为裸值（无 ValueString{} 前缀）");
        assertEquals("demoMethod", summary.getBizMethod(), "bizMethod 必须为裸值");
        assertEquals("demo-op", summary.getName());
        assertEquals(2000L, summary.getDurationMs());
        assertTrue(!summary.isError());
    }

    @Test
    public void testErrorStatusRecorded() {
        SpanSummaryBuffer buffer = new SpanSummaryBuffer(8);
        buffer.export(List.of(spanData(Attributes.empty(), StatusCode.ERROR)));
        SpanSummaryBuffer.SpanSummary summary = buffer.snapshot(1).get(0);
        assertTrue(summary.isError());
    }

    // ---- R1.3（plan 2712）：id 字段填充、bizObject 抽取、findByTraceId ----

    @Test
    public void testExportStoresIdsAndBizObject() {
        SpanSummaryBuffer buffer = new SpanSummaryBuffer(8);
        Attributes attributes = Attributes.builder()
                .put("bizObject", "ErpMdPartner")
                .put("bizMethod", "ErpMdPartner__save")
                .put("moduleId", "ErpMdPartner")
                .build();
        buffer.export(List.of(spanData(attributes, StatusCode.OK)));

        SpanSummaryBuffer.SpanSummary s = buffer.snapshot(1).get(0);
        assertEquals("0102030405060708090a0b0c0d0e0f10", s.getTraceId());
        assertEquals("0102030405060708", s.getSpanId());
        assertEquals("0000000000000000", s.getParentSpanId(), "根 span 如实存 OTel invalid parent 的全零 spanId");
        assertEquals("ErpMdPartner", s.getBizObject());
    }

    @Test
    public void testFindByTraceIdFiltersAndSorts() {
        SpanSummaryBuffer buffer = new SpanSummaryBuffer(16);
        buffer.record(new SpanSummaryBuffer.SpanSummary("a", 1, false, null, null, 300,
                "trace-A", "span-a1", "", null, null));
        buffer.record(new SpanSummaryBuffer.SpanSummary("b", 1, false, null, null, 100,
                "trace-B", "span-b1", "", null, null));
        buffer.record(new SpanSummaryBuffer.SpanSummary("c", 1, false, null, null, 200,
                "trace-A", "span-a2", "span-a1", null, null));

        List<SpanSummaryBuffer.SpanSummary> hits = buffer.findByTraceId("trace-A", 10);
        assertEquals(2, hits.size());
        assertEquals("c", hits.get(0).getName(), "按 startAt 升序");
        assertEquals("a", hits.get(1).getName());
        assertEquals("span-a1", hits.get(0).getParentSpanId());
        assertTrue(buffer.findByTraceId("trace-missing", 10).isEmpty());
        assertTrue(buffer.findByTraceId(null, 10).isEmpty());
        assertTrue(buffer.findByTraceId("", 10).isEmpty());
        assertEquals(1, buffer.findByTraceId("trace-A", 1).size(), "limit 生效");
    }

    @Test
    public void testRingOverwriteRemovesOldTrace() {
        SpanSummaryBuffer buffer = new SpanSummaryBuffer(2);
        buffer.record(new SpanSummaryBuffer.SpanSummary("old", 1, false, null, null, 1,
                "trace-OLD", "s1", "", null, null));
        buffer.record(new SpanSummaryBuffer.SpanSummary("n1", 1, false, null, null, 2,
                "trace-NEW", "s2", "", null, null));
        buffer.record(new SpanSummaryBuffer.SpanSummary("n2", 1, false, null, null, 3,
                "trace-NEW", "s3", "s2", null, null));

        assertTrue(buffer.findByTraceId("trace-OLD", 10).isEmpty(), "环形覆盖后旧 trace 不可查");
        assertEquals(2, buffer.findByTraceId("trace-NEW", 10).size());
    }

    @Test
    public void testLegacyConstructorStillWorks() {
        SpanSummaryBuffer.SpanSummary s = new SpanSummaryBuffer.SpanSummary("op", 5, false, "mod", "m", 1);
        assertEquals("op", s.getName());
        assertEquals(null, s.getTraceId());
        assertEquals(null, s.getBizObject());
    }
}
