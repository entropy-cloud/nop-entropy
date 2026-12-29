/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.trace.NoopTraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import io.nop.core.context.action.IServiceAction;
import io.nop.core.context.action.IServiceActionDecorator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/**
 * biz action 触达 span 装饰器（observability-analysis-fusion WI2，Plan 2634）。
 *
 * <p>由 nop-biz 的 {@code TraceBizActionDecoratorCollector} 在 build 期构造并挂入
 * 装饰链，因此覆盖所有调用收口路径（GraphQL fetcher、本地
 * {@code BizObjectImpl.method_invoke}、proxy）——补齐 WI4 RPC 入站拦截器
 * （{@link TraceRpcServiceOnGraphQLInterceptor}）不覆盖的本地调用触达假阴性缺口。</p>
 *
 * <p>span 名为 {@code {bizObj}__{action}}；属性沿用 {@link TraceAttributes} 约定
 * （bizObject/method/bizMethod/operationName/moduleId/tenantId/requestId），异常路 {@code recordError}；async action 在
 * {@code whenComplete} 回调中 end，不阻塞调用线程。与入站边界 span 属父子嵌套
 * （本装饰器在 action 层），一次调用一个 action span，不重复包装。</p>
 */
public class TraceBizActionDecorator implements IServiceActionDecorator {
    static final Logger LOG = LoggerFactory.getLogger(TraceBizActionDecorator.class);

    private final String bizMethod;
    private final String moduleId;
    private final String bizObject;
    private final String method;

    public TraceBizActionDecorator(String bizObjName, String actionName) {
        this.bizMethod = bizObjName + "__" + actionName;
        this.bizObject = bizObjName;
        this.method = actionName;
        this.moduleId = TraceAttributes.moduleIdFromServiceMethod(bizMethod);
    }

    @Override
    public IServiceAction decorate(IServiceAction action) {
        return (request, selection, context) -> {
            // no-op 门面不读 attributes：跳过 Map 分配与 ThreadLocal 读取（biz action 热路径）
            if (TraceFacadeProvider.instance() == NoopTraceFacade.INSTANCE)
                return action.invoke(request, selection, context);

            TraceScope scope;
            try {
                Map<String, Object> attributes = new HashMap<>();
                put(attributes, TraceAttributes.ATTR_BIZ_OBJECT, bizObject);
                put(attributes, TraceAttributes.ATTR_METHOD, method);
                put(attributes, TraceAttributes.ATTR_BIZ_METHOD, bizMethod);
                put(attributes, TraceAttributes.ATTR_OPERATION_NAME, bizMethod);
                put(attributes, TraceAttributes.ATTR_MODULE_ID, moduleId);
                put(attributes, TraceAttributes.ATTR_TENANT_ID, TraceAttributes.currentTenantId());
                scope = TraceFacadeProvider.instance().startSpan(bizMethod, attributes);
            } catch (Throwable e) {
                // 追踪设施故障不得阻断业务 action（只记日志，不透传）
                LOG.warn("nop.trace.start-span-fail:bizMethod={},err={}", bizMethod, e.toString(), e);
                return action.invoke(request, selection, context);
            }

            try {
                Object ret = action.invoke(request, selection, context);
                if (ret instanceof CompletionStage<?> stage) {
                    // plan 2646 T-1：调用线程同步段结束即解除 scope 绑定（恢复线程 trace
                    // 状态，span 保持 open）；完成回调只 recordError+close（仅 end span），
                    // 不再跨线程操作 ThreadLocal/OTel Context
                    scope.detach();
                    return stage.whenComplete((r, e) -> {
                        if (e != null)
                            scope.getSpan().recordError(e);
                        scope.close();
                    });
                }
                scope.close();
                return ret;
            } catch (Throwable e) {
                scope.getSpan().recordError(e);
                scope.close();
                throw e;
            }
        };
    }

    private static void put(Map<String, Object> attributes, String key, String value) {
        if (value != null && !value.isEmpty())
            attributes.put(key, value);
    }
}
