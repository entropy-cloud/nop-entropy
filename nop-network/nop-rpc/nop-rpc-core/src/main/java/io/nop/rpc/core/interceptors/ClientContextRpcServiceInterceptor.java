/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.rpc.core.interceptors;

import io.nop.api.core.beans.ApiRequest;
import io.nop.api.core.beans.ApiResponse;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.time.CoreMetrics;
import io.nop.api.core.util.ApiHeaders;
import io.nop.api.core.util.FutureHelper;
import io.nop.api.core.rpc.IRpcServiceInterceptor;
import io.nop.api.core.rpc.IRpcServiceInvocation;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

import static io.nop.api.core.ApiErrors.ERR_API_TIMEOUT_EXPIRED;

public class ClientContextRpcServiceInterceptor implements IRpcServiceInterceptor {
    private boolean transferTimeout = true;
    private boolean transferTenant = true;
    private boolean transferUser = true;
    private boolean transferTrace = true;
    private boolean transferLocale = true;
    private boolean transferTimezone = true;
    private boolean transferPropagateHeaders = true;

    public boolean isTransferPropagateHeaders() {
        return transferPropagateHeaders;
    }

    public void setTransferPropagateHeaders(boolean transferPropagateHeaders) {
        this.transferPropagateHeaders = transferPropagateHeaders;
    }

    public boolean isTransferTimezone() {
        return transferTimezone;
    }

    public void setTransferTimezone(boolean transferTimezone) {
        this.transferTimezone = transferTimezone;
    }

    public boolean isTransferTimeout() {
        return transferTimeout;
    }

    public void setTransferTimeout(boolean transferTimeout) {
        this.transferTimeout = transferTimeout;
    }

    public boolean isTransferTenant() {
        return transferTenant;
    }

    public void setTransferTenant(boolean transferTenant) {
        this.transferTenant = transferTenant;
    }

    public boolean isTransferUser() {
        return transferUser;
    }

    public void setTransferUser(boolean transferUser) {
        this.transferUser = transferUser;
    }

    public boolean isTransferTrace() {
        return transferTrace;
    }

    public void setTransferTrace(boolean transferTrace) {
        this.transferTrace = transferTrace;
    }

    public boolean isTransferLocale() {
        return transferLocale;
    }

    public void setTransferLocale(boolean transferLocale) {
        this.transferLocale = transferLocale;
    }

    @Override
    public CompletionStage<ApiResponse<?>> interceptAsync(IRpcServiceInvocation inv) {
        try {
            transfer(inv.getRequest());
            return inv.proceedAsync();
        } catch (Throwable e) {
            // 4.3-MA-15（plan 2560 裁定 H）：transfer 内 TIMEOUT_EXPIRED 等同步抛改为
            // failed future——「返回 CompletionStage 的方法不得同步抛」契约统一包络；
            // 同步 intercept() 路径不受本包络影响（契约只约束异步返回形态）
            return FutureHelper.reject(e);
        }
    }

    public ApiResponse<?> intercept(IRpcServiceInvocation inv) {
        transfer(inv.getRequest());
        return inv.proceed();
    }

    private void transfer(ApiRequest<?> request) {
        IContext context = ContextProvider.currentContext();
        if (context == null)
            return;

        if (transferLocale) {
            ApiHeaders.setLocale(request, context.getLocale());
        }

        if (transferTenant) {
            ApiHeaders.setTenant(request, context.getTenantId());
        }

        if (transferTimezone) {
            ApiHeaders.setTimeZone(request, context.getTimezone());
        }

        if (transferUser) {
            ApiHeaders.setUserId(request, context.getUserId());
        }

        if (transferTrace) {
            // observability WI3（Plan 2621）：W3C 传播注入替代旧 nop-trace 私有头
            Map<String, List<String>> propagated = new java.util.HashMap<>();
            io.nop.api.core.trace.TraceFacadeProvider.instance().injectToHeaders(propagated);
            for (Map.Entry<String, List<String>> entry : propagated.entrySet()) {
                if (!entry.getValue().isEmpty())
                    request.setHeader(entry.getKey(), entry.getValue().get(0));
            }
        }

        if (transferTimeout) {
            long expireTime = context.getCallExpireTime();
            if (expireTime > 0) {
                long timeout = expireTime - CoreMetrics.currentTimeMillis();
                if (timeout <= 0)
                    throw new NopException(ERR_API_TIMEOUT_EXPIRED);
                ApiHeaders.setTimeout(request, timeout);
            }
        }

        if (transferPropagateHeaders) {
            Map<String, Object> headers = context.getPropagateRpcHeaders();
            if(headers != null){
                request.addHeaders(headers);
            }
        }
    }
}
