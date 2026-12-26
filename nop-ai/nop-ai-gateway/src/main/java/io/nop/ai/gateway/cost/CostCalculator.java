package io.nop.ai.gateway.cost;

import io.nop.ai.core.model.AiPricingSlotModel;
import io.nop.ai.core.model.ModelClassCandidate;
import io.nop.api.core.config.AppConfig;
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

    public static ZoneId costTimeZone() {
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

    /**
     * slot tag 重解析（plan 2685 review F5 裁定）：record 出口对 pricing 重解析当前
     * 命中 slot，tag 值格式 {@code begin-end×mult}（D3 口径：usage 终帧时点 slot，
     * 与记账倍率同时点）；无命中 slot → {@code none}；pricing null → null（缺价格表
     * 不打 request.credit，由调用方守卫）。
     */
    public static String slotTagOf(PricingConfigHelper.ResolvedPricing pricing) {
        if (pricing == null) {
            return null;
        }
        AiPricingSlotModel slot = PricingConfigHelper.matchedSlot(
                pricing.getSlots(), LocalDateTime.now(costTimeZone()));
        if (slot == null) {
            return "none";
        }
        double mult = slot.getMultiplier() == null ? 1.0 : slot.getMultiplier();
        return slot.getBegin() + "-" + slot.getEnd() + "×" + mult;
    }

    // ===== plan 2686 C5：per-candidate 单请求 cost 视图估价（CostAwareHealthView 装配）=====

    /**
     * 单候选单次请求 credit 估价（cost 视图 costCreditEstimate 填充，plan 2686 C5）：
     * {@code (estIn×inputPrice + estOut×outputPrice)/1000 × 当前 slot 倍率 × scale}
     * （slot 时点 = 当前时刻 + 配置时区，与记账/预估同口径）。
     *
     * @return credit；无价格表 → null（无成本透明）
     */
    public static Long candidateRequestCredit(String provider, String model,
                                              long estInTokens, long estOutTokens) {
        PricingConfigHelper.ResolvedPricing pricing = PricingConfigHelper
                .resolvePricing(provider, model);
        if (pricing == null) {
            return null;
        }
        double multiplier = PricingConfigHelper.resolveSlotMultiplier(
                pricing.getSlots(), LocalDateTime.now(costTimeZone()));
        return candidateRequestCredit(provider, model, estInTokens, estOutTokens, multiplier);
    }

    /**
     * 显式倍率变体（plan 2687 C6 单一时源裁定）：调用方（CostAwareHealthView 装饰器）
     * 取一次 now 解析 slot 后传入同一 multiplier——est 与 multiplier/tag 同源不漂移。
     */
    public static Long candidateRequestCredit(String provider, String model,
                                              long estInTokens, long estOutTokens,
                                              double slotMultiplier) {
        PricingConfigHelper.ResolvedPricing pricing = PricingConfigHelper
                .resolvePricing(provider, model);
        if (pricing == null) {
            return null;
        }
        return Math.round((estInTokens * pricing.getInputPrice()
                + estOutTokens * pricing.getOutputPrice())
                / TOKENS_PER_UNIT * slotMultiplier * costScale());
    }

    // ===== plan 2685 C4 Phase 1：D5.1 预估成本粗判（钱包闸输入，单点函数）=====

    /**
     * 预估成本粗判（设计 D5.1，钱包闸输入；单点函数——预检与将来 C5 复用）：
     * {@code estInTokens = ceil(messagesJsonLen / chars-per-token)}（messages 序列化后
     * 字符数口径，JsonTool 紧凑序列化——gateway 内普遍先例）；
     * {@code estOutTokens = estimate-output-tokens}（常数，粗判只需覆盖「明显不够付」）。
     *
     * <p><b>保守最大价裁定（review F3）</b>：逐候选<b>完整计算</b> estCredit（该候选自身
     * inputPrice/outputPrice/slot 倍率，slot 时点 = 当前时刻 + 配置时区）取 max——
     * 不采用「分别取最大单价」的错误口径。</p>
     *
     * <p><b>显式裁定（不吞异常/不静默）</b>：messages 非 List（入口 dialect 形态异常）、
     * 序列化失败、chars-per-token 配置非法（≤0 回退缺省 4，WARN）→ 该候选估价按 0 输入
     * tokens 处理（仅剩输出常数成本，保守方向仍拒绝明显不够付）；全部候选缺价格表 →
     * 返回 <b>null</b> = 无成本视图 = 钱包闸直通（D1 口径一致）。</p>
     *
     * @param messages 入口请求 messages（OpenAI 入口 List&lt;Map&gt; 形态）
     * @return 预估 credit（多候选保守 max）；无任何候选命中价格表 → null
     */
    public static Long estimateMaxCredit(Object messages, List<ModelClassCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        long estInTokens = estimateInputTokens(messages);
        long estOutTokens = estimateOutputTokens();
        Long max = null;
        LocalDateTime now = LocalDateTime.now(costTimeZone());
        for (ModelClassCandidate candidate : candidates) {
            PricingConfigHelper.ResolvedPricing pricing = PricingConfigHelper
                    .resolvePricing(candidate.getProvider(), candidate.getModel());
            if (pricing == null) {
                continue; // 缺表候选不拦（D1 直通）
            }
            double multiplier = PricingConfigHelper.resolveSlotMultiplier(pricing.getSlots(), now);
            double credit = (estInTokens * pricing.getInputPrice()
                    + estOutTokens * pricing.getOutputPrice())
                    / TOKENS_PER_UNIT * multiplier * costScale();
            long rounded = Math.round(credit);
            if (max == null || rounded > max) {
                max = rounded;
            }
        }
        return max;
    }

    public static long estimateInputTokens(Object messages) {
        if (messages == null) {
            return 0L;
        }
        int charsPerToken = charsPerToken();
        String json;
        try {
            json = io.nop.core.lang.json.JsonTool.serialize(messages, false);
        } catch (Exception e) {
            // 序列化失败显式裁定：按 0 输入 tokens 粗判（仅剩输出常数成本，保守方向
            // 仍拒绝明显不够付），不吞异常上抛打断预检快路径
            LOG.warn("nop.ai.gateway.cost-estimate-serialize-failed", e);
            return 0L;
        }
        long len = json == null ? 0L : json.length();
        return (len + charsPerToken - 1) / charsPerToken; // ceil
    }

    /**
     * quotaUnit 键读取点（plan 2686 C5 R2 裁定）：缺省/非法 → token（非法 WARN 回退）；
     * 合法 credit → WARN（credit 窗口执行属 C7，当前仍按 token 闸——不静默死配置）。
     * 读取点 + 语义注释 + 单测钉子，无执行分支（R2：不引入空壳）。
     */
    public static String quotaUnit() {
        String v = AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_QUOTA_UNIT.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_QUOTA_UNIT.getDefaultValue());
        if (StringHelper.isEmpty(v) || "token".equals(v)) {
            return "token";
        }
        if ("credit".equals(v)) {
            // plan 2688 C7：credit 现已真实执行（UsageQuotaManager credit 分支），
            // 不再 fallthrough WARN（2685/C5 时期的 WARN 声明随之失效移除）
            return "credit";
        }
        // plan 2689 C8 顺手项②：非法值语义注释明示（行为不变，plan 2688 Closure 已记录）——
        // 值域仅 token/credit；其它任意非法值 → WARN 可观测（不静默死配置）+ 回退缺省 token
        //（开关语义 = 字段非法值同构回退，见 UsageQuotaManager.resolveQuotaUnit 值域互指注释）。
        LOG.warn("nop.ai.gateway.cost-invalid-quota-unit:v={},fallback=token", v);
        return "token";
    }

    private static int charsPerToken() {
        Integer v = AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_CHARS_PER_TOKEN.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_CHARS_PER_TOKEN.getDefaultValue());
        if (v == null || v <= 0) {
            LOG.warn("nop.ai.gateway.cost-invalid-chars-per-token:v={},fallback=4", v);
            return 4;
        }
        return v;
    }

    private static long estimateOutputTokens() {
        Integer v = AppConfig.getConfigProvider()
                .getConfigValue(CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS.getName(),
                        CostConfigs.CFG_AI_GATEWAY_COST_ESTIMATE_OUTPUT_TOKENS.getDefaultValue());
        if (v == null || v <= 0) {
            LOG.warn("nop.ai.gateway.cost-invalid-estimate-output-tokens:v={},fallback=1024", v);
            return 1024L;
        }
        return v;
    }
}
