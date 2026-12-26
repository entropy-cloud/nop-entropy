package io.nop.ai.gateway.routing;

import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.ai.gateway.cost.CostCalculator;
import io.nop.ai.gateway.cost.CostMetricsImpl;
import io.nop.ai.gateway.cost.CostConfigs;
import io.nop.api.core.config.AppConfig;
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
 * <p><b>退化（R3/R6）</b>：enabled=false（CostMetricsImpl.costEnabled 守卫）或钱包未装配
 * → 视图恒 null → 策略退化声明序、registry 无 cost meter。adapter 构造点无
 * IGatewayContext → userId=null：价格排序仍生效、预算过滤退化直通（无用户键无钱包行）
 * ——语义可接受并声明。</p>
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

    @Override
    public CostHealthView costViewOf(ModelClassCandidate candidate) {
        if (wallet == null || !CostMetricsImpl.costEnabled()) {
            return null; // 未装配钱包 / 开关关闭 → 视图恒 null（退化声明序）
        }
        Long est = CostCalculator.candidateRequestCredit(
                candidate.getProvider(), candidate.getModel(), estInTokens, estOutTokens);
        Long remaining = userId == null ? null : wallet.remainingCreditOf(userId);
        return new CostHealthView(est, remaining);
    }
}
