/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.intercept;

import io.nop.api.core.beans.FieldSelectionBean;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.action.IServiceAction;
import io.nop.core.context.action.IServiceActionDecorator;

/**
 * 服务边界织入装饰器（plan 2597 Phase 1）：实现 nop-core 既有
 * {@code IServiceActionDecorator} SPI（零 protected-area 变更），宿主接线形态归
 * 宿主集成 WI（plan Non-Goal 显式裁定）。快速路径 = 单次服务名解析 + 单次
 * {@link ServiceBoundaryChannel#hasTarget} 布尔判定，无帧对象构造。
 */
public class ServiceBoundaryActionDecorator implements IServiceActionDecorator {
    private final ServiceBoundaryChannel channel;
    private final ServiceBoundaryChannel.ServiceNameResolver nameResolver;

    public ServiceBoundaryActionDecorator(ServiceBoundaryChannel channel,
                                          ServiceBoundaryChannel.ServiceNameResolver nameResolver) {
        this.channel = channel;
        this.nameResolver = nameResolver;
    }

    @Override
    public int order() {
        return LOW_PRIORITY + 1000; // 晚于事务/缓存等业务装饰（NORMAL_PRIORITY 面），边界帧观测最终业务动作
    }

    @Override
    public IServiceAction decorate(IServiceAction action) {
        return new WrappedAction(action);
    }

    private final class WrappedAction implements IServiceAction {
        private final IServiceAction delegate;

        WrappedAction(IServiceAction delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object request, FieldSelectionBean selection, IServiceContext context) {
            String service = nameResolver.resolve(delegate);
            if (service == null || !channel.hasTarget(service))
                return delegate.invoke(request, selection, context);
            return channel.invokeIntercepted(service, delegate, request, selection, context);
        }
    }
}
