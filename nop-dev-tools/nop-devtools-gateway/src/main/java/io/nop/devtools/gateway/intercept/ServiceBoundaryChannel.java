/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import io.nop.api.core.beans.FieldSelectionBean;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.action.IServiceAction;

/**
 * 织入层到网关会话面的通道契约（plan 2597 Phase 1）：装饰器仅依赖本接口，引擎 /
 * 会话目标裁定 / 审计 / span 记录全部封装在实现侧（{@code DevToolsServiceBoundary}），
 * 测试以 fake 通道注入判别快速路径与编排语义。
 */
public interface ServiceBoundaryChannel {
    /**
     * 快速路径判定（无 attach 会话或注册表未命中 → false）。实现必须 O(1) 且零对象构造。
     */
    boolean hasTarget(String service);

    /**
     * 拦截编排：before 帧 → 真实 invoke → after 帧（含 modify/shortCircuit 应用、
     * 超时 degraded、M3 非 Map result 降级、审计与 span 记录）。
     * {@code interactionId} 由实现按 traceId 默认语义解析。
     */
    Object invokeIntercepted(String service, IServiceAction action, Object request, FieldSelectionBean selection,
                             IServiceContext context);

    /**
     * 服务名解析器契约（宿主接线面）：从装饰目标解析 registry 匹配键；返回 null =
     * 该 action 不参与织入（快速路径）。WI1 SPI（{@code IServiceActionDecorator#decorate}）
     * 不携带服务名——名字解析归宿主，默认实现仅识别模块内可判定面。
     */
    interface ServiceNameResolver {
        String resolve(IServiceAction action);
    }
}
