package io.nop.ai.service.pricing;

import io.nop.ai.core.NopAiCoreException;
import io.nop.ai.core.model.AiPricingConfig;
import io.nop.ai.core.model.AiPricingModelModel;
import io.nop.ai.core.model.AiPricingProviderModel;
import io.nop.ai.core.model.AiPricingSlotModel;
import io.nop.ai.core.service.PricingConfigHelper;
import io.nop.api.core.annotations.biz.BizAction;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.core.context.IServiceContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 价格表只读管理面 BizModel（plan 2688 Phase 4，R4 裁定）。
 *
 * <p><b>形态裁定（R4）</b>：只读浏览 + 加载/校验错误结构化——校验逻辑唯一来源 =
 * {@link PricingConfigHelper} C1 加载时 fail-fast（经 {@link #loadValidatedPricing} 公共
 * 加载入口），本 BizModel 不重复实现第二套校验；加载抛 {@link NopAiCoreException} 时
 * 捕获并转为结构化错误返回（errorCode + message）供 AMIS 只读页展示——不 crash、
 * 不吞异常、不降级为空表。
 */
@BizModel("AiPricingAdmin")
public class AiPricingAdminBizModel {

    /**
     * 已解析价目表（provider 级缺省价 + model 级覆盖价，含 slot 表），或结构化校验错误。
     *
     * <p>成功形态：{@code items=[{provider, model(null=provider 级缺省), inputPrice,
     * outputPrice, priceUnit, slots=[{begin, end, multiplier, days}]}], total, note}；
     * {@code total=0} = 无定价表（opt-in 合法空态，非错误）。无命中 slot 的语义
     * （倍率 1.0）由页注释承载，见设计 D3。
     *
     * <p>错误形态：{@code error=true, errorCode, message}——C1 fail-fast 错误原样可见。
     */
    @BizAction
    public Map<String, Object> listPricing(IServiceContext context) {
        AiPricingConfig config;
        try {
            config = PricingConfigHelper.loadValidatedPricing();
        } catch (NopAiCoreException e) {
            // 结构化错误返回（非日志面）：错误码 + 描述 + 参数——不使用 getMessage()
            //（nop/no-log-getmessage 门禁口径：catch 内仅消息即视为丢栈；此处错误本身
            // 即展示目的，诊断字段由 errorCode/description/params 承载，不失真）。
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", true);
            error.put("errorCode", e.getErrorCode());
            error.put("description", e.getDescription());
            Map<String, Object> params = e.getParams();
            error.put("params", params == null ? Map.of() : new LinkedHashMap<>(params));
            return error;
        }

        List<Map<String, Object>> items = new ArrayList<>();
        if (config != null) {
            if (config.getProviders() != null) {
                for (AiPricingProviderModel p : config.getProviders()) {
                    items.add(pricingItem(p.getName(), null, p.getInputPrice(), p.getOutputPrice(),
                            p.getPriceUnit(), p.getSlots()));
                }
            }
            if (config.getModels() != null) {
                for (AiPricingModelModel m : config.getModels()) {
                    items.add(pricingItem(m.getProvider(), m.getModel(), m.getInputPrice(),
                            m.getOutputPrice(), m.getPriceUnit(), m.getSlots()));
                }
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", items.size());
        result.put("note", "Read-only view of the validated pricing config; slot multiplier "
                + "defaults to 1.0 when no slot matches (D3). Load-time validation is owned by "
                + "PricingConfigHelper (C1 fail-fast).");
        return result;
    }

    private static Map<String, Object> pricingItem(String provider, String model, double inputPrice,
                                                   double outputPrice, String priceUnit,
                                                   List<AiPricingSlotModel> slots) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("provider", provider);
        item.put("model", model);
        item.put("inputPrice", inputPrice);
        item.put("outputPrice", outputPrice);
        item.put("priceUnit", priceUnit);
        List<Map<String, Object>> slotMaps = new ArrayList<>();
        if (slots != null) {
            for (AiPricingSlotModel slot : slots) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("begin", slot.getBegin());
                s.put("end", slot.getEnd());
                s.put("multiplier", slot.getMultiplier());
                s.put("days", slot.getDays() == null ? null : String.join(",", slot.getDays()));
                slotMaps.add(s);
            }
        }
        item.put("slots", slotMaps);
        return item;
    }
}
