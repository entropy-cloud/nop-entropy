/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.core.trace;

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
}
