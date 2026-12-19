/**
 * Copyright (c) 2017-2026 Nop Platform. All rights reserved.
 */
package io.nop.actuator;

import io.nop.api.core.annotations.core.Locale;
import io.nop.api.core.exceptions.ErrorCode;

import static io.nop.api.core.exceptions.ErrorCode.define;

/**
 * Actuator error codes (design §4.8). Messages are English templates; placeholders are limited to the
 * declared argument names and never embed caller supplied raw values.
 */
@Locale("zh-CN")
public interface NopActuatorErrors {
    String ARG_PATH = "path";
    String ARG_DETAIL = "detail";

    ErrorCode ERR_ACTUATOR_NO_AUTH = define("nop.err.actuator.no-auth",
            "Actuator access requires an authenticated user");

    ErrorCode ERR_ACTUATOR_NO_AUTH_CHECKER = define("nop.err.actuator.no-auth-checker",
            "Actuator access requires an IActionAuthChecker");

    ErrorCode ERR_ACTUATOR_PERMISSION_DENIED = define("nop.err.actuator.permission-denied",
            "Actuator access requires the admin or nop-admin role");

    ErrorCode ERR_ACTUATOR_RATE_LIMITED = define("nop.err.actuator.rate-limited",
            "Actuator request rate limit exceeded");

    ErrorCode ERR_ACTUATOR_INVALID_PATH = define("nop.err.actuator.invalid-path",
            "Invalid actuator resource path: {path}", ARG_PATH);

    ErrorCode ERR_ACTUATOR_INTERNAL_PATH_NOT_ALLOWED = define("nop.err.actuator.internal-path-not-allowed",
            "Internal virtual path is not allowed: {path}", ARG_PATH);

    ErrorCode ERR_ACTUATOR_INVALID_CURSOR = define("nop.err.actuator.invalid-cursor",
            "Invalid or mismatched actuator cursor");

    ErrorCode ERR_ACTUATOR_INVALID_ARGUMENT = define("nop.err.actuator.invalid-argument",
            "Invalid actuator argument: {detail}", ARG_DETAIL);

    ErrorCode ERR_ACTUATOR_FEATURE_DISABLED = define("nop.err.actuator.feature-disabled",
            "Actuator feature is disabled");

    ErrorCode ERR_ACTUATOR_NOT_SUPPORTED = define("nop.err.actuator.not-supported",
            "Actuator capability is not supported in this deployment");

    ErrorCode ERR_ACTUATOR_RESPONSE_TOO_LARGE = define("nop.err.actuator.response-too-large",
            "Actuator response exceeds the configured hard limit");

    ErrorCode ERR_ACTUATOR_READ_FAILED = define("nop.err.actuator.read-failed",
            "Failed to read actuator resource: {path}", ARG_PATH);
}
