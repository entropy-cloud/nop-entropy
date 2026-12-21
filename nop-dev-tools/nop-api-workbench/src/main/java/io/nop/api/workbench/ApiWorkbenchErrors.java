/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.api.workbench;

import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

/**
 * Workbench error codes (design 02-api-contract). Messages are English templates;
 * placeholders never embed caller supplied raw values beyond the declared args.
 */
@Locale("zh-CN")
public interface ApiWorkbenchErrors {
    String ARG_HOST = "host";
    String ARG_DETAIL = "detail";

    ErrorCode ERR_API_WORKBENCH_PROXY_DISABLED = define("nop.err.api-workbench.proxy-disabled",
            "Api workbench proxy is disabled");

    ErrorCode ERR_API_WORKBENCH_PROXY_TARGET_DENIED = define("nop.err.api-workbench.proxy-target-denied",
            "Proxy target host is not allowed: {host}", ARG_HOST);

    ErrorCode ERR_API_WORKBENCH_PROXY_INTERNAL_DENIED = define("nop.err.api-workbench.proxy-internal-denied",
            "Proxy target resolves to an internal address which is always denied: {host}", ARG_HOST);

    ErrorCode ERR_API_WORKBENCH_PROXY_INVALID_TARGET = define("nop.err.api-workbench.proxy-invalid-target",
            "Invalid proxy target: {detail}", ARG_DETAIL);

    ErrorCode ERR_API_WORKBENCH_TRUST_LIMIT_REACHED = define("nop.err.api-workbench.trust-limit-reached",
            "Runtime trusted host limit reached");

    ErrorCode ERR_API_WORKBENCH_TRUST_DISABLED = define("nop.err.api-workbench.trust-disabled",
            "Runtime trust extension is disabled");

    ErrorCode ERR_API_WORKBENCH_PROXY_RESPONSE_TOO_LARGE = define("nop.err.api-workbench.proxy-response-too-large",
            "Proxy response exceeds the configured size limit");

    ErrorCode ERR_API_WORKBENCH_PROXY_REQUEST_FAILED = define("nop.err.api-workbench.proxy-request-failed",
            "Proxy request failed: {detail}", ARG_DETAIL);

    ErrorCode ERR_API_WORKBENCH_NOT_SUPPORTED = define("nop.err.api-workbench.not-supported",
            "Api workbench capability is not supported in this deployment");

    ErrorCode ERR_API_WORKBENCH_REMOTE_LOGIN_FAILED = define("nop.err.api-workbench.remote-login-failed",
            "Remote login failed: {detail}", ARG_DETAIL);
}
