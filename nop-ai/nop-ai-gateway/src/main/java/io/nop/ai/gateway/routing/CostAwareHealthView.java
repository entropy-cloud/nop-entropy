package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.cost.CostCalculator;
import io.nop.ai.gateway.cost.CostMetricsImpl;
import io.nop.ai.gateway.cost.CostConfigs;
import io.nop.api.core.config.AppConfig;
import io.nop.ai.core.service.PricingConfigHelper;
import io.nop.ai.gateway.wallet.QuotaWalletManager;

/**
 * cost-aware 健康视图装饰器（plan 2686 C5 Phase 2，R3 装配三要素①）：
 * delegate = {@code CandidateHealthProvider}（经 {@code ModelClassRouter} health 入参注入）；
 * 装饰器持有 userId + {@code QuotaWalletManager} 可空引用，填充
 * {@link IModelClassHealth#costViewOf} cost 视图（est = D5.1 输入折算 + 输出常数 ×
 * 候选自身单价/slot 倍率/scale；remaining = QuotaWalletManager 双周期取紧）。
 *
 * <p><b>allowCall 转发钉死（review r2 Major-1）</b>：必须转发 delegate 的
 * {@code healthOf} 与 {@code allowCall} 两方法——allowCall 承载 OPEN→HALF_OPEN
 * 惰性迁移与 probe 槽占用（plan 2509 裁定⑦(b)），只覆写 healthOf 会静默丢状态迁移。</p>
 *
 * <p><b>退化（R3/R6；守卫语义按 plan 2687 R2 放宽）</b>：enabled=false（CostMetricsImpl.costEnabled
 * 守卫）→ 视图恒 null → 策略退化声明序、registry 无 cost meter；钱包未装配 → 视图仍返回
 * （est/slotMultiplier/slotTag 有值，仅 walletRemainingCredit=null）——价格排序生效、预算维度
 * 透明。adapter 构造点无 IGatewayContext → userId=null：同无钱包形态（价格排序生效、预算
 * 过滤退化直通）——语义可接受并声明。</p>
 */
public class CostAwareHealthView implements IModelClassHealth {

    private final IModelClassHealth delegate;
    private final String userId;
    private final QuotaWalletManager wallet;
    private final long estInTokens;
    private final long estOutTokens;

    public CostAwareHealthView(IModelClassHealth delegate, String userId,
                               QuotaWalletManager wallet, long estInTokens) {
        this.delegate = delegate;
        this.userId = userId;
        this.wallet = wallet;
        this.estInTokens = estInTokens;
        this.estOutTokens = AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS.getDefaultValue())
                .longValue();
    }

    @Override
    public CandidateHealth healthOf(ModelClassCandidate candidate) {
        return delegate.healthOf(candidate);
    }

    /**
     * allowCall 转发（review r2 Major-1 钉死）：权威 OPEN→HALF_OPEN 惰性迁移 +
     * probe 槽占用面，不得只覆写 healthOf。
     */
    @Override
    public boolean allowCall(ModelClassCandidate candidate) {
        return delegate.allowCall(candidate);
    }

    /**
     * cost 视图填充（plan 2687 C6 R2 守卫放宽——对 2686 R3 的已记录偏离）：
     * 守卫收敛为 {@code costEnabled()} 单条件——wallet 未装配不再整体返回 null，
     * est/slotMultiplier/slotTag 照常填充（「闲时优先」只依赖 slot 倍率，强制钱包
     * 装配是人为耦合；与 D1 缺价不 fail、及 2686 已接受的 adapter userId=null 语义
     * 一致），仅 {@code walletRemainingCredit=null}（预算维度透明直通）。
     * enabled=false 仍恒 null（总开关语义不变）。
     *
     * <p><b>单一时源</b>：本方法取一次 now，slotMultiplier/slotTag/est 三者同源同一
     * multiplier 计算——避免 est 与 multiplier 跨 slot 边界漂移（plan 2687 review M2）。</p>
     */
    @Override
    public CostHealthView costViewOf(ModelClassCandidate candidate) {
        if (!CostMetricsImpl.costEnabled()) {
            return null; // 总开关关闭 → 视图恒 null（退化声明序，语义不变）
        }
        java.time.LocalDateTime now = java.time.LocalDateTime.now(CostCalculator.costTimeZone());
        PricingConfigHelper.ResolvedPricing pricing = PricingConfigHelper.resolvePricing(
                candidate.getProvider(), candidate.getModel());
        if (pricing == null) {
            // 无价格表 → est/slot 双 null + walletRemaining 按钱包实况
            Long remaining = wallet == null || userId == null
                    ? null : wallet.remainingCreditOf(userId);
            return new CostHealthView(null, remaining, null, null);
        }
        // 单一时源：一次 now 取命中 slot，multiplier/tag/est 同源
        ModelClassCandidate slotOwner = candidate;
        io.nop.ai.core.model.AiPricingSlotModel slot =
                PricingConfigHelper.matchedSlot(pricing.getSlots(), now);
        double multiplier = slot == null ? 1.0
                : (slot.getMultiplier() == null ? 1.0 : slot.getMultiplier());
        String tag = slot == null ? "none"
                : slot.getBegin() + "-" + slot.getEnd() + "×" + multiplier;
        Long est = CostCalculator.candidateRequestCredit(
                candidate.getProvider(), candidate.getModel(), estInTokens, estOutTokens, multiplier);
        Long remaining = wallet == null || userId == null
                ? null : wallet.remainingCreditOf(userId);
        return new CostHealthView(est, remaining, multiplier, tag);
    }
}
