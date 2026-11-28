/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.context.BaseContext;
import io.nop.api.core.context.IContext;
import io.nop.core.context.IServiceContext;
import io.nop.core.context.ServiceContextImpl;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * 测试用服务上下文（plan 2597）：静态类型同时实现 {@code IServiceContext} 与
 * {@code IContext}（生产运行时上下文为 BaseContext 子类，天然两者兼备——测试以
 * 代理复刻该形态，interactionId=traceId 语义走真实 {@code getTraceId()}）。
 */
public final class TestTraceServiceContext {
    private TestTraceServiceContext() {
    }

    public static IServiceContext of(String traceId) {
        BaseContext base = new BaseContext();
        base.setTraceId(traceId);
        ServiceContextImpl service = new ServiceContextImpl();
        return (IServiceContext) Proxy.newProxyInstance(TestTraceServiceContext.class.getClassLoader(),
                new Class<?>[] {IServiceContext.class, IContext.class}, new DelegatingHandler(base, service));
    }

    private record DelegatingHandler(IContext base, ServiceContextImpl service) implements InvocationHandler {
        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(base, args);
            } catch (IllegalAccessException | InvocationTargetException e) {
                try {
                    return method.invoke(service, args);
                } catch (IllegalAccessException | InvocationTargetException e2) {
                    Throwable cause = (e2 instanceof InvocationTargetException ie) ? ie.getTargetException() : e2;
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class)
                        return Boolean.FALSE;
                    if (rt == int.class)
                        return 0;
                    if (rt == long.class)
                        return 0L;
                    if (rt.isPrimitive() || cause instanceof AbstractMethodError)
                        return null;
                    if (cause instanceof RuntimeException re)
                        throw re;
                    return null;
                }
            }
        }
    }
}
