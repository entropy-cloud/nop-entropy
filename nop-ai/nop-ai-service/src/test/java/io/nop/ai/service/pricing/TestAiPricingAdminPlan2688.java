package io.nop.ai.service.pricing;

import io.nop.api.core.config.AppConfig;
import io.nop.api.core.ioc.IBeanContainer;
import io.nop.core.CoreConstants;
import io.nop.core.initialize.CoreInitialization;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.ioc.loader.AppBeanContainerLoader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2688 Phase 4（rule #25 + 接线验证 rule #23）：价格表只读管理面。
 * ① 合法配置 → 表数据输出（provider 缺省价 + model 覆盖价 + slot 字段透传）；
 * ② 非法 slot（重叠/负倍率）→ C1 fail-fast 错误结构化返回（error/errorCode/message），
 * 不 crash、不降级为空表——校验唯一来源 = PricingConfigHelper（接线验证：action 真调
 * 加载入口，异常码为 ERR_AI_PRICING_INVALID_SLOT / SLOT_OVERLAP 原样可见）；
 * ③ 无定价表 → total=0 合法空态（opt-in）；④ bean 注册接线（真实 IoC 容器解析）。
 */
public class TestAiPricingAdminPlan2688 {

    private static final String CFG_KEY = io.nop.ai.core.service.PricingConfigHelper.CFG_AI_PRICING_CONFIG_PATH;
    private static final String DEFAULT_VALUE = io.nop.ai.core.service.PricingConfigHelper.PRICING_CONFIG_PATH;

    private final AiPricingAdminBizModel biz = new AiPricingAdminBizModel();

    @BeforeAll
    static void init() {
        CoreInitialization.initializeTo(CoreConstants.INITIALIZER_PRIORITY_REGISTER_COMPONENT);
    }

    @AfterAll
    static void destroy() {
        CoreInitialization.destroy();
    }

    @AfterEach
    void restoreConfig() {
        AppConfig.getConfigProvider().assignConfigValue(CFG_KEY, DEFAULT_VALUE);
    }

    private void useFixture(String path) {
        AppConfig.getConfigProvider().assignConfigValue(CFG_KEY, path);
    }

    @Test
    void legalConfig_tableDataOutput() {
        useFixture("/nop/ai/pricing/test-legal.pricing.xml");
        Map<String, Object> result = biz.listPricing(null);

        assertNull(result.get("error"), "合法配置无错误结构");
        assertEquals(2, result.get("total"), "provider 缺省价 + model 覆盖价 = 2 行");
        assertNotNull(result.get("note"), "口径声明（只读 / 校验归属 C1）");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) result.get("items");

        Map<String, Object> providerRow = items.stream()
                .filter(i -> i.get("model") == null).findFirst().orElseThrow();
        assertEquals("p-a", providerRow.get("provider"));
        assertEquals(1.0, providerRow.get("inputPrice"));
        assertEquals(2.0, providerRow.get("outputPrice"));
        assertEquals("usd/1k-token", providerRow.get("priceUnit"));
        assertEquals(1, ((List<?>) providerRow.get("slots")).size());
        @SuppressWarnings("unchecked")
        Map<String, Object> slot = (Map<String, Object>) ((List<?>) providerRow.get("slots")).get(0);
        assertEquals("00:00", slot.get("begin"));
        assertEquals("08:00", slot.get("end"));
        assertEquals(0.5, slot.get("multiplier"));
        assertNull(slot.get("days"), "缺省全周 = days null");

        Map<String, Object> modelRow = items.stream()
                .filter(i -> "m-1".equals(i.get("model"))).findFirst().orElseThrow();
        assertEquals("p-a", modelRow.get("provider"));
        assertEquals(3.0, modelRow.get("inputPrice"));
        @SuppressWarnings("unchecked")
        Map<String, Object> mSlot = (Map<String, Object>) ((List<?>) modelRow.get("slots")).get(0);
        assertEquals("Mon,Tue", mSlot.get("days"), "days 集合逗号串透传");
        assertEquals(0.8, mSlot.get("multiplier"));
    }

    @Test
    void invalidSlotOverlap_structuredError_noCrash() {
        useFixture("/nop/ai/pricing/test-invalid-overlap.pricing.xml");
        Map<String, Object> result = biz.listPricing(null);

        assertEquals(Boolean.TRUE, result.get("error"), "非法配置 → 结构化错误，不 crash");
        assertEquals("nop.err.ai.pricing-slot-overlap", result.get("errorCode"),
                "C1 fail-fast 错误码原样可见（SLOT_OVERLAP）");
        assertNotNull(result.get("description"));
        assertNull(result.get("items"), "不降级为空表");
        assertNotNull(result.get("params"), "detail 参数结构化");
    }

    @Test
    void invalidMultiplier_structuredError_noCrash() {
        useFixture("/nop/ai/pricing/test-invalid-multiplier.pricing.xml");
        Map<String, Object> result = biz.listPricing(null);

        assertEquals(Boolean.TRUE, result.get("error"));
        assertEquals("nop.err.ai.pricing-invalid-slot", result.get("errorCode"),
                "负倍率 → ERR_AI_PRICING_INVALID_SLOT 原样可见");
        assertNotNull(result.get("description"));
    }

    @Test
    void absentConfig_emptyState_totalZero() {
        useFixture("/nop/ai/pricing/no-such-file.pricing.xml");
        Map<String, Object> result = biz.listPricing(null);

        assertNull(result.get("error"));
        assertEquals(0, result.get("total"), "无定价表 = opt-in 合法空态（非错误）");
        assertNotNull(result.get("items"));
    }

    @Test
    void pricingAdminBean_resolvesInIoCContainer() {
        IResource resource = VirtualFileSystem.instance().getResource(
                "/test/beans/test-ai-pricing-admin.beans.xml");
        assertTrue(resource.exists(), "test beans resource exists");
        IBeanContainer container = new AppBeanContainerLoader()
                .loadFromResource("test-ai-pricing-admin", resource);
        container.start();
        try {
            Object bean = container.getBean("nopAiPricingAdminBizModel");
            assertNotNull(bean);
            assertTrue(bean instanceof AiPricingAdminBizModel,
                    "价格表管理面 bean 真实注册可解析（与 app-service.beans.xml 生产注册同型）");
        } finally {
            container.stop();
        }
    }
}
