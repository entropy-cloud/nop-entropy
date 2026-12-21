/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench.biz;

import io.nop.api.core.annotations.biz.BizMutation;
import io.nop.api.core.annotations.biz.BizQuery;
import io.nop.api.core.annotations.biz.BizModel;
import io.nop.api.core.annotations.biz.RequestBean;
import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Name;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.workbench.ApiWorkbenchConstants;
import io.nop.api.workbench.biz.beans.ProxyRequestBean;
import io.nop.api.workbench.security.ApiWorkbenchProxy;
import io.nop.api.workbench.security.ProxyGuard;
import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Debug endpoints of the API workbench (design 02-api-contract). Every endpoint
 * requires the admin role: the debugging surface is as sensitive as DevDoc.
 */
@BizModel(ApiWorkbenchConstants.BIZ_OBJ_NAME)
public class ApiWorkbenchBizModel {

    @Inject
    protected ApiWorkbenchProxy proxy;

    @Inject
    protected ProxyGuard proxyGuard;

    @Description("工作台能力探测")
    @BizQuery
    public Map<String, Object> capabilities() {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("graphqlEnabled", true);
        ret.put("restEnabled", true);
        ret.put("proxyEnabled", proxy != null);
        ret.put("trustedHostLimit", proxyGuard == null ? 0 : proxyGuard.getTrustedHosts().size());
        return ret;
    }

    @Description("经服务端代理向远端 Nop 应用转发调试请求")
    @BizMutation
    @Auth(roles = "admin")
    public Map<String, Object> proxy(@RequestBean ProxyRequestBean request) {
        ApiWorkbenchProxy.ProxyResult result =
                proxy.forward(request.getTarget(), request.getMethod(), request.getHeaders(), request.getBody());

        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("status", result.status());
        ret.put("headers", result.headers());
        ret.put("body", new String(result.body(), StandardCharsets.UTF_8));
        return ret;
    }

    @Description("运行时信任目标 host（内存态，重启失效）")
    @BizMutation
    @Auth(roles = "admin")
    public boolean trustHost(@Name("host") String host) {
        return proxyGuard.trustHost(host);
    }

    @Description("查询当前运行时信任的 host 集合")
    @BizQuery
    @Auth(roles = "admin")
    public java.util.Set<String> trustedHosts() {
        return proxyGuard.getTrustedHosts();
    }
}
