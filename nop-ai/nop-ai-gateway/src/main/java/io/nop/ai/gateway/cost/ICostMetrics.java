package io.nop.ai.gateway.cost;

/**
 * 成本维度指标接口（plan 2685 Phase 2，设计 D9；实现
 * {@link CostMetricsImpl}，bean {@code nopAiCostMetrics} 装配照
 * nopAiFailoverMetrics 纪律）。{@code selection.skipped-budget} 属 C5。
 */
public interface ICostMetrics {

    /**
     * 每请求实际 credit（DistributionSummary，user/provider/model/slot tags；
     * usage 终帧时点 slot，与记账倍率同时点——D3/D9）。enabled=false 不打。
     */
    void onRequestCredit(String user, String provider, String model, String slot, long credit);

    /**
     * 预检拒绝计数（Counter，user/reason=quota|credit tags；判定超限 → 抛错前同分支
     * 打点，单点覆盖双闸——review F8）。enabled=false 不打。
     */
    void onRejected(String user, String reason);

    /**
     * 预算剔除候选计数（plan 2686 C5 Phase 2，设计 D9：
     * {@code nop.ai.gateway.cost.selection.skipped-budget}，tags provider/model；
     * reason 维度不加——D9 表）。enabled=false 不打。
     */
    void onSkippedBudget(String provider, String model);
}
