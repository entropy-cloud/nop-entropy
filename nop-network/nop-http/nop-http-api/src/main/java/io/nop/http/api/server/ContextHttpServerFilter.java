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

        // plan 2598 语义保留：traceId 在 next.get() 之前回写响应头（协议换为 W3C traceparent；
        // no-op 路径无 OTel span，不回写——不跨进程传播为有意语义）
        String traceparent = facade.currentTraceparent();
        if (traceparent != null)
            context.setResponseHeader(ApiConstants.HEADER_TRACEPARENT, traceparent);

        // plan 2598：同步阶段保存/恢复原线程 MDC 值，防线程池复用串扰；
        // MDC 键为 micrometer-tracing 标准键 traceId（WI3 迁移，旧 MDC_NOP_TRACE 删除）
        String prevTraceMdc = MDC.get(ApiConstants.MDC_TRACE_ID);
        MDC.put(ApiConstants.MDC_TRACE_ID, ctx.getTraceId());
        try {
            CompletionStage<Void> ret = next.get();
            return ret.whenComplete((r, e) -> {
                ctx.close();
                traceScope.close();
            });
        } catch (Exception e) {
            // next.get() 同步抛出时 whenComplete 不会挂上，必须显式关闭 context
            ctx.close();
            traceScope.close();
            throw e;
        } finally {
            if (prevTraceMdc == null)
                MDC.remove(ApiConstants.MDC_TRACE_ID);
            else
                MDC.put(ApiConstants.MDC_TRACE_ID, prevTraceMdc);
        }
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

        ctx.setPropagateRpcHeaders(getPropagateHeaders(context));

        if (timeout > 0)
            ctx.setCallExpireTime(CoreMetrics.currentTimeMillis() + timeout);

    }

    protected Map<String, Object> getPropagateHeaders(IHttpServerContext context) {
        Collection<String> headers = ConvertHelper.toCsvSet(CFG_RPC_PROPAGATE_HEADERS.get());
        return ApiHeaders.getHeaders(context.getRequestHeaders(), headers);
    }
}