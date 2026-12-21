/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway.ws;

import io.nop.api.core.annotations.core.Description;
import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.config.IConfigReference;
import io.nop.api.core.util.SourceLocation;

import static io.nop.api.core.config.AppConfig.varRef;

/**
 * DevTools 网关模块内配置常量（键名归属 nop.devtools.gateway.*，plan 2594；开关门
 * 默认 false，与 nop.xlang.debug-web.enabled 同款"默认不开放"纪律）。
 */
@Locale("zh-CN")
public interface DevToolsGatewayConfigs {
    SourceLocation s_loc = SourceLocation.fromClass(DevToolsGatewayConfigs.class);

    @Description("是否启用 Flux DevTools 网关。默认关闭；启用前必须确保鉴权 checker 可用（无鉴权不开放）")
    IConfigReference<Boolean> CFG_DEVTOOLS_GATEWAY_ENABLED = varRef(s_loc, "nop.devtools.gateway.enabled", Boolean.class,
            false);

    @Description("DevTools 会话租约 TTL（毫秒）。超期未 heartbeat 的会话被清扫并推送 session.forceDetach")
    IConfigReference<Long> CFG_DEVTOOLS_GATEWAY_LEASE_TTL_MS = varRef(s_loc, "nop.devtools.gateway.lease-ttl-ms",
            Long.class, 30_000L);

    @Description("log.emit 事件环形缓冲容量（每会话）。超限丢弃最早条目并累计丢弃计数")
    IConfigReference<Integer> CFG_DEVTOOLS_GATEWAY_LOG_CAPACITY = varRef(s_loc, "nop.devtools.gateway.log-capacity",
            Integer.class, 1000);

    @Description("拦截帧默认超时（毫秒）。前端未 resolve 时自动 continue 并标记 degraded")
    IConfigReference<Long> CFG_DEVTOOLS_GATEWAY_INTERCEPT_TIMEOUT_MS = varRef(s_loc,
            "nop.devtools.gateway.intercept-default-timeout-ms", Long.class, 3_000L);

    @Description("capture.upload 单次上传 bytes 字段（base64 字符串）长度上限。超出显式拒绝")
    IConfigReference<Integer> CFG_DEVTOOLS_GATEWAY_MAX_UPLOAD_BYTES = varRef(s_loc,
            "nop.devtools.gateway.max-upload-bytes", Integer.class, 5_000_000);

    @Description("是否启用开发态 CORS 过滤器（plan 2598 Phase 2）。默认关闭；仅对白名单 Origin 精确回显")
    IConfigReference<Boolean> CFG_DEVTOOLS_CORS_ENABLED = varRef(s_loc, "nop.devtools.cors.enabled", Boolean.class,
            false);

    @Description("CORS Origin 白名单（逗号分隔）。不支持通配 *，与 credentials 组合永不放开")
    IConfigReference<String> CFG_DEVTOOLS_CORS_ALLOWED_ORIGINS = varRef(s_loc,
            "nop.devtools.cors.allowed-origins", String.class, "");

    @Description("CORS 过滤器作用路径前缀（逗号分隔）。空 = 全部路径；配置后仅命中前缀的请求参与 CORS 处理")
    IConfigReference<String> CFG_DEVTOOLS_CORS_PATH_PREFIXES = varRef(s_loc,
            "nop.devtools.cors.path-prefixes", String.class, "");
}
