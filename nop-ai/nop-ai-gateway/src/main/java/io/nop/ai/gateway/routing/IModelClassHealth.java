package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;

/**
 * 候选健康状态视图（plan 2026-08-15-0849-2，设计 §3.3）——选择策略的输入契约。
 *
 * <p>按候选查询其健康快照（熔断状态 + 并发计数 + 并发上限）。契约：{@link #healthOf}
 * 返回<b>非 null</b> 快照（健康判断是候选健康度量的完整投影，永不缺失）。
 */
public interface IModelClassHealth {

    /**
     * @param candidate 候选（不可为 null）
     * @return 该候选的健康快照；非 null
     */
    CandidateHealth healthOf(ModelClassCandidate candidate);

    /**
     * 权威 allowCall 复查（plan 2509 R2-06 裁定⑦(b)）：选择策略「选中后、返回前」唯一调用点。
     * 默认实现 = 健康投影（无状态迁移面）——非 {@link CandidateHealthProvider} 的实现保持
     * 既有「只读视图」语义零回归；熔断原语的 OPEN→HALF_OPEN 迁移与 probe 槽占用由
     * {@code CandidateHealthProvider} 覆写承载。
     */
    default boolean allowCall(ModelClassCandidate candidate) {
        CandidateHealth health = healthOf(candidate);
        return health.isAvailable() || health.isAllowCall();
    }

    /**
     * 候选成本视图（plan 2686 C5，Cost-Aware D6/R3 裁定）：可选标量——
     * {@code costCreditEstimate} = 该候选按当前 slot 的单次请求预估 credit（粗判）；
     * {@code walletRemainingCredit} = 该用户钱包当前周期剩余 credit（双周期取较紧者
     * 的语义由装配点裁定）。
     *
     * <p><b>null = 无成本透明</b>（无价格表 / 无钱包 / enabled=false / 装配点未填充）→
     * 消费方退化语义：costOf 恒 0（参与排序不改变声明序）、budgetCovers 恒 true
     * （缺价不 fail、透明度缺席，D1）。default 实现 = null（既有实现
     * DefaultSelectionStrategy/RuleBasedSelectionStrategy/测试 stub 零改动零回归）。</p>
     */
    default CostHealthView costViewOf(ModelClassCandidate candidate) {
        return null;
    }

    /**
     * cost 视图值对象（R3 形状 + plan 2687 C6 R2 扩展）。不可变；字段语义见
     * {@link #costViewOf}。
     */
    final class CostHealthView {
        private final Long costCreditEstimate;
        private final Long walletRemainingCredit;
        private final Double slotMultiplier;
        private final String slotTag;

        public CostHealthView(Long costCreditEstimate, Long walletRemainingCredit) {
            this(costCreditEstimate, walletRemainingCredit, null, null);
        }

        public CostHealthView(Long costCreditEstimate, Long walletRemainingCredit,
                              Double slotMultiplier, String slotTag) {
            this.costCreditEstimate = costCreditEstimate;
            this.walletRemainingCredit = walletRemainingCredit;
            this.slotMultiplier = slotMultiplier;
            this.slotTag = slotTag;
        }

        /** 该候选单次请求预估 credit；无价格表 → null */
        public Long getCostCreditEstimate() {
            return costCreditEstimate;
        }

        /** 钱包当前周期剩余 credit；无钱包/limit null（不限）→ null */
        public Long getWalletRemainingCredit() {
            return walletRemainingCredit;
        }

        /**
         * 当前时点命中 slot 的倍率（plan 2687 C6 R2）：无命中 slot → 1.0（D3 口径）；
         * 无价格表 → null。
         */
        public Double getSlotMultiplier() {
            return slotMultiplier;
        }

        /**
         * slot tag（plan 2687 C6 R2）：{@code begin-end×mult} 格式；无命中 slot →
         * {@code none}；无价格表 → null。
         */
        public String getSlotTag() {
            return slotTag;
        }
    }
}
