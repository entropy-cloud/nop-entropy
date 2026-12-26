package io.nop.ai.core.model;

import io.nop.api.core.exceptions.NopException;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.core.resource.component.ResourceComponentManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * plan 2682 Phase 1：ai-pricing.xdef 注册 + pricing.xml 经
 * {@link ResourceComponentManager#loadComponentModel(String)} 加载为
 * {@link AiPricingConfig}（xdef 结构校验 + 基本字段读取）。
 *
 * <p>本 phase 只断言配置面结构语义；resolvePricing / slot 倍率解析属 Phase 2 helper，
 * 不在此实现（plan 2682 Phase 2）。
 */
public class TestAiPricingConfigLoad extends JunitBaseTestCase {

    @Test
    void loadValidPricingConfig() {
        AiPricingConfig config = (AiPricingConfig) ResourceComponentManager.instance()
                .loadComponentModel("/nop/ai/pricing/_default.pricing.xml");
        assertNotNull(config);

        // provider 级缺省价 + slot 倍率表
        assertEquals(1, config.getProviders().size());
        AiPricingProviderModel provider = config.getProviders().get(0);
        assertEquals("test-provider", provider.getName());
        assertEquals(Double.valueOf(1.0), provider.getInputPrice());
        assertEquals(Double.valueOf(2.0), provider.getOutputPrice());
        assertEquals("usd/1k-token", provider.getPriceUnit());
        assertNotNull(provider.getSlots());
        assertEquals(1, provider.getSlots().size());
        AiPricingSlotModel slot = provider.getSlots().get(0);
        assertEquals("00:00", slot.getBegin());
        assertEquals("08:00", slot.getEnd());
        assertEquals(Double.valueOf(0.5), slot.getMultiplier());
        // days 缺省 = 全周
        assertTrue(slot.getDays() == null || slot.getDays().isEmpty());

        // model 级覆盖价（覆盖 provider 缺省，Phase 2 helper 语义）
        assertEquals(1, config.getModels().size());
        AiPricingModelModel model = config.getModels().get(0);
        assertEquals("test-provider", model.getProvider());
        assertEquals("test-model", model.getModel());
        assertEquals(Double.valueOf(3.0), model.getInputPrice());
        assertEquals(Double.valueOf(4.0), model.getOutputPrice());
        assertEquals(1, model.getSlots().size());
        assertEquals("Mon", model.getSlots().get(0).getDays().iterator().next());
    }

    @Test
    void invalidStructureFailsWithReadableError() {
        // provider 缺必填属性 inputPrice → xdef 校验失败，错误信息可读（点名缺失属性）
        NopException ex = assertThrows(NopException.class, () -> ResourceComponentManager
                .instance().loadComponentModel("/nop/ai/pricing/test-invalid.pricing.xml"));
        String msg = ex.getMessage();
        assertNotNull(msg);
        assertTrue(msg.contains("inputPrice"),
                "error message should name the missing attribute, got: " + msg);
    }
}
