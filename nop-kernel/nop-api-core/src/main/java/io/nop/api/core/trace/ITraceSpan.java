/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import java.util.Map;

/**
 * 内部 trace 门面的 span 只读视图与生命周期标注接口。
 *
 * <p>本接口是平台内部门面契约（见 ai-dev/design/nop-api-core/trace-observability-design.md §3.2），
 * 核心模块只依赖此门面，不允许出现 OpenTelemetry import。no-op 实现的每个方法均为
 * <b>有意的 no-op 语义</b>（契约的一部分），不是未实现占位。</p>
 */
public interface ITraceSpan {
    /**
     * @return span 名称。no-op 实现返回常量 {@code "noop"}。
     */
    String getName();

    /**
     * @return 所属 traceId；无活动 trace 时返回 null。
     */
    String getTraceId();

    /**
     * @return 本 span 的 spanId；no-op 实现返回当前线程的局部 spanId（无活动 span 时为 null）。
     */
    String getSpanId();

    /**
     * @return span 属性只读视图。no-op 实现返回空 Map。
     */
    Map<String, Object> getAttributes();

    /**
     * 设置 span 属性。no-op 实现忽略属性并返回自身（共享无状态单例）。
     *
     * @return 当前 span，便于链式调用
     */
    ITraceSpan setAttribute(String name, Object value);

    /**
     * 标注本 span 发生错误。no-op 实现忽略。
     */
    void recordError(Throwable error);

    /**
     * 结束 span。重复调用必须是安全的。no-op 实现忽略。
     */
    void end();
}
