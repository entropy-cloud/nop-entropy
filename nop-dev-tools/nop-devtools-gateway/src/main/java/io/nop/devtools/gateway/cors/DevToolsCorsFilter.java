/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.cors;

import io.nop.api.core.ApiConstants;
import io.nop.http.api.server.IHttpServerContext;
import io.nop.http.api.server.IHttpServerFilter;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import static io.nop.api.core.util.IOrdered.NORMAL_PRIORITY;
import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_CORS_ALLOWED_ORIGINS;
import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_CORS_ENABLED;
import static io.nop.devtools.gateway.ws.DevToolsGatewayConfigs.CFG_DEVTOOLS_CORS_PATH_PREFIXES;

/**
 * 开发态 CORS 过滤器（plan 2598 Phase 2，容器无关）。
 *
 * <p>全仓此前无任何 CORS 设施，本过滤器即唯一来源。双开关：{@code nop.devtools.cors.enabled}
 * （默认 false）与 {@code nop.devtools.cors.allowed-origins}（逗号分隔白名单）。
 *
 * <p>安全约束：
 * <ul>
 *   <li>Origin 必须精确命中白名单才回显，<b>不使用 {@code *}</b>，也绝不与 credentials 组合放开；</li>
 *   <li>{@code order()} = {@code NORMAL_PRIORITY - 50}：位于 sys 段、紧跟
 *       {@code AuthHttpServerFilter}（NORMAL_PRIORITY - 100）之后，预检请求在业务鉴权前短路；</li>
 *   <li>{@code OPTIONS} 预检直接短路放行，不进入业务链路。</li>
 * </ul>
 */
public class DevToolsCorsFilter implements IHttpServerFilter {
    /** 录制头透传白名单：前端 ↔ 后端链路关联所需（observability WI3：W3C traceparent 替代旧 nop-trace）。 */
    static final List<String> ALLOWED_REQUEST_HEADERS = Arrays.asList(
            ApiConstants.HEADER_TRACEPARENT, "nop-id",
            "nop-record-session", "nop-interaction-id", "nop-client-seq",
            "content-type", "authorization");

    /** 暴露给前端的响应头：链路追踪与完成序。 */
    static final List<String> EXPOSED_RESPONSE_HEADERS = Arrays.asList(
            ApiConstants.HEADER_TRACEPARENT, "nop-id", "nop-server-seq");

    @Override
    public int order() {
        return NORMAL_PRIORITY - 50;
    }

    @Override
    public CompletionStage<Void> filterAsync(IHttpServerContext context, Supplier<CompletionStage<Void>> next) {
        if (!CFG_DEVTOOLS_CORS_ENABLED.get())
            return next.get();

        // P2 triage F-06：可配置路径前缀作用域（默认空 = 全部路径，保持既有语义；
        // 生产建议配置到 devtools 前端路径，避免预检短路扩大到业务路径）
        String path = context.getRequestPath();
        if (!pathInScope(path))
            return next.get();

        String origin = asString(context.getRequestHeader("Origin"));
        if (origin == null || !allowedOrigins().contains(origin))
            return next.get();

        context.setResponseHeader("Access-Control-Allow-Origin", origin);
        context.setResponseHeader("Vary", "Origin");
        context.setResponseHeader("Access-Control-Allow-Headers", String.join(",", ALLOWED_REQUEST_HEADERS));
        context.setResponseHeader("Access-Control-Expose-Headers", String.join(",", EXPOSED_RESPONSE_HEADERS));
        context.setResponseHeader("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,OPTIONS");

        if ("OPTIONS".equalsIgnoreCase(context.getMethod())) {
            // 预检：不进入业务链路
            context.sendResponse(204, "");
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        return next.get();
    }

    static boolean pathInScope(String path) {
        String configured = CFG_DEVTOOLS_CORS_PATH_PREFIXES.get();
        if (configured.isBlank())
            return true;
        for (String prefix : configured.split(",")) {
            String trimmed = prefix.trim();
            if (!trimmed.isEmpty() && path.startsWith(trimmed))
                return true;
        }
        return false;
    }

    static Set<String> allowedOrigins() {
        String configured = CFG_DEVTOOLS_CORS_ALLOWED_ORIGINS.get();
        Set<String> result = new LinkedHashSet<>();
        for (String item : configured.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty() && !"*".equals(trimmed))
                result.add(trimmed);
        }
        return result;
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }
}
