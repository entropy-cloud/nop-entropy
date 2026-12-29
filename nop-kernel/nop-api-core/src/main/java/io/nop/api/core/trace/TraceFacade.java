/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

import java.util.List;
import java.util.Map;

/**
 * 内部 trace 薄门面。核心模块只依赖此接口；OTel-backed 实现由 nop-observability（WI2）通过
 * {@code TraceFacadeProvider.registerInstance} 注入，未注入时使用 no-op 默认实现。
 *
 * <p><b>traceId 读取顺序</b>：实现从当前 trace 上下文取有效 traceId；no-op 实现返回局部
 * 生成器的当前值（本进程日志关联用，不跨进程传播）。WI1 的 no-op 路径无 OTel 分支，
 * OTel Context 分支点由 WI2 的适配实现注入。</p>
 *
 * <p>采样语义不在本接口定义，交由 WI2 适配层的 OTel Sampler 处理。</p>
 */
public interface TraceFacade {
    /**
     * 开启一个 span 作用域。返回的 scope close 后必须恢复进入前的局部 trace 状态。
     *
     * @param name       span 名称
     * @param attributes span 属性，可为 null
     */
    TraceScope startSpan(String name, Map<String, Object> attributes);

    /**
     * 便捷重载：无属性的 startSpan。
     */
    default TraceScope startSpan(String name) {
        return startSpan(name, null);
    }

    /**
     * @return 当前线程的有效 traceId；无活动 trace 时返回 null
     */
    String currentTraceId();

    /**
     * 当前线程的有效 spanId（observability WI8，结构化日志字段）。无活动 trace 时
     * 返回 null。默认委托 no-op 门面局部状态。
     */
    default String currentSpanId() {
        return NoopTraceFacade.peekSpanId();
    }

    /**
     * 入站传播提取（W3C Trace Context，observability WI3）：解析 headers 中的
     * {@code traceparent}（及 {@code baggage}），建立贯穿本次请求的 trace 作用域。
     *
     * <p>契约：</p>
     * <ul>
     *   <li>返回的 scope 存续期间，{@link #currentTraceId()} 返回本次请求 traceId
     *       （远端 parent 的 traceId 或新生成 root）；</li>
     *   <li>实现禁止返回 null；调用方仍按可空处理以容忍异常实现；</li>
     *   <li>header 名大小写不敏感；值可能为 String 或 List（沿用 {@code ApiHeaders.getHeader}
     *       解包语义）；多个 {@code traceparent} 值 → 按 W3C 规则视为非法 → 新建 root；</li>
     *   <li>{@code headers} 为 null 视为无头（新建 root trace），实现禁止抛 NPE；</li>
     *   <li>无协议能力的实现（如 no-op 默认）回落为局部生成器 scope（不跨进程传播，
     *       {@link #currentTraceparent()} 返回 null）。</li>
     * </ul>
     *
     * <p>默认实现：等价于开启一个局部 trace 作用域（{@code startSpan("trace-context")}）。</p>
     *
     * @param headers 请求头（String 或 List 值）
     */
    default TraceScope extractFromHeaders(Map<String, Object> headers) {
        return startSpan("trace-context");
    }

    /**
     * 当前上下文的 W3C {@code traceparent} 字符串（{@code 00-<traceId>-<spanId>-<flags>}）。
     * 无有效 OTel span 时返回 null——no-op 路径不跨进程传播，属有意语义。
     */
    default String currentTraceparent() {
        return null;
    }

    /**
     * 捕获当前线程 trace 上下文（observability WI3）：Noop/OTel 实现返回只读快照句柄——
     * close/detach 均不改变任何线程的 trace 状态，{@link TraceScope#getTraceId()} 返回
     * 捕获时刻的 traceId；跨线程恢复调用 {@link #resumeScope(TraceScope)}。默认实现只
     * 委托 {@link #attachTraceId(String)} 建立当前线程的局部视图（会改变调用线程状态），
     * 自定义门面若承诺线程无关快照须覆盖本方法。供
     * {@code IContext.runOnContext / executeWithContext} 等跨线程分发点读取捕获值
     * （设计 §9.6 跨线程可见性契约）。
     *
     * <p>无活动 trace 时返回空 scope（getTraceId 为 null，close/detach 均无效果）。</p>
     */
    default TraceScope captureScope() {
        String traceId = currentTraceId();
        if (traceId == null)
            return NoopTraceFacade.INSTANCE.captureScope();
        return attachTraceId(traceId);
    }

    /**
     * 恢复由 {@link #captureScope()} 捕获的上下文（开启侧，在目标线程调用）。
     * 返回的 scope close/detach 只解除本线程绑定，不得结束被捕获的 span 或改写其它线程。
     * OTel 实现恢复完整 Context（真实 parent/spanId）；默认实现仅按 traceId 做局部视图恢复。
     */
    default TraceScope resumeScope(TraceScope captured) {
        return attachTraceId(captured == null ? null : captured.getTraceId());
    }

    /**
     * 以给定 traceId 建立本线程 trace 作用域（跨线程视图恢复的开启侧）。恢复场景
     * 无原始 spanId——实现允许以合成 spanId 建立远端 parent 形态上下文（traceId
     * 精确、父链路近似）。traceId 为 null 时实现必须返回空 scope（无状态变更），
     * 与 no-op 实现行为一致。默认实现委托 no-op 门面局部状态。
     */
    default TraceScope attachTraceId(String traceId) {
        return NoopTraceFacade.INSTANCE.attachTraceId(traceId);
    }

    /**
     * 出站传播注入：向 headers 写入 {@code traceparent} 与白名单内 {@code baggage}
     * （键白名单 {@code nop.trace.baggage.allowed-keys}，总长上限 4KiB，超出时保留
     * traceparent 丢弃 baggage）。no-op 实现为空操作。
     *
     * @param headers 出站头载体（值为 List，允许重复键语义）
     */
    default void injectToHeaders(Map<String, List<String>> headers) {
        // 有意空操作：无协议能力的实现不注入任何头
    }
}
