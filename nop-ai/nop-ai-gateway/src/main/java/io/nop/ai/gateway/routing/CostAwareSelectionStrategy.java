package io.nop.ai.gateway.routing;

import io.nop.ai.api.chat.ChatRequest;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.exceptions.NopException;
import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.core.NopAiCoreException;
import io.nop.ai.gateway.cost.ICostMetrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 成本感知选择策略（plan 2686 C5，Cost-Aware D6/R5；opt-in 非 default，照
 * {@code RuleBasedSelectionStrategy} 先例——缺省网关仍 {@code DefaultSelectionStrategy}）。
 *
 * <p><b>排序语义（R5，plan 2688 收敛后）</b>：pool = candidates.filter(非 attempted)
 * .filter(静态健康投影——并发饱和/熔断 OPEN 且 allowCall 投影 false 跳过，跳过不记失败)
 * .filter(budgetCovers)；pool 按 costOf 升序稳定排序（tie-break = 声明序）后<b>按成本序
 * 逐个调权威 {@code health.allowCall}</b>，首个通过者 = winner；false → 取次优（照
 * {@code DefaultSelectionStrategy} L47-56 语义在成本序上的镜像）；全部被拒 → 返回
 * <b>null</b>（调用方 {@code ModelClassRouter} 既有 {@code ERR_AI_MODEL_CLASS_SATURATED}
 * fail-loud 零改动复用）。</p>
 *
 * <p><b>allowCall 时序收敛（plan 2688 Phase 5，2686 audit Major-1 Fix）</b>：扫描期只做
 * attempted/静态健康/预算过滤（<b>不调用权威 allowCall</b>），权威调用点唯一 = 排序后
 * 逐个复查——probe 槽只被「将真正被选中的候选」占用，竞选失败者不再迁移 OPEN→HALF_OPEN
 * （2686 扫描期偏差消除）。allowCall=false 的剔除发生在预算面之后、属健康面复查，
 * <b>不计 skipped-budget</b>（预算过滤与权威复查职责分明）。</p>
 *
 * <p><b>R1 裁定</b>：授权过滤不双重实现——预检快路径 entitlement.filter + 游走期
 * per-attempt selectCoveredCandidate/resolveCredential 已承载授权，本策略只做
 * 「健康过滤 + 预算过滤 + 成本排序」，attempted 跳过沿用接口既有契约。</p>
 *
 * <p><b>预算过滤口径（R4）</b>：经 cost 视图 {@code walletRemainingCredit}（装饰器装配点
 * 由 QuotaWalletManager 双周期取紧填充）——{@code est > remaining(null=不限) → 剔除}；
 * 与 {@code QuotaWalletManager.checkCredit/isCovered} 同源口径（remaining = limit-used，
 * 数学等价 used+est>limit），判定注释互指防漂移。视图 null = 无钱包 → 恒覆盖直通。</p>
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

    private ICostMetrics costMetrics;

    /** metrics optional 注入（beans ioc:optional ref；null = skipped-budget 不打）。 */
    public void setCostMetrics(ICostMetrics costMetrics) {
        this.costMetrics = costMetrics;
    }

    public CostAwareSelectionStrategy() {
        this(null);
    }

    public CostAwareSelectionStrategy(ICostMetrics costMetrics) {
        this.costMetrics = costMetrics;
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
        // 扫描期只做 attempted 跳过 + 静态健康投影 + 预算过滤（不调用权威 allowCall——
        // plan 2688 Phase 5 时序收敛：权威调用点唯一 = 排序后逐个复查）。
        List<ModelClassCandidate> pool = new ArrayList<>(candidates.size());
        for (ModelClassCandidate candidate : candidates) {
            if (attempted != null && attempted.contains(candidate)) {
                continue; // attempted 跳过（接口既有契约）
            }
            CandidateHealth ch = health.healthOf(candidate);
            if (ch.isConcurrencySaturated()) {
                continue; // 并发饱和：跳过（不记失败）
            }
            if (!ch.isAvailable() && !ch.isAllowCall()) {
                continue; // 熔断 OPEN 且冷却未满（allowCall 投影 false，纯读不迁移）：跳过（不记失败）
            }
            IModelClassHealth.CostHealthView view = health.costViewOf(candidate);
            Long est = view == null ? null : view.getCostCreditEstimate();
            Long remaining = view == null ? null : view.getWalletRemainingCredit();
            // 预算过滤（R4）：est > remaining（null=不限）→ 剔除 + skipped-budget 打点；
            // 与 QuotaWalletManager.checkCredit/isCovered 同源口径（remaining=limit-used）。
            if (remaining != null && est != null && est > remaining) {
                if (costMetrics != null) {
                    try {
                        costMetrics.onSkippedBudget(candidate.getProvider(), candidate.getModel());
                    } catch (Throwable t) {
                        // 打点异常不外泄（观测面独立控制面纪律；WARN 形态照拦截器先例）
                        org.slf4j.LoggerFactory.getLogger(CostAwareSelectionStrategy.class)
                                .warn("nop.ai.gateway.cost skipped-budget metric recording failed, ignored", t);
                    }
                }
                continue;
            }
            pool.add(candidate);
        }
        // 成本序稳定排序（tie-break = 声明序）；视图 null/est null → costOf=0（退化声明序）。
        pool.sort(java.util.Comparator.comparingLong(c -> {
            IModelClassHealth.CostHealthView v = health.costViewOf(c);
            Long est = v == null ? null : v.getCostCreditEstimate();
            return est == null ? 0L : est;
        }));
        // 权威 allowCall 逐个复查（唯一调用点）：首个通过者 = winner（probe 槽只被 winner 占用）；
        // false → 次优；全拒 → null（调用方 fail-loud）。allowCall false 剔除属健康面复查，
        // 不计 skipped-budget（预算面 ≠ 健康面）。
        for (ModelClassCandidate candidate : pool) {
            if (health.allowCall(candidate)) {
                return candidate;
            }
        }
        return null; // pool 空 / 全拒 → 调用方 fail-loud ERR_AI_MODEL_CLASS_SATURATED
    }
}
