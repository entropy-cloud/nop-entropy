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

    /**
     * 解除开启线程的 scope 绑定（恢复开启线程进入前的局部 trace 状态），但不结束 span。
     * plan 2646 T-1（线程一致性守卫）：异步调用面在请求线程同步段结束、返回
     * CompletionStage 之前调用本方法；随后完成回调中的 {@link #close()} 只结束 span，
     * 不再触碰任何线程的 ThreadLocal/OTel Context（消除「开启线程 ≠ 关闭线程」缺陷面）。
     *
     * <p>契约：必须在开启本 scope 的线程上调用；重复调用安全（幂等）；detach 后
     * {@link #close()} 仍必须结束 span（只补 span 结束语义）。默认实现等价于
     * {@link #close()}（同步场景安全退化）。</p>
     */
    default void detach() {
        close();
    }
}
