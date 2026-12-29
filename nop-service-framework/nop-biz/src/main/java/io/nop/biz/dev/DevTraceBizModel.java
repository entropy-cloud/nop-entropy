/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.dev;

import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.errorstats.ErrorStats;
import io.nop.api.core.errorstats.ErrorStatsRegistryProvider;
import io.nop.api.core.errorstats.TraceIdIndexEntry;
import io.nop.api.core.errorstats.TraceIdIndexProvider;
import io.nop.observability.trace.SpanSummaryBuffer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * observability WI13（Plan 2630）：诊断查询面（DevTrace）——errorStats/findTraces/
 * spanSummaries 三查询动作（admin 权限，范式同 DevStat）。仅读内存缓冲；无数据时返回空。
 *
 * <p>R1.3（Plan 2712）：新增 {@link #getTrace(String, Integer)} 按 traceId 还原 span 集合
 * （含 traceId/spanId/parentSpanId 父子关系、耗时、错误与 bizObject/bizMethod 业务属性）；
 * 未命中时返回 found=false 与明确 unavailableReason（采样未入缓冲或环形容量覆盖）。
 * slowSpans 独立排序动作仍由 spanSummaries 客户端排序等价承载（Plan 2630 裁定）。</p>
 */
@Locale("zh-CN")
@BizModel("DevTrace")
public class DevTraceBizModel {

    @BizQuery
    @Auth(roles = "admin")
    @Description("errorCode 聚合统计快照")
    public List<Map<String, Object>> errorStats() {
        List<Map<String, Object>> ret = new ArrayList<>();
        ErrorStatsRegistryProvider.instance().snapshot().forEach((code, stats) -> {
            Map<String, Object> item = new java.util.HashMap<>();
            item.put("errorCode", code);
            item.put("count", stats.getCount());
            item.put("firstSeq", stats.getFirstSeq());
            item.put("lastSeq", stats.getLastSeq());
            item.put("firstAt", stats.getFirstAt());
            item.put("lastAt", stats.getLastAt());
            item.put("lastParams", stats.getLastParams());
            ret.add(item);
        });
        return ret;
    }

    @BizQuery
    @Auth(roles = "admin")
    @Description("按 errorCode 反查 trace 条目（最新优先）")
    public List<TraceIdIndexEntry> findTraces(
            @Name("errorCode") @Description("错误码") String errorCode,
            @Name("limit") @Optional @Description("最大返回条数") Integer limit) {
        int lim = limit == null ? 100 : limit;
        return TraceIdIndexProvider.instance().findByErrorCode(errorCode, lim);
    }

    @BizQuery
    @Auth(roles = "admin")
    @Description("span 摘要（最新优先，含 duration/error/moduleId/bizMethod）")
    public List<SpanSummaryBuffer.SpanSummary> spanSummaries(
            @Name("limit") @Optional @Description("最大返回条数") Integer limit) {
        int lim = limit == null ? 100 : limit;
        return SpanSummaryBuffer.instance().snapshot(lim);
    }

    @BizQuery
    @Auth(roles = "admin")
    @Description("按 traceId 还原该 trace 的 span 集合（父子关系/耗时/错误/业务属性）；未命中时 found=false 并给出原因")
    public Map<String, Object> getTrace(
            @Name("traceId") @Description("W3C/OTel traceId（32 位 hex）") String traceId,
            @Name("limit") @Optional @Description("最大返回 span 条数") Integer limit) {
        Map<String, Object> ret = new java.util.HashMap<>();
        if (traceId == null || traceId.trim().isEmpty()) {
            ret.put("found", false);
            ret.put("unavailableReason", "traceId is blank");
            return ret;
        }
        int lim = limit == null ? 500 : limit;
        List<SpanSummaryBuffer.SpanSummary> spans =
                SpanSummaryBuffer.instance().findByTraceId(traceId.trim(), lim);
        if (spans.isEmpty()) {
            ret.put("found", false);
            ret.put("unavailableReason",
                    "no spans buffered for traceId (unsampled, or evicted from the bounded ring buffer nop.span-summary.size)");
            return ret;
        }
        List<Map<String, Object>> items = new ArrayList<>(spans.size());
        for (SpanSummaryBuffer.SpanSummary s : spans) {
            Map<String, Object> item = new java.util.HashMap<>();
            item.put("traceId", s.getTraceId());
            item.put("spanId", s.getSpanId());
            item.put("parentSpanId", s.getParentSpanId());
            item.put("name", s.getName());
            item.put("durationMs", s.getDurationMs());
            item.put("error", s.isError());
            item.put("startAt", s.getStartAt());
            item.put("moduleId", s.getModuleId());
            item.put("bizObject", s.getBizObject());
            item.put("bizMethod", s.getBizMethod());
            item.put("errorCode", s.getErrorCode());
            items.add(item);
        }
        ret.put("found", true);
        ret.put("spans", items);
        return ret;
    }
}
