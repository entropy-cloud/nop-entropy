package io.nop.ai.gateway.cost;

import io.nop.api.core.config.AppConfig;
import io.nop.commons.util.StringHelper;
import io.nop.ai.gateway.cost.CostConfigs;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 成本维度指标（plan 2685 Phase 2，设计 D9；本 plan 落 request.credit 与
 * rejected.total，selection.skipped-budget 属 C5）。
 *
 * <p>装配纪律照 {@code nopAiFailoverMetrics} 先例（ioc:type/ioc:default/on-class；
 * record(Runnable) try-catch WARN 不外泄——观测面独立控制面纪律）。gateway 首例
 * DistributionSummary（micrometer 标准 builder）。</p>
 *
 * <p><b>enabled 守卫（r2 Major 修复）</b>：{@code nop.ai.gateway.cost.enabled=false}
 * （缺省）时 request.credit 不打（调用方计算 slot tag 前亦守卫，避免无谓重解析）——
 * 零回归：关闭态 registry 无任何 cost meter。</p>
 */
public class CostMetricsImpl implements ICostMetrics {

    static final Logger LOG = LoggerFactory.getLogger(CostMetricsImpl.class);

    public static final String NAME_REQUEST_CREDIT = "nop.ai.gateway.cost.request.credit";
    public static final String NAME_REJECTED_TOTAL = "nop.ai.gateway.cost.rejected.total";
    public static final String NAME_SKIPPED_BUDGET = "nop.ai.gateway.cost.selection.skipped-budget";

    private final MeterRegistry registry;

    public CostMetricsImpl() {
        this(io.nop.commons.metrics.GlobalMeterRegistry.instance());
    }

    public CostMetricsImpl(MeterRegistry registry) {
        this.registry = registry;
    }

    public static boolean costEnabled() {
        Boolean enabled = AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_ENABLED.getDefaultValue());
        return Boolean.TRUE.equals(enabled);
    }

    @Override
    public void onRequestCredit(String user, String provider, String model, String slot, long credit) {
        if (!costEnabled()) {
            return; // enabled=false 不打（r2 Major：零回归——registry 无 cost meter）
        }
        record(() -> DistributionSummary.builder(NAME_REQUEST_CREDIT)
                .tag("user", nvl(user))
                .tag("provider", nvl(provider))
                .tag("model", nvl(model))
                .tag("slot", nvl(slot))
                .register(registry)
                .record(credit));
    }

    @Override
    public void onRejected(String user, String reason) {
        if (!costEnabled()) {
            return; // 闸被关闭时本就不拦（reason 不可达），防御性不打
        }
        record(() -> registry.counter(NAME_REJECTED_TOTAL,
                "user", nvl(user), "reason", nvl(reason)).increment());
    }

    @Override
    public void onSkippedBudget(String provider, String model) {
        if (!costEnabled()) {
            return; // enabled=false 不打（既有守卫同构）
        }
        record(() -> registry.counter(NAME_SKIPPED_BUDGET,
                "provider", nvl(provider), "model", nvl(model)).increment());
    }

    private static String nvl(String value) {
        return value != null ? value : "";
    }

    private void record(Runnable action) {
        try {
            action.run();
        } catch (Throwable t) {
            LOG.warn("nop.ai.gateway.cost metric recording failed, ignored", t);
        }
    }
}
