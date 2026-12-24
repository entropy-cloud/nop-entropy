/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.gateway.core.error;

import io.nop.api.core.beans.ApiResponse;
import io.nop.gateway.core.context.IGatewayContext;
import io.nop.gateway.model.GatewayRouteModel;

/**
 * 最小错误响应映射扩展点（plan 2671 WI3 Out-Of-Scope 唯一例外裁定）：per-route error
 * response mapper SPI。路由的未被拦截器消费的异常 / 拒绝响应在 {@code GatewayHandler}
 * 兜底出口处交给本扩展点改写 wire 形态；未配置 mapper 的路由保持既有行为
 * （{@code ErrorMessageManager} 平台错误 wire / {@code GatewayRejectException} 拒绝响应
 * 原样送达）——非 AI 路由零回归。
 *
 * <p><b>挂接契约（bean 命名约定，不新增 xdef 属性）</b>：路由声明方式 = 在 IoC 容器注册
 * 名为 {@code nopGatewayErrorResponseMapper_<routeId>} 的 bean（实现本接口）。
 * {@code GatewayHandler} 按 {@code BeanContainer.tryGetBean} 查找：bean 不存在 = 缺省行为
 * （现状平台错误 wire），不抛错、不告警（零回归前提）。</p>
 *
 * <p><b>调用时机</b>：仅在路由执行终态为错误时调用一次——(a) 拦截器抛出
 * {@code GatewayRejectException}（auth 拒绝等，defaultResponse = 拒绝响应，含真实 HTTP
 * status）；(b) 其他未被消费的异常（defaultResponse = {@code ErrorMessageManager} 平台
 * 错误 wire）。流式首字节发出后的错误不经本扩展点（HTTP status 已不可改，由 AI 入口侧
 * 终止性 SSE error chunk 承载）。</p>
 *
 * <p><b>实现契约</b>：实现必须返回非 null 响应（返回 null 时框架回退 defaultResponse，
 * 不视为错误）；实现自身抛出的异常按既有异常通道传播（fail-loud，不静默吞）。典型实现
 * 见 nop-ai-gateway 的 OpenAI error wire mapper（plan 2671 WI3 Decision D3）。</p>
 */
public interface IGatewayErrorResponseMapper {

    /**
     * @param route           当前路由模型（非 null）
     * @param error           触发错误响应的异常（可能为 null——拒绝响应路径）
     * @param defaultResponse 缺省错误响应（非 null；拒绝响应或平台错误 wire）
     * @param context         网关上下文
     * @return 替换后的错误响应；null = 回退 defaultResponse
     */
    ApiResponse<?> mapErrorResponse(GatewayRouteModel route, Throwable error,
                                    ApiResponse<?> defaultResponse, IGatewayContext context);
}
