/*
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.observability.trace;

import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;

/**
 * 边界 span 公共属性 helper（observability WI4，Plan 2622）。
 *
 * <p>入站 RPC-over-GraphQL 形态（实测）：{@code getServiceName()} 恒为容器配置值（如 ROOT），
 * 真实 biz 标识在 {@code getServiceMethod()}（形如 {@code MyObject__get}；bizObj 自身可含
 * {@code __}，如 {@code Demo__main__getX}）。moduleId 取 serviceMethod 首个 {@code __}
 * 前段（模块级标识），无 {@code __} 时取全量。</p>
 */
public final class TraceAttributes {
    public static final String ATTR_TENANT_ID = "tenantId";
    public static final String ATTR_MODULE_ID = "moduleId";
    public static final String ATTR_BIZ_METHOD = "bizMethod";
    public static final String ATTR_RPC_SERVICE = "rpc.service";
    public static final String ATTR_RPC_METHOD = "rpc.method";

    private TraceAttributes() {
    }

    /**
     * 从 serviceMethod 解析模块级标识：首个 {@code __} 前段；无分隔符取全量。
     */
    public static String moduleIdFromServiceMethod(String serviceMethod) {
        if (serviceMethod == null || serviceMethod.isEmpty())
            return serviceMethod;
        int pos = serviceMethod.indexOf("__");
        return pos <= 0 ? serviceMethod : serviceMethod.substring(0, pos);
    }

    /**
     * 当前请求 tenantId（IContext 视图，无 context 返回 null——非 fail-fast 属性面）。
     */
    public static String currentTenantId() {
        IContext ctx = ContextProvider.currentContext();
        return ctx == null ? null : ctx.getTenantId();
    }
}
