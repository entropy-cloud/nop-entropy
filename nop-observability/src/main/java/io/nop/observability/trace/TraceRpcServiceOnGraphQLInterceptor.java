/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.rpc.IRpcServiceInterceptor;
import io.nop.api.core.rpc.IRpcServiceInvocation;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * RPC-over-GraphQL 边界 span 拦截器（observability WI4，Plan 2622）。
 *
 * <p>经 biz-defaults 的 {@code ioc:collect-beans
 * name-prefix="nopRpcServiceOnGraphQLInterceptor_"} 装配（本计划为该链首 bean）。
 * 每次调用建内部 span：属性 tenantId/moduleId/bizMethod/rpc.*（形态约定见
 * {@link TraceAttributes}）；异常路 {@code recordError}；async 安全——span 在
 * {@code whenComplete} 回调中 end，不阻塞调用线程。</p>
 *
 * <p>覆盖面：ROOT 入站面（collect-beans 链）；{@code GraphQLEngine.makeRpcProxy}
 * 路径拦截器链为空（设计 §5 覆盖面裁定，见 Plan 2622）。</p>
 */
public class TraceRpcServiceOnGraphQLInterceptor implements IRpcServiceInterceptor {
    public static final TraceRpcServiceOnGraphQLInterceptor INSTANCE =
            new TraceRpcServiceOnGraphQLInterceptor();

    @Override
    public CompletionStage<ApiResponse<?>> interceptAsync(IRpcServiceInvocation inv) {
        String serviceMethod = inv.getServiceMethod();
        Map<String, Object> attributes = new HashMap<>();
        put(attributes, TraceAttributes.ATTR_TENANT_ID, TraceAttributes.currentTenantId());
        put(attributes, TraceAttributes.ATTR_MODULE_ID,
                TraceAttributes.moduleIdFromServiceMethod(serviceMethod));
        put(attributes, TraceAttributes.ATTR_BIZ_OBJECT,
                TraceAttributes.bizObjectFromServiceMethod(serviceMethod));
        put(attributes, TraceAttributes.ATTR_METHOD,
                TraceAttributes.methodFromServiceMethod(serviceMethod));
        put(attributes, TraceAttributes.ATTR_BIZ_METHOD, serviceMethod);
        put(attributes, TraceAttributes.ATTR_OPERATION_NAME, serviceMethod);
        put(attributes, TraceAttributes.ATTR_RPC_SERVICE, inv.getServiceName());
        put(attributes, TraceAttributes.ATTR_RPC_METHOD, serviceMethod);

        TraceScope scope = TraceFacadeProvider.instance().startSpan(serviceMethod, attributes);
        // proceedAsync 的同步段必须仍处于边界 span 下，下游同步建立的 child 才能拿到真实 parent。
        CompletionStage<ApiResponse<?>> stage;
        try {
            stage = inv.proceedAsync();
        } catch (RuntimeException | Error e) {
            scope.getSpan().recordError(e);
            scope.close();
            throw e;
        }
        scope.detach();
        return stage.whenComplete((ret, err) -> {
            if (err != null)
                scope.getSpan().recordError(err);
            scope.close();
        });
    }

    private static void put(Map<String, Object> attributes, String key, String value) {
        if (value != null && !value.isEmpty())
            attributes.put(key, value);
    }
}
