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
import io.nop.api.core.annotations.core.Optional;
import io.nop.api.core.annotations.directive.Auth;
import io.nop.api.core.exceptions.NopException;
import io.nop.core.lang.json.JsonTool;
import io.nop.api.workbench.ApiWorkbenchConstants;
import io.nop.api.workbench.ApiWorkbenchErrors;
import io.nop.api.workbench.biz.beans.ProxyRequestBean;
import io.nop.api.workbench.security.ApiWorkbenchProxy;
import io.nop.api.workbench.security.ProxyGuard;
import jakarta.inject.Inject;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Debug endpoints of the API workbench (design 02-api-contract). Every endpoint
 * requires the admin role: the debugging surface is as sensitive as DevDoc.
 */
@BizModel(ApiWorkbenchConstants.BIZ_OBJ_NAME)
public class ApiWorkbenchBizModel {

    @Inject
    protected ProxyGuard proxyGuard;

    @Inject
    protected ApiWorkbenchIntrospection introspection;

    @Inject
    protected ApiWorkbenchProxy proxy;

    /**
     * Public capability probe: intentionally exempt from the admin role so a
     * fresh remote connection can probe the instance before login (contract
     * exemption documented in 02-api-contract). Exposes booleans and the
     * configured trust limit only — never the trusted host set.
     */
    @Description("工作台能力探测")
    @BizQuery
    public Map<String, Object> capabilities() {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("graphqlEnabled", true);
        ret.put("restEnabled", true);
        ret.put("proxyEnabled", proxy != null);
        ret.put("trustedHostLimit", io.nop.api.workbench.ApiWorkbenchConfigs.CFG_PROXY_TRUSTED_HOST_LIMIT.get());
        return ret;
    }

    @Description("本机应用的合并 GraphQL SDL")
    @BizQuery
    @Auth(roles = "admin")
    public Map<String, Object> schema() {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("sdl", introspection.schemaText());
        return ret;
    }

    @Description("本机应用的 Biz 操作树（BizObj__method 分组）")
    @BizQuery
    @Auth(roles = "admin")
    public List<Map<String, Object>> bizTree() {
        return introspection.bizTree();
    }

    @Description("经代理调用远端应用的 LoginApi__login 换取 token")
    @BizMutation
    @Auth(roles = "admin")
    public Map<String, Object> remoteLogin(@Name("target") String target,
                                           @Name("username") String username,
                                           @Name("password") String password,
                                           @Name("verifyCode") @Optional String verifyCode) {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        headers.put("Content-Type", List.of("application/json"));

        Map<String, Object> loginRequest = new LinkedHashMap<>();
        loginRequest.put("username", username);
        loginRequest.put("password", password);
        if (verifyCode != null)
            loginRequest.put("verifyCode", verifyCode);

        byte[] body = JsonTool.serialize(loginRequest, true).getBytes(StandardCharsets.UTF_8);
        ApiWorkbenchProxy.ProxyResult result = proxy.forward(
                target + "/r/LoginApi__login", "POST", headers, body);

        if (result.status() != 200)
            throw new NopException(ApiWorkbenchErrors.ERR_API_WORKBENCH_REMOTE_LOGIN_FAILED)
                    .param(ApiWorkbenchErrors.ARG_DETAIL, "remote status " + result.status());

        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("status", result.status());
        ret.put("body", new String(result.body(), StandardCharsets.UTF_8));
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
