/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

/**
 * span 作用域：AutoCloseable，close 时结束 span 并恢复进入前的局部 trace 状态。
 *
 * <p>推荐用法：try (TraceScope scope = TraceFacadeProvider.instance().startSpan("op", null)) { ... }</p>
 */
public interface TraceScope extends AutoCloseable {
    /**
     * @return 本作用域对应的 span（不为 null）
     */
    ITraceSpan getSpan();

    /**
     * @return 本作用域的 traceId（no-op 门面下为局部生成器值，不为 null）
     */
    String getTraceId();

    /**
     * 结束 span 并恢复局部 trace 状态。重复调用必须是安全的（幂等）。
     */
    @Override
    void close();
}
