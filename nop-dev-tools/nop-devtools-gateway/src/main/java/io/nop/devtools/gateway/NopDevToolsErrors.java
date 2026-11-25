/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.devtools.gateway;

import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

/**
 * Flux DevTools 网关错误码（plan 2594，仓库惯例：各模块 {@code *Errors} 接口 +
 * {@code ErrorCode.define("nop.err.<module>.*", ...)}，先例 SocketErrors/NopGraphErrors）。
 */
@Locale("zh-CN")
public interface NopDevToolsErrors {
    String ARG_METHOD = "method";
    String ARG_SESSION_ID = "sessionId";
    String ARG_PERMISSION = "permission";
    String ARG_EVENT_ID = "eventId";

    /**
     * M0 方法清单中已冻结但归属后续 WI 的方法族（capture.upload / baseline.get/put /
     * replay 类）——显式快速失败，不静默忽略（plan 2594 规则 #24 承诺）。
     */
    ErrorCode ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED = define("nop.err.devtools.method-not-implemented", "DevTools 方法尚未实现");

    ErrorCode ERR_DEVTOOLS_UNKNOWN_METHOD = define("nop.err.devtools.unknown-method", "未知 DevTools 方法");

    ErrorCode ERR_DEVTOOLS_PERMISSION_DENIED = define("nop.err.devtools.permission-denied", "缺少 DevTools 权限位");

    ErrorCode ERR_DEVTOOLS_PROTOCOL_INVALID = define("nop.err.devtools.protocol-invalid", "DevTools 协议消息不符合 M0 schema");

    ErrorCode ERR_DEVTOOLS_SESSION_NOT_FOUND = define("nop.err.devtools.session-not-found", "DevTools 会话不存在或已过期");

    ErrorCode ERR_DEVTOOLS_SESSION_EXISTS = define("nop.err.devtools.session-exists", "DevTools 会话已存在");

    ErrorCode ERR_DEVTOOLS_NO_AUTH = define("nop.err.devtools.no-auth", "DevTools 网关无可用鉴权上下文（fail-closed 拒绝）");

    ErrorCode ERR_DEVTOOLS_INTERCEPT_BEFORE_READONLY = define("nop.err.devtools.intercept-before-readonly",
            "before:handler 帧只读：WI1 不支持 modify/shortCircuit（改参会话级确认与审计随织入 WI 落地）");

    ErrorCode ERR_DEVTOOLS_INTERCEPT_NOT_FOUND = define("nop.err.devtools.intercept-not-found", "拦截帧不存在或已超时放行");

    ErrorCode ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID = define("nop.err.devtools.intercept-patch-invalid", "JSON Patch 非法或无法应用");
}
