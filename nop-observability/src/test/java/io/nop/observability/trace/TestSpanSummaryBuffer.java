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
}
