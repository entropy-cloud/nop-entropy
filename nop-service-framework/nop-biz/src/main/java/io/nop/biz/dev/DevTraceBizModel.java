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
 * <p>getTrace 完整 span 树还原归 WI15 部署面（设计 §8 裁定）；slowSpans 独立排序动作
 * 由 spanSummaries 客户端排序等价承载。</p>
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
}
