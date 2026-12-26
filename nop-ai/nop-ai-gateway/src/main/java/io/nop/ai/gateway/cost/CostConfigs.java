package io.nop.ai.gateway.cost;

import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.config.AppConfig.varRef;

/**
 * AI 网关成本维度配置读取点（plan 2683 Phase 2，设计 D10 命名契约）。
 *
 * <p>键归属裁定（plan review #5 / 2682 同口径）：{@code nop.ai.gateway.cost.*} 键由
 * gateway 侧读取，nop-ai-core 不消费本命名空间；pricing 解析（含 slot 时区折算）经
 * {@code PricingConfigHelper} 的 with-timezone 变体，本类只承载键定义。</p>
 */
public interface CostConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(CostConfigs.class);

    /**
     * 1 配置币种单位 = 多少 credit（D10：缺省 1_000_000，即 credit 为货币微单位）。
     */
    IConfigReference<Long> CFG_AI_GATEWAY_COST_CURRENCY_CREDIT_SCALE =
            varRef(s_loc, "nop.ai.gateway.cost.currency-credit-scale", Long.class, 1_000_000L);

    /**
     * slot 判定时区（IANA 名，D10：缺省系统时区）；非法名回退系统时区并 WARN。
     */
    IConfigReference<String> CFG_AI_GATEWAY_COST_TIMEZONE =
            varRef(s_loc, "nop.ai.gateway.cost.timezone", String.class, null);
}
