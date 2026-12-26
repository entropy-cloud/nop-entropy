package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;

import java.util.List;

/**
 * user 维度候选后端授权过滤 SPI（plan 2673 WI5 Phase 2，契约 owner =
 * ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md §3.2；归属 nop-ai-gateway
 * 裁定见 §四.4）。
 *
 * <p><b>消费点</b>：路由阶段预检快路径（attempt 循环前，non-switchable）——userId 来自
 * 请求 context 的 {@code nop.gateway.ai-auth.userPrincipal} attribute；过滤结果为空 →
 * 403 拒绝不静默放行（§3.2，{@code nop.err.ai.gateway.entitlement-empty}）。
 * 本地适配器形态（无 userPrincipal，userId null）= 直通零改动。
 *
 * <p>缺省实现 {@link AllowAllUserModelEntitlement}（零回归）；第二实现形态为外部授权源
 * 适配器（fail-closed：授权源失败 = 拒绝，不做静默降级）。
 */
public interface IUserModelEntitlement {

    /**
     * 过滤 userId 可用的候选后端集合。
     *
     * @param userId     用户身份（null = 无用户形态，实现必须原样返回 candidates）
     * @param candidates 类内候选集（非 null）
     * @return 过滤后的候选集（非 null；可为空列表 = 全部未授权）
     */
    List<ModelClassCandidate> filter(String userId, List<ModelClassCandidate> candidates);
}
