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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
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

        // plan 2598：解析/生成的 traceId 必须在 next.get() 之前回写响应头，
        // 保证同步异常路径下客户端仍能取到 nop-trace
        context.setResponseHeader(ApiConstants.HEADER_TRACE, ctx.getTraceId());

        // plan 2598：同步阶段保存/恢复原线程 MDC 值，防线程池复用串扰
        // （原实现 finally 无条件 remove，会清掉线程池复用前遗留的 MDC 值；
        //  且异步路径 whenComplete 在其他线程执行时也不应被此 finally 提前清除）
        String prevTraceMdc = MDC.get(ApiConstants.MDC_NOP_TRACE);
        MDC.put(ApiConstants.MDC_NOP_TRACE, ctx.getTraceId());
        try {
            CompletionStage<Void> ret = next.get();
            return ret.whenComplete((r, e) -> {
                ctx.close();
            });
        } catch (Exception e) {
            // next.get() 同步抛出时 whenComplete 不会挂上，必须显式关闭 context
            ctx.close();
            throw e;
        } finally {
            if (prevTraceMdc == null)
                MDC.remove(ApiConstants.MDC_NOP_TRACE);
            else
                MDC.put(ApiConstants.MDC_NOP_TRACE, prevTraceMdc);
        }
    }

    protected void initContext(IContext ctx, IHttpServerContext context) {
        String traceId = context.getRequestStringHeader(ApiConstants.MDC_NOP_TRACE);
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

        if (ApiStringHelper.isEmpty(traceId)) {
            traceId = UUID.randomUUID().toString();
        }
        ctx.setTraceId(traceId);

        if (timeout > 0)
            ctx.setCallExpireTime(CoreMetrics.currentTimeMillis() + timeout);

    }

    protected Map<String, Object> getPropagateHeaders(IHttpServerContext context) {
        Collection<String> headers = ConvertHelper.toCsvSet(CFG_RPC_PROPAGATE_HEADERS.get());
        return ApiHeaders.getHeaders(context.getRequestHeaders(), headers);
    }
}