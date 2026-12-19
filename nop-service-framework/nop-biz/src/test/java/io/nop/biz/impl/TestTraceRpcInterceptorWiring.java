/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.biz.impl;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.ioc.BeanContainer;
import io.nop.api.core.rpc.IRpcService;
import io.nop.api.core.rpc.IRpcServiceInterceptor;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.observability.trace.TraceRpcServiceOnGraphQLInterceptor;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * observability WI4（Plan 2622）装配验证（guide 规则 23）：collect-beans 链收集到
 * 边界 span 拦截器，且 {@code nopRpcServiceOnGraphQL} 在运行时消费该链（拦截器实例
 * 在其拦截器列表中 + 调用走拦截链路径）。
 */
public class TestTraceRpcInterceptorWiring extends JunitBaseTestCase {

    @SuppressWarnings("unchecked")
    private List<IRpcServiceInterceptor> interceptorsOf(Object rpcServiceOnGraphQL) throws Exception {
        Class<?> clazz = rpcServiceOnGraphQL.getClass();
        while (clazz != null) {
            for (Field f : clazz.getDeclaredFields()) {
                if (List.class.isAssignableFrom(f.getType())
                        && f.getGenericType().getTypeName().contains("IRpcServiceInterceptor")) {
                    f.setAccessible(true);
                    return (List<IRpcServiceInterceptor>) f.get(rpcServiceOnGraphQL);
                }
            }
            clazz = clazz.getSuperclass();
        }
        throw new IllegalStateException("interceptor list field not found on " + rpcServiceOnGraphQL.getClass());
    }

    @Test
    public void testInterceptorWiredIntoCollectBeansChain() throws Exception {
        assertTrue(BeanContainer.instance().containsBean("nopRpcServiceOnGraphQLInterceptor_nopTrace"),
                "拦截器 bean 必须在 IoC 容器中（app-*.beans.xml 装载）");
        System.out.println("WI4-DEBUG registrar-bean-exists="
                + BeanContainer.instance().containsBean("nopObservabilityTraceFacadeRegistrar")
                + " interceptor-bean-exists="
                + BeanContainer.instance().containsBean("nopRpcServiceOnGraphQLInterceptor_nopTrace"));
        Object service = BeanContainer.instance().getBean("nopRpcServiceOnGraphQL");
        List<IRpcServiceInterceptor> interceptors = interceptorsOf(service);
        java.io.PrintStream err = System.err;
        err.println("WI4-DEBUG registrar-exists=" + BeanContainer.instance().containsBean("nopObservabilityTraceFacadeRegistrar")
                + " interceptor-bean-exists=" + BeanContainer.instance().containsBean("nopRpcServiceOnGraphQLInterceptor_nopTrace")
                + " list-size=" + interceptors.size() + " types=" + interceptors);

        assertTrue(interceptors.stream().anyMatch(i -> i instanceof TraceRpcServiceOnGraphQLInterceptor),
                "collect-beans 链必须收集到 WI4 边界 span 拦截器");
    }

    /**
     * 功能路：经拦截器链的真实调用零回归（拦截器 span 面不影响 biz 结果）。
     */
    @Test
    public void testRpcCallThroughChainUnchanged() {
        IRpcService rpcService = (IRpcService) BeanContainer.instance().getBean("nopRpcServiceOnGraphQL");
        ApiRequest<Map<String, Object>> request = new ApiRequest<>();
        request.setData(Map.of("id", "123"));
        ApiResponse<Map<String, Object>> response = (ApiResponse<Map<String, Object>>) rpcService.call("MyObject__get", request, null);
        assertEquals("{name=ret_123, status=null, extValue=ext_ret_123}", response.getData().toString());
    }
}
