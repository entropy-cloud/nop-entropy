package io.nop.ai.gateway.routing;

import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.core.NopAiCoreException;

import java.util.List;
import java.util.Set;

/**
 * 成本感知选择策略（plan 2686 C5，Cost-Aware D6/R5；opt-in 非 default，照
 * {@code RuleBasedSelectionStrategy} 先例——缺省网关仍 {@code DefaultSelectionStrategy}）。
 *
 * <p><b>排序语义（R5，D6 伪代码钉死）</b>：pool = candidates.filter(非 attempted)
 * .filter(健康可用——并发饱和/熔断 OPEN 且 allowCall false 跳过，跳过不记失败)
 * .filter(budgetCovers)；pool 空 → 返回 <b>null</b>（调用方 {@code ModelClassRouter}
 * 既有 {@code ERR_AI_MODEL_CLASS_SATURATED} fail-loud 零改动复用）；selected =
 * pool 内 costOf 最小者，tie-break = 声明序（稳定序）。</p>
 *
 * <p><b>R1 裁定</b>：授权过滤不双重实现——预检快路径 entitlement.filter + 游走期
 * per-attempt selectCoveredCandidate/resolveCredential 已承载授权，本策略只做
 * 「健康过滤 + 预算过滤 + 成本排序」，attempted 跳过沿用接口既有契约。</p>
 *
 * <p><b>健康优先锚点</b>：成本比较只在剔除后的 pool 上进行——健康永不次位于成本。</p>
 *
 * <p><b>cost 视图退化（R3）</b>：视图 null / costCreditEstimate null → costOf=0
 * 参与排序（缺价不 fail、透明度缺席 D1）；退化场景全 0 → 声明序（与
 * DefaultSelectionStrategy 逐位一致）。</p>
 *
 * <p><b>tie-break 偏离声明（review Major 修复）</b>：D6 伪代码的 userAccountPriority
 * tie-break 在 live repo 无对应字段——显式裁定降为声明序，per-user 优先级留 C7。</p>
 */
public class CostAwareSelectionStrategy implements ISelectionStrategy {

    /**
     * 预算覆盖判定（R4：与 QuotaWalletManager.checkCredit 同源口径；null = 无钱包视图
     * → 恒覆盖直通）。
     */
    public interface BudgetCoverage {
        boolean isCovered(String userId, Long estimatedCost);
    }

    private final String userId;
    private final BudgetCoverage budgetCoverage;
    private final SkippedBudgetListener skippedBudgetListener;

    /**
     * 预算剔除通知（plan 2686 Phase 2：{@code selection.skipped-budget} 指标挂点；
     * null = 不打点——观测面独立控制面，异常由实现方 WARN 不外泄）。
     */
    public interface SkippedBudgetListener {
        void onSkippedBudget(String provider, String model);
    }

    public CostAwareSelectionStrategy(String userId, BudgetCoverage budgetCoverage) {
        this(userId, budgetCoverage, null);
    }

    public CostAwareSelectionStrategy(String userId, BudgetCoverage budgetCoverage,
                                      SkippedBudgetListener skippedBudgetListener) {
        this.userId = userId;
        this.budgetCoverage = budgetCoverage;
        this.skippedBudgetListener = skippedBudgetListener;
    }

    @Override
    public ModelClassCandidate select(ChatRequest request, List<ModelClassCandidate> candidates,
                                      IModelClassHealth health, Set<ModelClassCandidate> attempted) {
        if (candidates == null) {
            return null;
        }
        // 健康视图缺失 = 调用方编程错误：显式 fail-fast（DefaultSelectionStrategy 先例）。
        if (health == null) {
            throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_AGENT_INVALID_ARG)
                    .param(NopAiCoreErrors.ARG_MSG, "CostAwareSelectionStrategy: health view must not be null");
        }
        ModelClassCandidate best = null;
        long bestCost = Long.MAX_VALUE;
        for (ModelClassCandidate candidate : candidates) {
            if (attempted != null && attempted.contains(candidate)) {
                continue; // attempted 跳过（接口既有契约）
            }
            CandidateHealth ch = health.healthOf(candidate);
            if (ch.isConcurrencySaturated()) {
                continue; // 并发饱和：跳过（不记失败）
            }
            if (!ch.isAvailable() && !ch.isAllowCall()) {
                continue; // 熔断 OPEN 且冷却未满：跳过（不记失败）
            }
            // 权威状态迁移 allowCall（plan 2509 裁定⑦(b)）：选中后、返回前唯一调用点。
            if (!health.allowCall(candidate)) {
                continue;
            }
            // 预算过滤（R4）：双周期任一超限 → 剔除（skipped-budget 打点）。
            Long est = costEstimateOf(health, candidate);
            if (budgetCoverage != null && !budgetCoverage.isCovered(userId, est)) {
                notifySkippedBudget(candidate);
                continue;
            }
            long costOf = est == null ? 0L : est; // 视图 null → costOf=0（退化声明序）
            if (best == null || costOf < bestCost) {
                best = candidate;
                bestCost = costOf;
                // tie-break 声明序：严格小于才替换（相等保声明序首位）
            }
        }
        return best; // pool 空 → null（调用方 fail-loud ERR_AI_MODEL_CLASS_SATURATED）
    }

    private static Long costEstimateOf(IModelClassHealth health, ModelClassCandidate candidate) {
        IModelClassHealth.CostHealthView view = health.costViewOf(candidate);
        return view == null ? null : view.getCostCreditEstimate();
    }

    private void notifySkippedBudget(ModelClassCandidate candidate) {
        if (skippedBudgetListener == null) {
            return;
        }
        try {
            skippedBudgetListener.onSkippedBudget(candidate.getProvider(), candidate.getModel());
        } catch (Throwable t) {
            // 打点异常不外泄（观测面纪律；WARN 由实现方承载——此处兜底防选择路径被观测面打断）
            org.slf4j.LoggerFactory.getLogger(CostAwareSelectionStrategy.class)
                    .warn("nop.ai.gateway.cost skipped-budget metric recording failed, ignored", t);
        }
    }
}
