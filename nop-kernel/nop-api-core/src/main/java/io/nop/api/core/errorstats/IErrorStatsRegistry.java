/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import java.util.Map;

/**
 * 错误统计注册表（observability WI11，Plan 2628；设计 §7）。
 *
 * <p>键 = errorCode，聚合计数（count/firstSeq/lastSeq/firstAt/lastAt/lastParams）。
 * traceId 索引归 WI12（避免双写）。诊断数据不入业务 ORM。</p>
 */
public interface IErrorStatsRegistry {
    /**
     * 记录一次错误发生。
     *
     * @param errorCode 错误码（非 null，null 快速失败）
     * @param seq       错误序号（NopException.seq）
     * @param params    错误参数快照（调用方负责拷贝；可为 null）
     * @return 是否应打印（限流关闭时恒 true；限流启用且超阈值时 false —— 只抑制打印，不抑制统计）
     */
    boolean record(String errorCode, long seq, Map<String, Object> params);

    /**
     * @return 聚合统计不可变快照（code → stats）。
     */
    Map<String, ? extends ErrorStats> snapshot();

    /**
     * 清零（测试/运维面）。
     */
    void reset();
}
