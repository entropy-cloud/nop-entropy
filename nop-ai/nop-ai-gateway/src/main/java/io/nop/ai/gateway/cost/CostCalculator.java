package io.nop.ai.gateway.cost;

import io.nop.ai.core.model.AiPricingSlotModel;
import io.nop.ai.core.service.PricingConfigHelper;
import io.nop.commons.util.StringHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * credit 折算单点函数（plan 2683 Phase 2，设计 D2/D3/D8；quota 记账与审计日志两处
 * 复用本类唯一入口 {@link #computeCostCredit}，防口径漂移）。
 *
 * <p><b>折算公式（单位口径裁定，plan review Blocker 修复）</b>：C1 价格面
 * {@code inputPrice/outputPrice} 语义为<b>每千 token 单价</b>（ai-pricing.xdef；
 * priceUnit 形如 {@code usd/1k-token}），故
 * {@code credit = round((promptTokens×inputPrice + completionTokens×outputPrice) / 1000
 * × slotMultiplier × scale)}。slot 时点 = 响应时点（D3 记账口径），时区取
 * {@code nop.ai.gateway.cost.timezone}（缺省系统时区，D10）。</p>
 *
 * <p><b>舍入口径</b>：结果按 {@code Math.round}（正数即 HALF-UP）舍入为 long credit——
 * credit 是货币微单位近似（v1 不做 BigDecimal 计费体系，plan Non-Goals），舍入误差
 * ≤ 1 credit/请求属显式接受的近似。</p>
 *
 * <p><b>priceUnit 裁定</b>：非 {@code *&#47;1k-token} 形态按缺省每千 token 处理并 WARN
 * （每 unit 值只告警一次）——不拒绝：价格面无枚举校验，拒绝会破坏缺表直通哲学；WARN
 * 保证错配可见。</p>
 *
 * <p><b>货币语义声明</b>：credit 仅在同币种配置下可比（v1 不做跨币种归一，价格表部署方
 * 保证单币种；跨币种语义留设计 §六演进项）。</p>
 *
 * <p><b>负 tokens 裁定</b>：钳位为 0 参与折算（确定性、不抛错——上游 usage 异常不应
 * 打断记账/审计路径；钳位本身即显式裁定而非静默吞错）。</p>
 */
public final class CostCalculator {

    private static final Logger LOG = LoggerFactory.getLogger(CostCalculator.class);

    /**
     * C1 价格面单价的计价分母：每千 token。
     */
    public static final double TOKENS_PER_UNIT = 1000.0;

    /**
     * 已 WARN 过的非 1k-token priceUnit（每值一次，防审计/记账双路径刷屏）。
     */
    private static final ConcurrentHashMap<String, Boolean> WARNED_PRICE_UNITS = new ConcurrentHashMap<>();

    private CostCalculator() {
    }

    /**
     * credit 折算单点入口（记账与审计共用）。
     *
     * @return credit 数（long）；无定价表 / (provider, model) 未命中 → <b>null</b>
     * （缺表直通 D1：不写列、审计输出 none，行为等同现状零回归）
     */
    public static Long computeCostCredit(String provider, String model,
                                         long promptTokens, long completionTokens) {
        PricingConfigHelper.ResolvedPricing pricing =
                PricingConfigHelper.resolvePricing(provider, model);
        if (pricing == null) {
            // 缺表直通（D1）：计价缺失不构成不可用，无成本视图 = 不参与成本语义
            return null;
        }
        warnUnknownPriceUnit(pricing.getPriceUnit());
        long prompt = Math.max(0L, promptTokens);
        long completion = Math.max(0L, completionTokens);
        double multiplier = PricingConfigHelper.resolveSlotMultiplier(pricing, LocalDateTime.now(costTimeZone()));
        double scale = costScale();
        double credit = (prompt * pricing.getInputPrice() + completion * pricing.getOutputPrice())
                / TOKENS_PER_UNIT * multiplier * scale;
        // HALF-UP 舍入为 long 微单位（正数域 Math.round 即 HALF-UP）
        return Math.round(credit);
    }

    private static double costScale() {
        Long scale = io.nop.api.core.config.AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_CURRENCY_CREDIT_SCALE.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_CURRENCY_CREDIT_SCALE.getDefaultValue());
        if (scale == null || scale <= 0) {
            // 配置错误回退缺省（log-and-continue 口径：成本是观测维度，不因配置错误阻断响应）
            LOG.warn("nop.ai.gateway.cost-invalid-scale:scale={},fallback=1000000", scale);
            return 1_000_000L;
        }
        return scale;
    }

    private static ZoneId costTimeZone() {
        String tz = io.nop.api.core.config.AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_TIMEZONE.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_TIMEZONE.getDefaultValue());
        if (StringHelper.isEmpty(tz)) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(tz);
        } catch (Exception e) {
            LOG.warn("nop.ai.gateway.cost-invalid-timezone:tz={},fallback=system", tz);
            return ZoneId.systemDefault();
        }
    }

    private static void warnUnknownPriceUnit(String priceUnit) {
        if (StringHelper.isEmpty(priceUnit)) {
            return; // 缺省即每千 token（xdef 可选字段）
        }
        if (priceUnit.endsWith("1k-token")) {
            return;
        }
        if (WARNED_PRICE_UNITS.putIfAbsent(priceUnit, Boolean.TRUE) == null) {
            LOG.warn("nop.ai.gateway.cost-price-unit-not-1k-token:priceUnit={},"
                    + "treat-as=per-1k-token", priceUnit);
        }
    }

    /**
     * 测试与审计展示辅助：slot 命中判定对外只暴露倍率查询（复用 helper 的有序表语义）。
     */
    public static double slotMultiplierOf(List<AiPricingSlotModel> slots, LocalDateTime time) {
        return PricingConfigHelper.resolveSlotMultiplier(slots, time);
    }
}
