package io.nop.ai.core.service;

import io.nop.ai.core.NopAiCoreException;
import io.nop.ai.core.model.AiPricingSlotModel;
import io.nop.api.core.config.AppConfig;
import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.CoreConfigs;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static io.nop.ai.core.NopAiCoreErrors.ERR_AI_PRICING_INVALID_SLOT;
import static io.nop.ai.core.NopAiCoreErrors.ERR_AI_PRICING_SLOT_OVERLAP;
import static io.nop.ai.core.service.PricingConfigHelper.resolvePricing;
import static io.nop.ai.core.service.PricingConfigHelper.resolveSlotMultiplier;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2682 Phase 2：{@link PricingConfigHelper} 解析语义——
 * model 覆盖优先 / provider 缺省兜底 / 缺表 null 直通 ×3；
 * slot 命中（含 begin 不含 end）、days 过滤、跨午夜、无命中 1.0；
 * 重叠 / 负 multiplier 加载时 fail-fast（NopException，错误码 nop.err.ai.pricing-*）；
 * 时区变体；热更新冒烟（loadComponentModel 接线验证——改文件断言值变化）。
 *
 * <p>测试 fixture：src/test/resources/_vfs/nop/ai/pricing/_default.pricing.xml
 * （provider test-provider 1.0/2.0 + slot 00:00-08:00 ×0.5；model test-provider/test-model
 * 覆盖 3.0/4.0 + slot 22:00-23:00 days=Mon,Tue ×0.8）。
 * 2026-12-28 = Monday，2026-12-30 = Wednesday（断言所依赖的星期锚点）。
 */
public class TestPricingConfigHelper extends JunitBaseTestCase {

    private static final LocalDateTime MON_0030 = LocalDateTime.of(2026, 12, 28, 0, 30);
    private static final LocalDateTime MON_0800 = LocalDateTime.of(2026, 12, 28, 8, 0);
    private static final LocalDateTime MON_2230 = LocalDateTime.of(2026, 12, 28, 22, 30);
    private static final LocalDateTime WED_2230 = LocalDateTime.of(2026, 12, 30, 22, 30);

    private Integer prevRefreshInterval;

    @BeforeEach
    void disableRefreshThrottle() {
        // 规避 ResourceLoadingCache.checkChanged 的 refresh-min-interval 节流（缺省 100ms）：
        // 热更新冒烟在同毫秒级连续改/查文件，节流会吞掉第二次检查造成 flaky——置 0 并在
        // @AfterEach 恢复原值（plan Phase 2 item 明示的规避手法）。
        prevRefreshInterval = AppConfig.getConfigProvider().getConfigValue(
                CoreConfigs.CFG_COMPONENT_RESOURCE_REFRESH_MIN_INTERVAL.getName(), (Integer) null);
        AppConfig.getConfigProvider().updateConfigValue(
                CoreConfigs.CFG_COMPONENT_RESOURCE_REFRESH_MIN_INTERVAL, 0);
    }

    @AfterEach
    void restoreRefreshThrottle() {
        AppConfig.getConfigProvider().updateConfigValue(
                CoreConfigs.CFG_COMPONENT_RESOURCE_REFRESH_MIN_INTERVAL, prevRefreshInterval);
    }

    @Test
    void resolvePricingModelOverrideWins() {
        PricingConfigHelper.ResolvedPricing pricing = resolvePricing("test-provider", "test-model");
        assertNotNull(pricing);
        assertEquals("test-provider", pricing.getProvider());
        assertEquals("test-model", pricing.getModel(), "model 级覆盖命中时带 model 标识");
        assertEquals(3.0, pricing.getInputPrice());
        assertEquals(4.0, pricing.getOutputPrice());
        assertEquals(1, pricing.getSlots().size());
    }

    @Test
    void resolvePricingProviderDefaultFallback() {
        PricingConfigHelper.ResolvedPricing pricing = resolvePricing("test-provider", "no-such-model");
        assertNotNull(pricing);
        assertNull(pricing.getModel(), "provider 级缺省兜底时无 model 标识");
        assertEquals(1.0, pricing.getInputPrice());
        assertEquals(2.0, pricing.getOutputPrice());
        assertEquals("usd/1k-token", pricing.getPriceUnit());
    }

    @Test
    void resolvePricingAbsentTableIsNull() {
        // 缺表直通（D1）：未配置的 (provider, model) = 无成本视图 = null，不 fail。
        assertNull(resolvePricing("no-such-provider", "any-model"));
        assertNull(resolvePricing(null, null));
    }

    @Test
    void slotBeginHitsEndDoesNot() {
        PricingConfigHelper.ResolvedPricing pricing = resolvePricing("test-provider", "unused");
        assertNotNull(pricing);
        // 含 begin 不含 end：00:00 命中 0.5；08:00 不命中 = 1.0
        assertEquals(0.5, resolveSlotMultiplier(pricing, MON_0030));
        assertEquals(1.0, resolveSlotMultiplier(pricing, MON_0800));
        assertEquals(1.0, resolveSlotMultiplier(pricing, LocalDateTime.of(2026, 12, 28, 12, 0)),
                "无命中 slot = multiplier 1.0（D3）");
    }

    @Test
    void slotDaysFilter() {
        PricingConfigHelper.ResolvedPricing pricing = resolvePricing("test-provider", "test-model");
        assertNotNull(pricing);
        assertEquals(0.8, resolveSlotMultiplier(pricing, MON_2230), "days=Mon,Tue 命中");
        assertEquals(1.0, resolveSlotMultiplier(pricing, WED_2230), "days 不含 Wed = 不命中");
    }

    @Test
    void crossMidnightAndNoHit() {
        AiPricingSlotModel night = slot("23:30", "01:00", 0.3);
        // 跨午夜 = time >= begin 或 time < end
        assertEquals(0.3, resolveSlotMultiplier(List.of(night), LocalDateTime.of(2026, 12, 28, 23, 45)));
        assertEquals(0.3, resolveSlotMultiplier(List.of(night), LocalDateTime.of(2026, 12, 29, 0, 30)));
        assertEquals(1.0, resolveSlotMultiplier(List.of(night), LocalDateTime.of(2026, 12, 29, 1, 0)),
                "end 排他：跨午夜区间 end 时刻不命中");
        assertEquals(1.0, resolveSlotMultiplier(List.of(night), LocalDateTime.of(2026, 12, 28, 12, 0)));
    }

    @Test
    void emptyOrNullSlotsAndNullTimeAreDirectPass() {
        // 零回归直通钉子：无 slots / 无时刻 = 恒 1.0
        assertEquals(1.0, resolveSlotMultiplier((PricingConfigHelper.ResolvedPricing) null, MON_0030));
        assertEquals(1.0, resolveSlotMultiplier((List<AiPricingSlotModel>) null, MON_0030));
        assertEquals(1.0, resolveSlotMultiplier(List.of(), MON_0030));
        assertEquals(1.0, resolveSlotMultiplier(List.of(slot("00:00", "08:00", 0.5)), null));
        AiPricingSlotModel noMultiplier = slot("00:00", "08:00", null);
        assertEquals(1.0, resolveSlotMultiplier(List.of(noMultiplier), MON_0030),
                "multiplier 缺省（未配置）= 1.0");
    }

    @Test
    void timezoneVariantShiftsHitWindow() {
        PricingConfigHelper.ResolvedPricing pricing = resolvePricing("test-provider", "unused");
        assertNotNull(pricing);
        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        // 2026-12-27T23:00Z：UTC 本地 23:00（不命中 00:00-08:00）；上海本地周一 07:00（命中）
        Instant instant = Instant.parse("2026-12-27T23:00:00Z");
        ZonedDateTime zdt = instant.atZone(shanghai);
        assertEquals(0.5, resolveSlotMultiplier(pricing, zdt), "时区折算后命中闲时段");
        assertEquals(1.0, resolveSlotMultiplier(pricing, instant, ZoneId.of("UTC")),
                "同一时刻按 UTC 折算不命中");
        assertEquals(0.5, resolveSlotMultiplier(pricing, instant, shanghai), "Instant+ZoneId 变体");
    }

    @Test
    void overlappingSlotsFailFastAtLoad() {
        // 加载时 fail-fast：fixture 自身合法，这里用程序构造的非法表走 validateSlots 直检
        // （同一校验入口由 resolvePricing → loadPricing 对全配置执行）。
        List<AiPricingSlotModel> bad = List.of(
                slot("00:00", "08:00", 0.5),
                slot("07:00", "09:00", 1.0));
        NopException e = assertThrows(NopAiCoreException.class,
                () -> PricingConfigHelper.validateSlots("test-owner", bad));
        assertEquals(ERR_AI_PRICING_SLOT_OVERLAP.getErrorCode(), e.getErrorCode(),
                "重叠 slot 必须显式抛 pricing-slot-overlap，不静默吞");
        assertTrue(e.getMessage().contains("07:00"), "错误信息可读（点名重叠区间）");
    }

    @Test
    void crossMidnightOverlapAlsoFails() {
        List<AiPricingSlotModel> bad = List.of(
                slot("22:00", "02:00", 0.5),
                slot("01:00", "05:00", 1.0));
        assertThrows(NopAiCoreException.class,
                () -> PricingConfigHelper.validateSlots("test-owner", bad),
                "跨午夜展开段与普通段重叠同样 fail-fast");
    }

    @Test
    void negativeMultiplierFailsFast() {
        NopException e = assertThrows(NopAiCoreException.class,
                () -> PricingConfigHelper.validateSlots("test-owner",
                        List.of(slot("00:00", "08:00", -0.5))));
        assertEquals(ERR_AI_PRICING_INVALID_SLOT.getErrorCode(), e.getErrorCode());
    }

    @Test
    void unparsableTimeOrDayFailsFast() {
        assertThrows(NopAiCoreException.class,
                () -> PricingConfigHelper.validateSlots("test-owner",
                        List.of(slot("0:0", "08:00", 0.5))),
                "非法 HH:mm 在校验期 fail-fast");
        AiPricingSlotModel badDay = slot("00:00", "08:00", 0.5);
        badDay.setDays(Set.of("Noday"));
        assertThrows(NopAiCoreException.class,
                () -> resolveSlotMultiplier(List.of(badDay), MON_0030),
                "无法识别的星期 token 显式抛错");
    }

    @Test
    void daysDisjointSameRangeIsLegal() {
        // days 完全错开的同区间 slot 合法（Mon 闲时价 vs 其余日原价的现实形态）
        AiPricingSlotModel mon = slot("00:00", "08:00", 0.5);
        mon.setDays(new HashSet<>(List.of("Mon")));
        AiPricingSlotModel rest = slot("00:00", "08:00", 1.0);
        rest.setDays(new HashSet<>(List.of("Tue", "Wed", "Thu", "Fri", "Sat", "Sun")));
        PricingConfigHelper.validateSlots("test-owner", List.of(mon, rest));
    }

    @Test
    void hotReloadWiringViaLoadComponentModel() throws Exception {
        // 接线验证（plan Exit Criteria）：helper 确经 loadComponentModel 读取 VFS——
        // 改 target/test-classes 下的 VFS 文件内容后再次 resolve 断言值变化。
        // 节流已在 @BeforeEach 置 0。
        //
        // 裁定（复验教训）：「文件挪开 → null」的直通断言不用 move-aside 实现——VFS 资源
        // 层对挪开后的路径存在负缓存，恢复文件后立即可 resolve 会拿到陈旧的不存在态
        // （job-17/-44 两轮复验同一 flaky）。改用配置键覆盖指向不存在路径表达同一语义
        // （helper 的守卫与路径均由该键驱动，等价且确定性）；热更新只做单向改内容。
        File targetFile = new File(
                "target/test-classes/_vfs/nop/ai/pricing/_default.pricing.xml");
        assertTrue(targetFile.exists(), "fixture must be on test classpath VFS");
        byte[] original = Files.readAllBytes(targetFile.toPath());
        var configProvider = AppConfig.getConfigProvider();

        try {
            // 直通形态：配置路径不存在 → null（opt-in 零回归守卫，路径由配置键驱动）
            // 覆盖键为纯字符串键（非 IConfigReference），走 assignConfigValue(String,Object)
            configProvider.assignConfigValue(PricingConfigHelper.CFG_AI_PRICING_CONFIG_PATH,
                    "/nop/ai/pricing/no-such-file.pricing.xml");
            assertNull(resolvePricing("test-provider", "test-model"),
                    "absent pricing file must resolve to null (zero-regression)");
        } finally {
            configProvider.assignConfigValue(PricingConfigHelper.CFG_AI_PRICING_CONFIG_PATH,
                    PricingConfigHelper.PRICING_CONFIG_PATH);
        }

        // 热更新：改内容（inputPrice 1.0 → 9.5）后再次 resolve 返回新值。
        // 复验裁定（job-17/-44/-81 三轮证据）：测试 classpath VFS 的组件资源解析到
        // src/test/resources 根（非 target/test-classes），只改 target 不生效——
        // src 与 target 两份副本须同时改写，finally 中同时恢复。
        File srcFile = new File("src/test/resources/_vfs/nop/ai/pricing/_default.pricing.xml");
        byte[] srcOriginal = Files.readAllBytes(srcFile.toPath());
        String modified = new String(original, StandardCharsets.UTF_8)
                .replace("inputPrice=\"1.0\"", "inputPrice=\"9.5\"");
        assertTrue(modified.contains("9.5"), "fixture contains override price");
        try {
            Files.write(targetFile.toPath(), modified.getBytes(StandardCharsets.UTF_8));
            Files.write(srcFile.toPath(), modified.getBytes(StandardCharsets.UTF_8));
            PricingConfigHelper.ResolvedPricing pricing = resolvePricing("test-provider", "unused");
            assertNotNull(pricing);
            assertEquals(9.5, pricing.getInputPrice(),
                    "check-changed 热更新：修改文件后 resolve 必须返回新值");
        } finally {
            // 无论断言成败都恢复原内容（不污染后续测试 / src 与 target 目录状态）
            Files.write(targetFile.toPath(), original);
            Files.write(srcFile.toPath(), srcOriginal);
        }
    }

    private static AiPricingSlotModel slot(String begin, String end, Double multiplier) {
        AiPricingSlotModel slot = new AiPricingSlotModel();
        slot.setBegin(begin);
        slot.setEnd(end);
        slot.setMultiplier(multiplier);
        return slot;
    }
}
