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

    /**
     * D5.1 预估输入 token 折算比：1 token ≈ 多少字符（messages 序列化后字符数 / 本值，
     * ceil）。缺省 4。
     */
    IConfigReference<Integer> CFG_AI_GATEWAY_COST_ESTIMATE_CHARS_PER_TOKEN =
            varRef(s_loc, "nop.ai.gateway.cost.estimate-chars-per-token", Integer.class, 4);

    /**
     * D5.1 预估输出 token 常数（选择粗判只需覆盖「明显不够付」）。缺省 1024。
     */
    IConfigReference<Integer> CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS =
            varRef(s_loc, "nop.ai.gateway.cost.estimate-output-tokens", Integer.class, 1024);

    /**
     * 成本维度总开关（D10：缺省 false = 钱包闸不拦 + cost 指标全不打，逐位同现状零回归）。
     */
    IConfigReference<Boolean> CFG_AI_GATEWAY_COST_ENABLED =
            varRef(s_loc, "nop.ai.gateway.cost.enabled", Boolean.class, false);

    /**
     * 虚拟 key 配额计量（D10/R2 裁定）：缺省 {@code token}；值域 token/credit；非法值
     * WARN 回退 token；合法值 {@code credit} 在 C5 阶段亦 WARN——credit 窗口执行属 C7，
     * 当前仍按 token 闸（checkQuota token 闸不重定义），credit 额度由钱包闸承载；
     * 不静默死配置。per-key quotaUnit 字段留 C7。
     */
    IConfigReference<String> CFG_AI_GATEWAY_COST_QUOTA_UNIT =
            varRef(s_loc, "nop.ai.gateway.cost.quota-unit", String.class, "token");
}
