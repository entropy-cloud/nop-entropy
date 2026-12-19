/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.errorstats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * errorCode→traceId 有界环形索引条目（observability WI12，Plan 2629）。
 *
 * @param errorCode  错误码
 * @param traceId    打印时上下文 traceId（无 trace 错误为 null）
 * @param spanId     spanId（可为 null）
 * @param timestamp  打印时刻（展示用，不作排序依据）
 * @param exceptionSeq NopException.seq（展示字段）
 * @param indexSeq   环形索引本地单调写序号（「最新」排序依据）
 */
public record TraceIdIndexEntry(String errorCode, String traceId, String spanId,
                                long timestamp, long exceptionSeq, long indexSeq) {
}
