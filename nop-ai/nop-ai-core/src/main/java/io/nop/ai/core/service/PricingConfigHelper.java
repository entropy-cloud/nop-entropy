package io.nop.ai.core.service;

import io.nop.ai.core.NopAiCoreErrors;
import io.nop.ai.core.NopAiCoreException;
import io.nop.ai.core.model.AiPricingConfig;
import io.nop.ai.core.model.AiPricingModelModel;
import io.nop.ai.core.model.AiPricingProviderModel;
import io.nop.ai.core.model.AiPricingSlotModel;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.component.ResourceComponentManager;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static io.nop.ai.core.NopAiCoreErrors.ARG_DETAIL;

/**
 * Cost-aware 定价配置解析 helper（plan 2682 Phase 2，设计 D1/D3/D10：
 * ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md）。
 *
 * <p>守卫结构与 {@link LlmConfigHelper}（model-class 先例）逐字同构：
 * <ul>
 *   <li>VFS 未初始化 → null（直通）；</li>
 *   <li>配置文件不存在 → null（opt-in：无定价表 = 无成本视图 = 零回归直通，D1）；</li>
 *   <li>空 providers → null；</li>
 *   <li>(provider, model) 未命中 → null（缺表候选不参与成本排序，不 fail——计价缺失
 *       不构成不可用，D1 拒绝项）。</li>
 * </ul>
 *
 * <p>模块归属裁定（plan review #5）：本 helper 只接收 {@link LocalDateTime} 与
 * with-timezone 变体（{@code ZonedDateTime} / {@code Instant+ZoneId}）；
 * {@code nop.ai.gateway.cost.timezone} 配置键的读取留给 gateway 侧（C4/C5 承接），
 * nop-ai-core 不消费 {@code nop.ai.gateway.*} 命名空间。
 *
 * <p>slot 表完整性校验采用「加载时执行」的最简实现（plan 授权的两种形态之一）：
 * 每次 {@link #loadPricing()} 读取 config 后即校验全部 slot 表（重叠 fail-fast、
 * multiplier >= 0、HH:mm 可解析）。config 本体经 loadComponentModel 缓存，校验本身
 * O(slots) 且配置面很小，无需额外缓存结论层。
 */
public class PricingConfigHelper {

    /**
     * 定价声明默认配置路径（plan 2682 Phase 1，ai-pricing.xdef xdoc 裁定）。
     * opt-in：文件缺省 = 无定价视图 = 零回归直通。
     */
    public static final String PRICING_CONFIG_PATH = "/nop/ai/pricing/_default.pricing.xml";

    /**
     * 可覆盖配置键（命名同 {@code LlmConfigHelper.CFG_LLM_MODEL_CLASS_CONFIG_PATH} 先例；
     * nop.ai.core 命名空间——gateway 侧的 nop.ai.gateway.cost.* 键不在本 helper 消费范围）。
     */
    public static final String CFG_AI_PRICING_CONFIG_PATH = "nop.ai.core.pricing-config-path";

    /**
     * 无命中 slot 的缺省倍率（设计 D3：无命中 = multiplier 1.0）。
     */
    public static final double DEFAULT_MULTIPLIER = 1.0;

    private PricingConfigHelper() {
    }

    static String pricingConfigPath() {
        return AppConfig.getConfigProvider().getConfigValue(CFG_AI_PRICING_CONFIG_PATH, PRICING_CONFIG_PATH);
    }

    /**
     * 命中价视图：model 级覆盖优先、provider 级缺省兜底后的统一只读快照
     * （两类声明节点无公共基类，故以本视图承载解析结果；字段语义同 xdef）。
     */
    public static final class ResolvedPricing {
        private final String provider;
        private final String model;
        private final double inputPrice;
        private final double outputPrice;
        private final String priceUnit;
        private final List<AiPricingSlotModel> slots;

        ResolvedPricing(String provider, String model, double inputPrice, double outputPrice,
                        String priceUnit, List<AiPricingSlotModel> slots) {
            this.provider = provider;
            this.model = model;
            this.inputPrice = inputPrice;
            this.outputPrice = outputPrice;
            this.priceUnit = priceUnit;
            this.slots = slots == null ? Collections.emptyList()
                    : Collections.unmodifiableList(slots);
        }

        public String getProvider() {
            return provider;
        }

        /** model 级覆盖时非 null；provider 级缺省命中时为 null。 */
        public String getModel() {
            return model;
        }

        public double getInputPrice() {
            return inputPrice;
        }

        public double getOutputPrice() {
            return outputPrice;
        }

        /** 可选计价单位名；未配置时 null。 */
        public String getPriceUnit() {
            return priceUnit;
        }

        /** 有序 slot 表（unmodifiable view，可能为空 list = 恒 1.0 倍率）。 */
        public List<AiPricingSlotModel> getSlots() {
            return slots;
        }
    }

    /**
     * plan 2688 Phase 4 R4：管理面只读加载入口——与 {@link #resolvePricing} 同源守卫
     * （VFS 未初始化 / 文件不存在 / 空 providers → null = opt-in 合法空态），加载后对
     * 全量 slot 表执行 C1 加载时校验。管理页不重复实现校验逻辑。
     *
     * @return 全量定价配置；无定价表时 <b>null</b>（合法空态，非异常）。
     * @throws NopAiCoreException 配置存在但 slot 表非法（重叠 / 负 multiplier /
     *                            HH:mm 不可解析）——加载时 fail-fast，原样上抛。
     */
    public static AiPricingConfig loadValidatedPricing() {
        return loadPricing();
    }

    /**
     * 解析 (provider, model) 命中价：model 级覆盖优先，provider 级缺省兜底。
     *
     * @return 命中价视图；无定价表 / 未命中（缺表直通，D1）/ 空配置时返回 <b>null</b>
     * （调用方沿用现状行为，不 fail）。
     * @throws NopAiCoreException 配置已存在但 slot 表非法（重叠 / 负 multiplier /
     *                            HH:mm 不可解析）——加载时 fail-fast，不静默吞。
     */
    public static ResolvedPricing resolvePricing(String provider, String model) {
        if (StringHelper.isEmpty(provider)) {
            return null; // 无 provider 键 = 无法命中任何价（缺表直通，非异常）
        }
        AiPricingConfig config = loadPricing();
        if (config == null) {
            return null;
        }
        // model 级覆盖优先（声明顺序，首个命中）。
        if (StringHelper.isNotEmpty(model) && config.getModels() != null) {
            for (AiPricingModelModel m : config.getModels()) {
                if (provider.equals(m.getProvider()) && model.equals(m.getModel())) {
                    validateSlots(m.getProvider() + ":" + m.getModel(), m.getSlots());
                    return new ResolvedPricing(m.getProvider(), m.getModel(),
                            m.getInputPrice(), m.getOutputPrice(), m.getPriceUnit(), m.getSlots());
                }
            }
        }
        if (config.getProviders() != null) {
            for (AiPricingProviderModel p : config.getProviders()) {
                if (provider.equals(p.getName())) {
                    validateSlots(p.getName(), p.getSlots());
                    return new ResolvedPricing(p.getName(), null,
                            p.getInputPrice(), p.getOutputPrice(), p.getPriceUnit(), p.getSlots());
                }
            }
        }
        // 缺表直通（D1）：无成本视图，零回归。
        return null;
    }

    /**
     * 便捷重载：直接对已解析价取当前时刻倍率（pricing 为 null = 无成本视图 = 1.0）。
     */
    public static double resolveSlotMultiplier(ResolvedPricing pricing, LocalDateTime time) {
        if (pricing == null) {
            return DEFAULT_MULTIPLIER;
        }
        return resolveSlotMultiplier(pricing.getSlots(), time);
    }

    /**
     * 时区变体：调用方按自身时区键（如 gateway 的 nop.ai.gateway.cost.timezone，D10）
     * 折算出 {@link ZonedDateTime} 后传入；内部取其本地时刻做 slot 命中。
     */
    public static double resolveSlotMultiplier(ResolvedPricing pricing, ZonedDateTime time) {
        return resolveSlotMultiplier(pricing, time == null ? null : time.toLocalDateTime());
    }

    /**
     * 时区变体（Instant + ZoneId 形态）。
     */
    public static double resolveSlotMultiplier(ResolvedPricing pricing, Instant instant, ZoneId zone) {
        if (instant == null || zone == null) {
            return resolveSlotMultiplier(pricing, (LocalDateTime) null);
        }
        return resolveSlotMultiplier(pricing, LocalDateTime.ofInstant(instant, zone));
    }

    /**
     * slot 倍率命中（设计 D3）：
     * <ul>
     *   <li>有序 list，首个命中胜出；</li>
     *   <li>HH:mm 区间含 begin 不含 end；begin > end = 跨午夜区间（time >= begin 或
     *       time < end）；begin == end = 空区间（永不命中）；</li>
     *   <li>days 缺省（null/空）= 全周；否则按星期过滤（Mon..Sun 缩写，大小写不敏感）；</li>
     *   <li>无命中 / slots 为空 / time 为 null = {@link #DEFAULT_MULTIPLIER}。</li>
     * </ul>
     * 纯函数，只依赖传入参数（null slots 直通 1.0——零回归钉子形态）。
     */
    public static double resolveSlotMultiplier(List<AiPricingSlotModel> slots, LocalDateTime time) {
        if (slots == null || slots.isEmpty() || time == null) {
            return DEFAULT_MULTIPLIER;
        }
        for (AiPricingSlotModel slot : slots) {
            if (hits(slot, time)) {
                Double multiplier = slot.getMultiplier();
                return multiplier == null ? DEFAULT_MULTIPLIER : multiplier;
            }
        }
        return DEFAULT_MULTIPLIER;
    }

    /**
     * 返回命中的 slot（含 begin 不含 end / days 过滤 / 跨午夜，语义同
     * {@link #resolveSlotMultiplier(List, LocalDateTime)}）；无命中 → null。
     * 供 gateway 侧 slot tag（格式 begin-end×mult）重解析使用（plan 2685 review F5）。
     */
    public static AiPricingSlotModel matchedSlot(List<AiPricingSlotModel> slots, LocalDateTime time) {
        if (slots == null || time == null) {
            return null;
        }
        for (AiPricingSlotModel slot : slots) {
            if (hits(slot, time)) {
                return slot;
            }
        }
        return null;
    }

    private static boolean hits(AiPricingSlotModel slot, LocalDateTime time) {
        if (!dayMatches(slot.getDays(), time.getDayOfWeek())) {
            return false;
        }
        LocalTime begin = LocalTime.parse(slot.getBegin());
        LocalTime end = LocalTime.parse(slot.getEnd());
        LocalTime t = time.toLocalTime();
        int cmp = begin.compareTo(end);
        if (cmp == 0) {
            return false; // 空区间永不命中
        }
        if (cmp < 0) {
            return !t.isBefore(begin) && t.isBefore(end); // 含 begin 不含 end
        }
        // 跨午夜：[begin, 24:00) + [00:00, end)
        return !t.isBefore(begin) || t.isBefore(end);
    }

    private static boolean dayMatches(Set<String> days, DayOfWeek day) {
        if (days == null || days.isEmpty()) {
            return true; // 缺省全周
        }
        for (String raw : days) {
            if (matchesDay(raw, day)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesDay(String raw, DayOfWeek day) {
        if (StringHelper.isEmpty(raw)) {
            return false;
        }
        String token = raw.trim().toLowerCase(Locale.ROOT);
        for (DayOfWeek d : DayOfWeek.values()) {
            // Mon..Sun 缩写与 Monday..Sunday 全名均接受（前缀匹配）
            if (token.equals(d.name().toLowerCase(Locale.ROOT))
                    || d.name().toLowerCase(Locale.ROOT).startsWith(token)) {
                return d == day;
            }
        }
        throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_PRICING_INVALID_SLOT)
                .param(ARG_DETAIL, "unparsable day token '" + raw + "'");
    }

    /**
     * 加载定价配置（三重守卫同 LlmConfigHelper 先例），命中任何 provider/model 前
     * 对全量 slot 表做完整性校验（加载时 fail-fast——见类注释最简实现裁定）。
     */
    private static AiPricingConfig loadPricing() {
        if (!VirtualFileSystem.isInitialized()) {
            return null;
        }
        // opt-in：文件缺省 = 无定价视图 = 零回归（非异常——合法状态）。
        String path = pricingConfigPath();
        if (!VirtualFileSystem.instance().getResource(path).exists()) {
            return null;
        }
        AiPricingConfig config = (AiPricingConfig) ResourceComponentManager.instance()
                .loadComponentModel(path);
        if (config == null || config.getProviders() == null || config.getProviders().isEmpty()) {
            return null;
        }
        // 加载时全量校验（provider 级 + model 级）——非法配置 fail-fast，不静默吞。
        for (AiPricingProviderModel p : config.getProviders()) {
            validateSlots(p.getName(), p.getSlots());
        }
        if (config.getModels() != null) {
            for (AiPricingModelModel m : config.getModels()) {
                validateSlots(m.getProvider() + ":" + m.getModel(), m.getSlots());
            }
        }
        return config;
    }

    /**
     * slot 表完整性校验（加载时执行）：
     * <ul>
     *   <li>begin/end 必须是合法 HH:mm（{@link LocalTime#parse}）；</li>
     *   <li>multiplier 若配置不得为负（NaN/无穷同拒）；</li>
     *   <li>同一 slot 表内任意两个 slot 的有效时间区间不得重叠（跨午夜区间展开为
     *       [begin,24:00)+[0,end) 两段后比较）；days 判定：双方 days 集合可同时命中
     *       某个星期（一方缺省全周即视为可重叠）才算重叠——days 完全错开的同区间
     *       slot（如 Mon 闲时价 vs 其余日原价）合法。</li>
     * </ul>
     */
    static void validateSlots(String owner, List<AiPricingSlotModel> slots) {
        if (slots == null) {
            return;
        }
        List<Segment> segments = new ArrayList<>(slots.size());
        for (AiPricingSlotModel slot : slots) {
            if (StringHelper.isEmpty(slot.getBegin()) || StringHelper.isEmpty(slot.getEnd())) {
                throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_PRICING_INVALID_SLOT)
                        .param(ARG_DETAIL, owner + ": slot begin/end required");
            }
            LocalTime begin;
            LocalTime end;
            try {
                begin = LocalTime.parse(slot.getBegin());
                end = LocalTime.parse(slot.getEnd());
            } catch (Exception e) {
                throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_PRICING_INVALID_SLOT, e)
                        .param(ARG_DETAIL, owner + ": unparsable HH:mm '"
                                + slot.getBegin() + "'-'" + slot.getEnd() + "'");
            }
            Double multiplier = slot.getMultiplier();
            if (multiplier != null && !(multiplier >= 0 && Double.isFinite(multiplier))) {
                throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_PRICING_INVALID_SLOT)
                        .param(ARG_DETAIL, owner + ": multiplier must be >= 0, got " + multiplier);
            }
            if (begin.compareTo(end) == 0) {
                segments.add(new Segment(slot, LocalTime.MIDNIGHT, LocalTime.MAX, true));
                continue; // 空区间不参与重叠
            }
            if (begin.isBefore(end)) {
                segments.add(new Segment(slot, begin, end, false));
            } else {
                // 跨午夜展开为两段
                segments.add(new Segment(slot, begin, LocalTime.MAX, true));
                segments.add(new Segment(slot, LocalTime.MIDNIGHT, end, false));
            }
        }
        for (int i = 0; i < segments.size(); i++) {
            for (int j = i + 1; j < segments.size(); j++) {
                Segment a = segments.get(i);
                Segment b = segments.get(j);
                if (a.overlaps(b) && daysCompatible(a.slot, b.slot)) {
                    throw new NopAiCoreException(NopAiCoreErrors.ERR_AI_PRICING_SLOT_OVERLAP)
                            .param(ARG_DETAIL, owner + ": '" + a.slot.getBegin() + "'-'" + a.slot.getEnd()
                                    + "' overlaps '" + b.slot.getBegin() + "'-'" + b.slot.getEnd() + "'");
                }
            }
        }
    }

    private static boolean daysCompatible(AiPricingSlotModel a, AiPricingSlotModel b) {
        Set<String> da = a.getDays();
        Set<String> db = b.getDays();
        if (da == null || da.isEmpty() || db == null || db.isEmpty()) {
            return true; // 一方全周 = 必然可同日
        }
        for (DayOfWeek d : DayOfWeek.values()) {
            boolean aHit = da.stream().anyMatch(t -> matchesDay(t, d));
            boolean bHit = db.stream().anyMatch(t -> matchesDay(t, d));
            if (aHit && bHit) {
                return true;
            }
        }
        return false;
    }

    /** end 为排他上界；MAX 表示含 23:59:59.999999999（24:00 排他形态）。 */
    private record Segment(AiPricingSlotModel slot, LocalTime begin, LocalTime end, boolean toMidnight) {
        boolean overlaps(Segment other) {
            boolean thisEndsAtMidnight = toMidnight;
            boolean otherEndsAtMidnight = other.toMidnight;
            if (thisEndsAtMidnight && otherEndsAtMidnight) {
                return true;
            }
            if (thisEndsAtMidnight) {
                // [begin,24:00) 与 [other.begin, other.end)：other.end 落到 begin 之后即重叠
                return other.end.isAfter(begin);
            }
            if (otherEndsAtMidnight) {
                return end.isAfter(other.begin);
            }
            return begin.isBefore(other.end) && other.begin.isBefore(end);
        }
    }
}
