/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.decorator;

import io.nop.api.core.annotations.ioc.InjectValue;
import io.nop.biz.model.BizActionModel;
import io.nop.core.context.action.IServiceActionDecorator;
import io.nop.core.reflect.IFunctionModel;
import io.nop.observability.trace.TraceBizActionDecorator;

import java.util.List;

/**
 * biz action 触达 span 装饰器收集器（observability-analysis-fusion WI2，Plan 2634）。
 *
 * <p>壳实现在 nop-biz（实现本包 {@link IActionDecoratorCollector}；nop-observability
 * 反向实现会构成 Maven 依赖环），span 创建委托给 nop-observability 的
 * {@link TraceBizActionDecorator}，属性命名/口径以 {@code TraceAttributes} 为准（不复制）。</p>
 *
 * <p>开关 {@code nop.trace.biz-span.enabled}（缺省 true）：关闭时收集器不产出任何装饰器
 * ——显式配置语义，非静默吞没。经 biz-defaults 按 by-type collect 装配。</p>
 *
 * <p>覆盖面裁定：biz action（BizActionModel 与函数模型路径）均建 span；
 * {@link #collectDecorator(io.nop.biz.model.BizLoaderModel, List)} 保持接口 default 空实现
 * ——query loader 是字段级 data fetcher，非 biz action，不在触达 span 覆盖范围
 * （Plan 2634 显式裁定，非遗漏）。</p>
 */
public class TraceBizActionDecoratorCollector implements IActionDecoratorCollector {

    // plan 2646 Phase 3（T-2）：NopIoC 不注入 private 字段（ClassModelBuilder.discoverDeclaredFields
    // 对 private 直接 continue），可见性必须 ≥ protected，否则 @InjectValue 为死配置（plan 2646）。
    @InjectValue("@cfg:nop.trace.biz-span.enabled|true")
    protected boolean enabled = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public void collectDecorator(IFunctionModel funcModel, List<IServiceActionDecorator> decorators) {
        // 无 biz 标识的旧路径：bizObjName 重载（见下）由 BizObjectBuildHelper 传入，本方法不支持触达 span
    }

    @Override
    public void collectDecorator(BizActionModel actionModel, List<IServiceActionDecorator> decorators) {
        // 同上：触达 span 只走携带 bizObjName 的重载（Plan 2634 Key Decision 3）
    }

    @Override
    public void collectDecorator(String bizObjName, BizActionModel actionModel,
                                 List<IServiceActionDecorator> decorators) {
        if (!enabled || bizObjName == null || actionModel == null || actionModel.getName() == null)
            return;
        decorators.add(new TraceBizActionDecorator(bizObjName, actionModel.getName()));
    }

    @Override
    public void collectDecorator(String bizObjName, String actionName, IFunctionModel funcModel,
                                 List<IServiceActionDecorator> decorators) {
        if (!enabled || bizObjName == null)
            return;
        String name = actionName != null ? actionName
                : (funcModel != null ? funcModel.getName() : null);
        if (name == null)
            return;
        decorators.add(new TraceBizActionDecorator(bizObjName, name));
    }
}
