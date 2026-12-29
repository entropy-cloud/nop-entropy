/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.http.api.server;

import io.nop.api.core.ApiConstants;
import io.nop.api.core.context.ContextProvider;
import io.nop.api.core.context.IContext;
import io.nop.api.core.convert.ConvertHelper;
import io.nop.api.core.time.CoreMetrics;
import io.nop.api.core.util.ApiHeaders;
import io.nop.api.core.util.ApiStringHelper;
import io.nop.api.core.trace.TraceFacade;
import io.nop.api.core.trace.TraceFacadeProvider;
import io.nop.api.core.trace.TraceScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import static io.nop.api.core.ApiConfigs.CFG_RPC_PROPAGATE_HEADERS;

public class ContextHttpServerFilter implements IHttpServerFilter {
    static final Logger LOG = LoggerFactory.getLogger(ContextHttpServerFilter.class);

    @Override
    public int order() {
        return HIGH_PRIORITY;
    }

    @Override
    public CompletionStage<Void> filterAsync(IHttpServerContext context, Supplier<CompletionStage<Void>> next) {
        context.setResponseCharacterEncoding("UTF-8");

        IContext ctx = ContextProvider.newContext();
        LOG.trace("nop.http.process:url={}", context.getRequestUrl());

        context.setContext(ctx);
        initContext(ctx, context);

        // observability WI3（Plan 2621）：W3C 传播——入站 traceparent 提取贯穿请求作用域
        //（no-op 门面回落为局部生成器 traceId，不低于现状：进程内关联保留）
        TraceFacade facade = TraceFacadeProvider.instance();
        TraceScope traceScope = facade.extractFromHeaders(context.getRequestHeaders());
        ctx.captureTraceContext();

        // plan 2598 语义保留：traceId 在 next.get() 之前回写响应头（协议换为 W3C traceparent；
        // no-op 路径无 OTel span，不回写——不跨进程传播为有意语义）
        String traceparent = facade.currentTraceparent();
        if (traceparent != null)
            context.setResponseHeader(ApiConstants.HEADER_TRACEPARENT, traceparent);

        // 默认日志 pattern 需要 traceId/spanId/requestId 三键；异步 worker 由 IContext 交接恢复。
        String prevTraceMdc = MDC.get(ApiConstants.MDC_TRACE_ID);
        String prevSpanMdc = MDC.get(ApiConstants.MDC_SPAN_ID);
        String prevRequestMdc = MDC.get(ApiConstants.MDC_REQUEST_ID);
        putMdc(ApiConstants.MDC_TRACE_ID, ctx.getTraceId());
        putMdc(ApiConstants.MDC_SPAN_ID, facade.currentSpanId());
        putMdc(ApiConstants.MDC_REQUEST_ID, ctx.getRequestId());
        CompletionStage<Void> ret;
        try {
            ret = next.get();
        } catch (Exception e) {
            // next.get() 同步抛出时 whenComplete 不会挂上，必须显式关闭 context
            try {
                traceScope.close();
            } finally {
                ctx.close();
            }
            throw e;
        } finally {
            putMdc(ApiConstants.MDC_TRACE_ID, prevTraceMdc);
            putMdc(ApiConstants.MDC_SPAN_ID, prevSpanMdc);
            putMdc(ApiConstants.MDC_REQUEST_ID, prevRequestMdc);
        }
        // 链挂载前在开启线程解除 binding；span 生命周期仍由完成回调 close 收口。
        traceScope.detach();
        return ret.whenComplete((r, e) -> {
            ctx.close();
            traceScope.close();
        });
    }

    private static void putMdc(String key, String value) {
        if (value == null)
            MDC.remove(key);
        else
            MDC.put(key, value);
    }

    protected void initContext(IContext ctx, IHttpServerContext context) {
        String tenantId = context.getRequestStringHeader(ApiConstants.HEADER_TENANT);

        String timezone = context.getRequestStringHeader(ApiConstants.HEADER_TIMEZONE);
        String locale = context.getRequestStringHeader(ApiConstants.HEADER_LOCALE);

        // 前台主动要求限制服务超时时间。nop-timeout 头按约定传递的是剩余时长（毫秒），
        // 转换为绝对过期时间戳
        long timeout = context.getRequestLongHeader(ApiConstants.HEADER_TIMEOUT, -1L);

        ctx.setTimezone(timezone);
        ctx.setLocale(locale);
        ctx.setTenantId(tenantId);
        ctx.setRequestId(context.getRequestStringHeader(ApiConstants.HEADER_ID));

        ctx.setPropagateRpcHeaders(getPropagateHeaders(context));

        if (timeout > 0)
            ctx.setCallExpireTime(CoreMetrics.currentTimeMillis() + timeout);

    }

    protected Map<String, Object> getPropagateHeaders(IHttpServerContext context) {
        Collection<String> headers = ConvertHelper.toCsvSet(CFG_RPC_PROPAGATE_HEADERS.get());
        return ApiHeaders.getHeaders(context.getRequestHeaders(), headers);
    }
}
